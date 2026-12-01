package com.jvmux.routing;

import com.jvmux.Application;
import com.jvmux.config.ConfigException;
import com.jvmux.config.JvmuxConfig;
import com.jvmux.config.YamlConfigLoader;
import com.jvmux.http.constant.HttpMethod;
import com.jvmux.model.Cluster;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Host-Based Routing & Duplicate Path Detection Tests")
class HostRoutingAndDuplicateTest {

    private final YamlConfigLoader loader = new YamlConfigLoader();

    @Test
    @DisplayName("Should throw ConfigException on duplicate route paths within the same host")
    void shouldThrowOnDuplicatePathsForSameHost() {
        String duplicateDefaultHostYaml = """
                clusters:
                  - name: "files-a"
                    servers: [{host: "127.0.0.1", port: 8081}]
                  - name: "files-b"
                    servers: [{host: "127.0.0.1", port: 8082}]
                routes:
                  - path: "/files"
                    cluster: "files-a"
                  - path: "/files"
                    cluster: "files-b"
                """;
        ConfigException ex = assertThrows(ConfigException.class, () -> Router.fromConfig(loader.load(duplicateDefaultHostYaml)));
        assertTrue(ex.getMessage().contains("Duplicate route path '/files'"));

        String duplicateExplicitHostYaml = """
                clusters:
                  - name: "files-a"
                    servers: [{host: "127.0.0.1", port: 8081}]
                  - name: "files-b"
                    servers: [{host: "127.0.0.1", port: 8082}]
                routes:
                  - host: "files.example.com"
                    path: "/files"
                    cluster: "files-a"
                    methods: ["GET"]
                  - host: "FILES.EXAMPLE.COM"
                    path: "/files/"
                    cluster: "files-b"
                    methods: ["GET"]
                """;
        assertThrows(ConfigException.class, () -> Router.fromConfig(loader.load(duplicateExplicitHostYaml)));

        String anyOverlapYaml = """
                clusters:
                  - name: "c1"
                    servers: [{host: "127.0.0.1", port: 8081}]
                routes:
                  - host: "api.local"
                    path: "/files"
                    cluster: "c1"
                    methods: ["GET"]
                  - host: "api.local"
                    path: "/files"
                    cluster: "c1"
                    methods: ["ANY"]
                """;
        assertThrows(ConfigException.class, () -> Router.fromConfig(loader.load(anyOverlapYaml)));
    }

    @Test
    @DisplayName("Should enforce duplicate detection directly in RouteTree.from")
    void shouldThrowOnDuplicateInRouteTree() {
        Cluster cluster = new Cluster("c1", Set.of());
        List<RouteSpec> specs = List.of(
                new RouteSpec("api.local", "/files", EnumSet.of(HttpMethod.GET), cluster),
                new RouteSpec("api.local", "/files", EnumSet.of(HttpMethod.GET), cluster)
        );
        assertThrows(ConfigException.class, () -> RouteTree.from(specs));
    }

    @Test
    @DisplayName("Should allow same path for disjoint HTTP methods on the same host")
    void shouldAllowDisjointMethodsOnSamePath() {
        String yaml = """
                clusters:
                  - name: "read-cluster"
                    servers: [{host: "127.0.0.1", port: 8081}]
                  - name: "write-cluster"
                    servers: [{host: "127.0.0.1", port: 8082}]
                routes:
                  - host: "storage.local"
                    path: "/files"
                    cluster: "read-cluster"
                    methods: ["GET"]
                  - host: "storage.local"
                    path: "/files"
                    cluster: "write-cluster"
                    methods: ["POST"]
                """;

        RouteTree tree = Router.fromConfig(loader.load(yaml)).build();
        assertEquals("read-cluster", tree.lookup("storage.local", HttpMethod.GET, "/files").cluster().name());
        assertEquals("write-cluster", tree.lookup("storage.local", HttpMethod.POST, "/files").cluster().name());
        assertEquals(LookupKind.METHOD_NOT_ALLOWED, tree.lookup("storage.local", HttpMethod.DELETE, "/files").kind());
    }

    @Test
    @DisplayName("Should route by normalized Host header, strip ports, and fall back to wildcard host")
    void shouldRouteByHostAndFallbackToWildcard() {
        String yaml = """
                clusters:
                  - name: "app-a"
                    servers: [{host: "127.0.0.1", port: 8081}]
                  - name: "app-b"
                    servers: [{host: "127.0.0.1", port: 8082}]
                  - name: "fallback"
                    servers: [{host: "127.0.0.1", port: 8083}]
                routes:
                  - host: "a.example.com"
                    path: "/"
                    cluster: "app-a"
                    methods: ["GET"]
                  - host: "b.example.com"
                    path: "/files"
                    cluster: "app-b"
                    methods: ["GET"]
                  - path: "/health"
                    cluster: "fallback"
                    methods: ["GET"]
                """;

        RouteTree tree = Router.fromConfig(loader.load(yaml)).build();

        LookupResult exactA = tree.lookup("A.Example.Com", HttpMethod.GET, "/about.html");
        assertEquals(LookupKind.FOUND, exactA.kind());
        assertEquals("app-a", exactA.cluster().name());

        LookupResult withPortB = tree.lookup("b.example.com:8080", HttpMethod.GET, "/files/logo.png?dl=1");
        assertEquals(LookupKind.FOUND, withPortB.kind());
        assertEquals("app-b", withPortB.cluster().name());

        LookupResult unmatchedPathOnMatchedHost = tree.lookup("b.example.com", HttpMethod.GET, "/health");
        assertEquals(LookupKind.NOT_FOUND, unmatchedPathOnMatchedHost.kind());

        LookupResult wildcardMatch = tree.lookup("unknown.example.com", HttpMethod.GET, "/health?verbose=true");
        assertEquals(LookupKind.FOUND, wildcardMatch.kind());
        assertEquals("fallback", wildcardMatch.cluster().name());
    }

    @Test
    @DisplayName("Should match root and ancestor routes for nested paths when sibling routes exist")
    void shouldFallbackToRootAndAncestorRoutesWhenOtherRoutesExist() {
        String yaml = """
                clusters:
                  - name: "helix"
                    servers: [{host: "127.0.0.1", port: 1234}]
                  - name: "api"
                    servers: [{host: "127.0.0.1", port: 8081}]
                  - name: "catalog"
                    servers: [{host: "127.0.0.1", port: 8082}]
                routes:
                  - path: "/api/v1/catalog"
                    cluster: "catalog"
                    methods: ["GET"]
                  - path: "/api"
                    cluster: "api"
                    methods: ["ANY"]
                  - path: "/"
                    cluster: "helix"
                    methods: ["ANY"]
                """;

        RouteTree tree = Router.fromConfig(loader.load(yaml)).build();

        LookupResult nestedFile = tree.lookup("localhost:8080", HttpMethod.GET, "/files/test.txt");
        assertEquals(LookupKind.FOUND, nestedFile.kind());
        assertEquals("helix", nestedFile.cluster().name());

        LookupResult rootMatch = tree.lookup("localhost:8080", HttpMethod.GET, "/");
        assertEquals(LookupKind.FOUND, rootMatch.kind());
        assertEquals("helix", rootMatch.cluster().name());

        LookupResult apiFallback = tree.lookup("localhost:8080", HttpMethod.GET, "/api/v1/unknown");
        assertEquals(LookupKind.FOUND, apiFallback.kind());
        assertEquals("api", apiFallback.cluster().name());

        LookupResult catalogExact = tree.lookup("localhost:8080", HttpMethod.GET, "/api/v1/catalog");
        assertEquals(LookupKind.FOUND, catalogExact.kind());
        assertEquals("catalog", catalogExact.cluster().name());

        LookupResult methodNotAllowed = tree.lookup("localhost:8080", HttpMethod.POST, "/api/v1/catalog");
        assertEquals(LookupKind.METHOD_NOT_ALLOWED, methodNotAllowed.kind());
    }

    @Test
    @DisplayName("Should reject malformed route hosts")
    void shouldRejectInvalidHosts() {
        List<String> invalidHosts = List.of(
                "http://example.com",
                "example.com/path",
                "bad host.com",
                "example.com?a=1"
        );
        for (String host : invalidHosts) {
            assertThrows(ConfigException.class, () -> RouteNormalizer.normalizeHost(host));
        }
    }

    @Test
    @DisplayName("Should route two upstream servers sharing /files by Host header end-to-end")
    void shouldRouteByHostHeaderEndToEnd() throws Exception {
        try (RecordingUpstream upstreamA = new RecordingUpstream("upstream-a");
             RecordingUpstream upstreamB = new RecordingUpstream("upstream-b");
             RecordingUpstream upstreamFallback = new RecordingUpstream("upstream-fallback")) {

            String yaml = String.format("""
                    listener:
                      host: "127.0.0.1"
                      port: 0
                    telemetry:
                      enabled: false
                    clusters:
                      - name: "files-a"
                        servers:
                          - host: "127.0.0.1"
                            port: %d
                      - name: "files-b"
                        servers:
                          - host: "127.0.0.1"
                            port: %d
                      - name: "fallback"
                        servers:
                          - host: "127.0.0.1"
                            port: %d
                    routes:
                      - host: "a.local"
                        path: "/files"
                        cluster: "files-a"
                        methods: ["GET"]
                      - host: "b.local"
                        path: "/files"
                        cluster: "files-b"
                        methods: ["GET"]
                      - path: "/"
                        cluster: "fallback"
                        methods: ["GET"]
                    """, upstreamA.getPort(), upstreamB.getPort(), upstreamFallback.getPort());

            JvmuxConfig config = loader.load(yaml);

            Application.runScoped(config, app -> {
                CompletableFuture<Void> serverFuture = CompletableFuture.runAsync(() -> {
                    try {
                        app.start();
                    } catch (Exception ignored) {
                    }
                });

                for (int i = 0; i < 50 && app.getPort() <= 0; i++) {
                    Thread.sleep(20);
                }
                assertTrue(app.getPort() > 0);

                assertEquals("upstream-a", sendGet(app.getPort(), "a.local", "/files"));
                assertEquals("upstream-b", sendGet(app.getPort(), "B.LOCAL:" + app.getPort(), "/files/sub/doc.pdf?raw=1"));
                assertEquals("upstream-fallback", sendGet(app.getPort(), "other.local", "/status"));

                app.close();
                serverFuture.get(2, TimeUnit.SECONDS);
            });

            assertEquals(List.of("GET /files HTTP/1.1"), upstreamA.requestLines);
            assertEquals(List.of("GET /files/sub/doc.pdf?raw=1 HTTP/1.1"), upstreamB.requestLines);
            assertEquals(List.of("GET /status HTTP/1.1"), upstreamFallback.requestLines);
        }
    }

    private static String sendGet(int port, String hostHeader, String path) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            OutputStream out = socket.getOutputStream();
            String raw = "GET " + path + " HTTP/1.1\r\nHost: " + hostHeader + "\r\nConnection: close\r\n\r\n";
            out.write(raw.getBytes(StandardCharsets.UTF_8));
            out.flush();

            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String status = in.readLine();
            assertNotNull(status);
            assertTrue(status.contains("200 OK"), "Expected 200 OK, got: " + status);

            String line;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
            }
            return in.readLine();
        }
    }

    private static final class RecordingUpstream implements AutoCloseable {
        private final String id;
        private final ServerSocket socket;
        private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        private final List<String> requestLines = new CopyOnWriteArrayList<>();
        private volatile boolean running = true;

        RecordingUpstream(String id) throws IOException {
            this.id = id;
            this.socket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
            executor.submit(() -> {
                while (running && !socket.isClosed()) {
                    try {
                        Socket client = socket.accept();
                        executor.submit(() -> handle(client));
                    } catch (IOException e) {
                        if (!running) break;
                    }
                }
            });
        }

        private void handle(Socket client) {
            try (client;
                 BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                 OutputStream out = client.getOutputStream()) {
                String requestLine = in.readLine();
                if (requestLine == null) return;
                String line;
                while ((line = in.readLine()) != null && !line.isEmpty()) {
                }
                requestLines.add(requestLine);
                String response = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/plain\r\n" +
                        "Content-Length: " + id.length() + "\r\n" +
                        "Connection: close\r\n\r\n" +
                        id;
                out.write(response.getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException ignored) {
            }
        }

        int getPort() {
            return socket.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            running = false;
            socket.close();
            executor.shutdownNow();
        }
    }
}
