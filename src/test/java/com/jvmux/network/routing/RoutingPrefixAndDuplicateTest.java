package com.jvmux.network.routing;

import com.jvmux.Application;
import com.jvmux.config.ConfigException;
import com.jvmux.config.JvmuxConfig;
import com.jvmux.config.YamlConfigLoader;
import com.jvmux.network.http.constant.HttpMethod;
import com.jvmux.network.model.Cluster;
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

@DisplayName("Router Prefix Stripping & Duplicate Path Detection Tests")
class RoutingPrefixAndDuplicateTest {

    private final YamlConfigLoader loader = new YamlConfigLoader();

    @Test
    @DisplayName("Should throw ConfigException on duplicate route paths and overlapping methods")
    void shouldThrowOnDuplicatePaths() {
        String duplicateYaml = """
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
        ConfigException ex = assertThrows(ConfigException.class, () -> Router.fromConfig(loader.load(duplicateYaml)));
        assertTrue(ex.getMessage().contains("Duplicate route path '/files'"));

        String trailingSlashYaml = """
                clusters:
                  - name: "c1"
                    servers: [{host: "127.0.0.1", port: 8081}]
                routes:
                  - path: "/files"
                    cluster: "c1"
                    methods: ["GET"]
                  - path: "/files/"
                    cluster: "c1"
                    methods: ["GET"]
                """;
        assertThrows(ConfigException.class, () -> Router.fromConfig(loader.load(trailingSlashYaml)));

        String anyOverlapYaml = """
                clusters:
                  - name: "c1"
                    servers: [{host: "127.0.0.1", port: 8081}]
                routes:
                  - path: "/files"
                    cluster: "c1"
                    methods: ["GET"]
                  - path: "/files"
                    cluster: "c1"
                    methods: ["ANY"]
                """;
        assertThrows(ConfigException.class, () -> Router.fromConfig(loader.load(anyOverlapYaml)));

        String prefixCollisionYaml = """
                clusters:
                  - name: "c1"
                    servers: [{host: "127.0.0.1", port: 8081}]
                routes:
                  - path: "/files"
                    prefix: "/service-a"
                    cluster: "c1"
                  - path: "/service-a/files"
                    cluster: "c1"
                """;
        assertThrows(ConfigException.class, () -> Router.fromConfig(loader.load(prefixCollisionYaml)));
    }

    @Test
    @DisplayName("Should enforce duplicate detection directly in RouteTree.from")
    void shouldThrowOnDuplicateInRouteTree() {
        Cluster cluster = new Cluster("c1", Set.of());
        List<RouteSpec> specs = List.of(
                new RouteSpec("/files", EnumSet.of(HttpMethod.GET), cluster),
                new RouteSpec("/files", EnumSet.of(HttpMethod.GET), cluster)
        );
        assertThrows(ConfigException.class, () -> RouteTree.from(specs));
    }

    @Test
    @DisplayName("Should allow same path for disjoint HTTP methods")
    void shouldAllowDisjointMethodsOnSamePath() {
        String yaml = """
                clusters:
                  - name: "read-cluster"
                    servers: [{host: "127.0.0.1", port: 8081}]
                  - name: "write-cluster"
                    servers: [{host: "127.0.0.1", port: 8082}]
                routes:
                  - path: "/files"
                    cluster: "read-cluster"
                    methods: ["GET"]
                  - path: "/files"
                    cluster: "write-cluster"
                    methods: ["POST"]
                """;

        RouteTree tree = Router.fromConfig(loader.load(yaml)).build();
        assertEquals("read-cluster", tree.lookup(HttpMethod.GET, "/files").cluster().name());
        assertEquals("write-cluster", tree.lookup(HttpMethod.POST, "/files").cluster().name());
        assertEquals(LookupKind.METHOD_NOT_ALLOWED, tree.lookup(HttpMethod.DELETE, "/files").kind());
    }

    @Test
    @DisplayName("Should strip prefix at router layer during lookup while keeping prefix optional")
    void shouldStripPrefixInRouteTreeLookup() {
        String yaml = """
                clusters:
                  - name: "files-a"
                    servers: [{host: "127.0.0.1", port: 8081}]
                  - name: "files-b"
                    servers: [{host: "127.0.0.1", port: 8082}]
                routes:
                  - path: "/files"
                    prefix: "/service-a"
                    cluster: "files-a"
                    methods: ["GET"]
                  - path: "/files"
                    prefix: "/service-b/"
                    cluster: "files-b"
                    methods: ["GET"]
                  - path: "/health"
                    cluster: "files-a"
                    methods: ["GET"]
                """;

        RouteTree tree = Router.fromConfig(loader.load(yaml)).build();

        LookupResult matchA = tree.lookup(HttpMethod.GET, "/service-a/files");
        assertEquals(LookupKind.FOUND, matchA.kind());
        assertEquals("files-a", matchA.cluster().name());
        assertEquals("/files", matchA.resolvedPath());

        LookupResult matchB = tree.lookup(HttpMethod.GET, "/service-b/files/logo.png?dl=1");
        assertEquals(LookupKind.FOUND, matchB.kind());
        assertEquals("files-b", matchB.cluster().name());
        assertEquals("/files/logo.png?dl=1", matchB.resolvedPath());

        LookupResult noPrefix = tree.lookup(HttpMethod.GET, "/health?verbose=true");
        assertEquals(LookupKind.FOUND, noPrefix.kind());
        assertEquals("/health?verbose=true", noPrefix.resolvedPath());

        assertEquals("/", RouteTree.stripPrefix("/service-a", "/service-a"));
        assertEquals("/api", RouteTree.stripPrefix("/api", "/a"));
    }

    @Test
    @DisplayName("Should reject malformed route prefixes")
    void shouldRejectInvalidPrefixes() {
        String missingSlash = """
                clusters:
                  - name: "c1"
                    servers: [{host: "127.0.0.1", port: 8081}]
                routes:
                  - path: "/files"
                    prefix: "service-a"
                    cluster: "c1"
                """;
        assertThrows(ConfigException.class, () -> Router.fromConfig(loader.load(missingSlash)));
    }

    @Test
    @DisplayName("Should route two upstream servers sharing /files and forward stripped paths")
    void shouldRouteAndStripPrefixesEndToEnd() throws Exception {
        try (RecordingUpstream upstreamA = new RecordingUpstream("upstream-a");
             RecordingUpstream upstreamB = new RecordingUpstream("upstream-b")) {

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
                    routes:
                      - path: "/files"
                        prefix: "/service-a"
                        cluster: "files-a"
                        methods: ["GET"]
                      - path: "/files"
                        prefix: "/service-b"
                        cluster: "files-b"
                        methods: ["GET"]
                      - path: "/status"
                        cluster: "files-a"
                        methods: ["GET"]
                    """, upstreamA.getPort(), upstreamB.getPort());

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

                assertEquals("upstream-a", sendGet(app.getPort(), "/service-a/files"));
                assertEquals("upstream-b", sendGet(app.getPort(), "/service-b/files/sub/doc.pdf?raw=1"));
                assertEquals("upstream-a", sendGet(app.getPort(), "/status"));

                app.close();
                serverFuture.get(2, TimeUnit.SECONDS);
            });

            assertEquals(List.of("GET /files HTTP/1.1", "GET /status HTTP/1.1"), upstreamA.requestLines);
            assertEquals(List.of("GET /files/sub/doc.pdf?raw=1 HTTP/1.1"), upstreamB.requestLines);
        }
    }

    private static String sendGet(int port, String path) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            OutputStream out = socket.getOutputStream();
            String raw = "GET " + path + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n";
            out.write(raw.getBytes(StandardCharsets.UTF_8));
            out.flush();

            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String status = in.readLine();
            assertNotNull(status);
            assertTrue(status.contains("200 OK"), "Expected 200 OK, got: " + status);

            String line;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                // skip headers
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
                    // drain headers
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
