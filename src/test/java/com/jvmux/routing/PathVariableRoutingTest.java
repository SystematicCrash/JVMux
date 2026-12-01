package com.jvmux.routing;

import com.jvmux.Application;
import com.jvmux.config.ConfigException;
import com.jvmux.config.JvmuxConfig;
import com.jvmux.config.YamlConfigLoader;
import com.jvmux.http.constant.HttpMethod;
import com.jvmux.proxy.MockUpstreamServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Path Variable Routing & Configuration Tests")
class PathVariableRoutingTest {

    private final YamlConfigLoader loader = new YamlConfigLoader();

    @Test
    @DisplayName("Should extract single and multiple path variables while ignoring query strings")
    void shouldExtractSingleAndMultiplePathVariables() {
        String yaml = """
                clusters:
                  - name: "users-cluster"
                    servers: [{host: "127.0.0.1", port: 8081}]
                  - name: "orders-cluster"
                    servers: [{host: "127.0.0.1", port: 8082}]
                routes:
                  - path: "/users/{id}"
                    cluster: "users-cluster"
                    methods: ["GET"]
                  - path: "/orgs/{orgId}/users/{userId}/orders/{orderId}"
                    cluster: "orders-cluster"
                    methods: ["GET"]
                """;

        RouteTree tree = Router.fromConfig(loader.load(yaml)).build();

        LookupResult userMatch = tree.lookup(HttpMethod.GET, "/users/42?include=profile");
        assertEquals(LookupKind.FOUND, userMatch.kind());
        assertEquals("users-cluster", userMatch.cluster().name());
        assertEquals(Map.of("id", "42"), userMatch.params());

        LookupResult orderMatch = tree.lookup(HttpMethod.GET, "/orgs/acme/users/7/orders/99?full=1");
        assertEquals(LookupKind.FOUND, orderMatch.kind());
        assertEquals("orders-cluster", orderMatch.cluster().name());
        assertEquals(Map.of("orgId", "acme", "userId", "7", "orderId", "99"), orderMatch.params());
    }

    @Test
    @DisplayName("Should prioritize static segments over parameterized segments")
    void shouldPrioritizeStaticSegmentsOverPathVariables() {
        String yaml = """
                clusters:
                  - name: "admin-cluster"
                    servers: [{host: "127.0.0.1", port: 8081}]
                  - name: "user-cluster"
                    servers: [{host: "127.0.0.1", port: 8082}]
                  - name: "special-details-cluster"
                    servers: [{host: "127.0.0.1", port: 8083}]
                routes:
                  - path: "/users/admin"
                    cluster: "admin-cluster"
                    methods: ["GET"]
                  - path: "/users/special/details"
                    cluster: "special-details-cluster"
                    methods: ["GET"]
                  - path: "/users/{id}"
                    cluster: "user-cluster"
                    methods: ["GET"]
                """;

        RouteTree tree = Router.fromConfig(loader.load(yaml)).build();

        LookupResult adminMatch = tree.lookup(HttpMethod.GET, "/users/admin");
        assertEquals(LookupKind.FOUND, adminMatch.kind());
        assertEquals("admin-cluster", adminMatch.cluster().name());
        assertEquals(Map.of(), adminMatch.params());

        LookupResult adminMethodNotAllowed = tree.lookup(HttpMethod.POST, "/users/admin");
        assertEquals(LookupKind.METHOD_NOT_ALLOWED, adminMethodNotAllowed.kind());

        LookupResult fallbackToParam = tree.lookup(HttpMethod.GET, "/users/special");
        assertEquals(LookupKind.FOUND, fallbackToParam.kind());
        assertEquals("user-cluster", fallbackToParam.cluster().name());
        assertEquals(Map.of("id", "special"), fallbackToParam.params());
    }

    @Test
    @DisplayName("Should support subpath fallback on parameterized routes without leaking failed branch params")
    void shouldSupportSubpathFallbackAndNotLeakFailedBranchParams() {
        String yaml = """
                clusters:
                  - name: "user-cluster"
                    servers: [{host: "127.0.0.1", port: 8081}]
                  - name: "orders-cluster"
                    servers: [{host: "127.0.0.1", port: 8082}]
                  - name: "root-cluster"
                    servers: [{host: "127.0.0.1", port: 8083}]
                routes:
                  - path: "/users/{id}"
                    cluster: "user-cluster"
                    methods: ["GET"]
                  - path: "/accounts/{accountId}/orders"
                    cluster: "orders-cluster"
                    methods: ["GET"]
                  - path: "/"
                    cluster: "root-cluster"
                    methods: ["GET"]
                """;

        RouteTree tree = Router.fromConfig(loader.load(yaml)).build();

        LookupResult subpathMatch = tree.lookup(HttpMethod.GET, "/users/42/profile/settings");
        assertEquals(LookupKind.FOUND, subpathMatch.kind());
        assertEquals("user-cluster", subpathMatch.cluster().name());
        assertEquals(Map.of("id", "42"), subpathMatch.params());

        LookupResult ordersMatch = tree.lookup(HttpMethod.GET, "/accounts/acc-9/orders");
        assertEquals(LookupKind.FOUND, ordersMatch.kind());
        assertEquals("orders-cluster", ordersMatch.cluster().name());
        assertEquals(Map.of("accountId", "acc-9"), ordersMatch.params());

        LookupResult failedBranchFallback = tree.lookup(HttpMethod.GET, "/accounts/acc-9/unknown");
        assertEquals(LookupKind.FOUND, failedBranchFallback.kind());
        assertEquals("root-cluster", failedBranchFallback.cluster().name());
        assertEquals(Map.of(), failedBranchFallback.params());
    }

    @Test
    @DisplayName("Should allow disjoint methods and separate hosts while rejecting conflicting variable names")
    void shouldHandleDisjointMethodsHostsAndVariableConflicts() {
        String validYaml = """
                clusters:
                  - name: "read-cluster"
                    servers: [{host: "127.0.0.1", port: 8081}]
                  - name: "write-cluster"
                    servers: [{host: "127.0.0.1", port: 8082}]
                routes:
                  - host: "a.local"
                    path: "/users/{id}"
                    cluster: "read-cluster"
                    methods: ["GET"]
                  - host: "a.local"
                    path: "/users/{id}"
                    cluster: "write-cluster"
                    methods: ["POST"]
                  - host: "b.local"
                    path: "/users/{userId}"
                    cluster: "write-cluster"
                    methods: ["GET"]
                """;

        RouteTree tree = Router.fromConfig(loader.load(validYaml)).build();
        assertEquals("read-cluster", tree.lookup("a.local", HttpMethod.GET, "/users/1").cluster().name());
        assertEquals("write-cluster", tree.lookup("a.local", HttpMethod.POST, "/users/1").cluster().name());
        assertEquals(Map.of("userId", "2"), tree.lookup("b.local", HttpMethod.GET, "/users/2").params());

        String conflictingNamesYaml = """
                clusters:
                  - name: "c1"
                    servers: [{host: "127.0.0.1", port: 8081}]
                routes:
                  - host: "a.local"
                    path: "/users/{id}/profile"
                    cluster: "c1"
                  - host: "a.local"
                    path: "/users/{userId}/orders"
                    cluster: "c1"
                """;
        assertThrows(ConfigException.class, () -> Router.fromConfig(loader.load(conflictingNamesYaml)));
    }

    @Test
    @DisplayName("Should reject malformed and duplicate path variables in YAML configuration")
    void shouldRejectInvalidPathVariablesInConfiguration() {
        List<String> invalidPaths = List.of(
                "/users/{}",
                "/users/{ }",
                "/users/{id",
                "/users/id}",
                "/users/pre{id}",
                "/users/{id}post",
                "/users/{{id}}",
                "/users/{user id}",
                "/users/{id}/orders/{id}"
        );

        for (String invalidPath : invalidPaths) {
            String yaml = String.format("""
                    clusters:
                      - name: "c1"
                        servers: [{host: "127.0.0.1", port: 8081}]
                    routes:
                      - path: "%s"
                        cluster: "c1"
                    """, invalidPath);

            assertThrows(ConfigException.class, () -> loader.load(yaml),
                    "Expected ConfigException for route path: " + invalidPath);
        }
    }

    @Test
    @DisplayName("Should route HTTP requests matching parameterized YAML routes end-to-end")
    void shouldRouteParameterizedPathsEndToEnd() throws Exception {
        try (MockUpstreamServer ordersUpstream = new MockUpstreamServer("orders-backend");
             MockUpstreamServer fallbackUpstream = new MockUpstreamServer("fallback-backend")) {

            String yaml = String.format("""
                    listener:
                      host: "127.0.0.1"
                      port: 0
                    telemetry:
                      enabled: false
                    clusters:
                      - name: "orders-cluster"
                        servers:
                          - host: "127.0.0.1"
                            port: %d
                      - name: "fallback-cluster"
                        servers:
                          - host: "127.0.0.1"
                            port: %d
                    routes:
                      - host: "shop.local"
                        path: "/users/{userId}/orders/{orderId}"
                        cluster: "orders-cluster"
                        methods: ["GET"]
                      - host: "shop.local"
                        path: "/"
                        cluster: "fallback-cluster"
                        methods: ["GET"]
                    """, ordersUpstream.getPort(), fallbackUpstream.getPort());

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

                String ordersBody = sendGet(app.getPort(), "shop.local", "/users/42/orders/9001");
                assertEquals("response from orders-backend", ordersBody);

                String fallbackBody = sendGet(app.getPort(), "shop.local", "/about");
                assertEquals("response from fallback-backend", fallbackBody);

                app.close();
                serverFuture.get(2, TimeUnit.SECONDS);
            });

            assertEquals(1, ordersUpstream.getRequestCount());
            assertEquals(1, fallbackUpstream.getRequestCount());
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
}
