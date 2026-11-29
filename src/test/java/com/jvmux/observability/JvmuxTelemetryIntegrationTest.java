package com.jvmux.observability;

import com.jvmux.Application;
import com.jvmux.config.ConfigException;
import com.jvmux.config.JvmuxConfig;
import com.jvmux.config.TelemetryConfig;
import com.jvmux.config.YamlConfigLoader;
import com.jvmux.network.proxy.MockUpstreamServer;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.export.SimpleLogRecordProcessor;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryLogRecordExporter;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("OpenTelemetry & Log4j 2 Observability Integration Tests")
class JvmuxTelemetryIntegrationTest {

    @Test
    @DisplayName("Should parse telemetry configuration section from YAML with defaults and validation")
    void shouldParseTelemetryConfig() {
        String yaml = """
                telemetry:
                  enabled: true
                  service_name: "jvmux-edge"
                  otlp_endpoint: "http://localhost:4317"
                  export_interval_ms: 2500
                  propagate_trace_headers: false
                  include_stack_trace: true
                clusters:
                  - name: "api"
                    servers:
                      - host: "127.0.0.1"
                        port: 8081
                """;

        JvmuxConfig config = new YamlConfigLoader().load(yaml);
        TelemetryConfig telemetry = config.getTelemetry();
        assertNotNull(telemetry);
        assertTrue(telemetry.isEnabled());
        assertEquals("jvmux-edge", telemetry.getServiceName());
        assertEquals("http://localhost:4317", telemetry.getOtlpEndpoint());
        assertEquals(2500L, telemetry.getExportIntervalMs());
        assertFalse(telemetry.isPropagateTraceHeaders());
        assertTrue(telemetry.isIncludeStackTrace());

        TelemetryConfig defaults = new YamlConfigLoader().load("clusters: []\n").getTelemetry();
        assertFalse(defaults.isIncludeStackTrace());

        String invalidYaml = """
                telemetry:
                  export_interval_ms: 0
                """;
        assertThrows(ConfigException.class, () -> new YamlConfigLoader().load(invalidYaml));
    }

    @Test
    @DisplayName("Should propagate W3C trace context, record spans/metrics, and bridge Log4j 2 logs with trace correlation")
    void shouldPropagateTraceContextAndExportTelemetry() throws Exception {
        InMemorySpanExporter spanExporter = InMemorySpanExporter.create();
        InMemoryMetricReader metricReader = InMemoryMetricReader.create();
        InMemoryLogRecordExporter logExporter = InMemoryLogRecordExporter.create();

        SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(spanExporter))
                .build();
        SdkMeterProvider meterProvider = SdkMeterProvider.builder()
                .registerMetricReader(metricReader)
                .build();
        SdkLoggerProvider loggerProvider = SdkLoggerProvider.builder()
                .addLogRecordProcessor(SimpleLogRecordProcessor.create(logExporter))
                .build();

        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
                .setTracerProvider(tracerProvider)
                .setMeterProvider(meterProvider)
                .setLoggerProvider(loggerProvider)
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                .build();

        String incomingTraceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String incomingParentSpanId = "00f067aa0ba902b7";
        String incomingTraceparent = "00-" + incomingTraceId + "-" + incomingParentSpanId + "-01";

        try (MockUpstreamServer upstream = new MockUpstreamServer("otel-backend");
             JvmuxTelemetry telemetry = JvmuxTelemetry.forTesting(sdk, true)) {

            String yaml = String.format("""
                    listener:
                      host: "127.0.0.1"
                      port: 0
                    clusters:
                      - name: "api-cluster"
                        strategy: "ROUND_ROBIN"
                        servers:
                          - host: "127.0.0.1"
                            port: %d
                    routes:
                      - path: "/trace-test"
                        cluster: "api-cluster"
                        methods: ["GET"]
                    """, upstream.getPort());

            JvmuxConfig config = new YamlConfigLoader().load(yaml);

            Application.runScoped(config, telemetry, app -> {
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

                // 1. Send valid request carrying incoming W3C traceparent
                HttpRawResponse okResp = sendHttpGet(app.getPort(), "/trace-test", incomingTraceparent);
                assertTrue(okResp.statusLine.contains("200 OK"));
                assertEquals(incomingTraceId, okResp.headers.get("x-trace-id"));
                assertNotNull(okResp.headers.get("traceparent"));
                assertTrue(okResp.headers.get("traceparent").startsWith("00-" + incomingTraceId + "-"));
                assertNotNull(okResp.headers.get("server-timing"));
                assertTrue(okResp.headers.get("server-timing").startsWith("jvmux;dur="));

                // 2. Send unmapped request expecting 404 with trace correlation headers
                HttpRawResponse notFoundResp = sendHttpGet(app.getPort(), "/missing", null);
                assertTrue(notFoundResp.statusLine.contains("404"));
                assertNotNull(notFoundResp.headers.get("x-trace-id"));
                assertNotNull(notFoundResp.headers.get("server-timing"));

                app.close();
                serverFuture.get(2, TimeUnit.SECONDS);
            });

            // Assert Spans
            List<SpanData> spans = spanExporter.getFinishedSpanItems();
            assertTrue(spans.stream().anyMatch(s ->
                    s.getKind() == SpanKind.SERVER
                            && "GET /trace-test".equals(s.getName())
                            && incomingTraceId.equals(s.getTraceId())
                            && incomingParentSpanId.equals(s.getParentSpanId())
                            && Long.valueOf(200L).equals(s.getAttributes().get(JvmuxTelemetry.ATTR_HTTP_STATUS))
            ), () -> "Expected SERVER span correlated to incoming traceparent; actual spans=" + spans);

            assertTrue(spans.stream().anyMatch(s ->
                    s.getKind() == SpanKind.CLIENT
                            && "upstream api-cluster".equals(s.getName())
                            && incomingTraceId.equals(s.getTraceId())
            ), "Expected CLIENT upstream span correlated to incoming traceparent");

            assertTrue(spans.stream().anyMatch(s ->
                    s.getKind() == SpanKind.SERVER
                            && "GET /missing".equals(s.getName())
                            && s.getStatus().getStatusCode() == StatusCode.ERROR
                            && Long.valueOf(404L).equals(s.getAttributes().get(JvmuxTelemetry.ATTR_HTTP_STATUS))
            ), "Expected ERROR SERVER span for 404 route miss");

            // Assert Metrics
            Collection<MetricData> metrics = metricReader.collectAllMetrics();
            assertTrue(metrics.stream().anyMatch(m -> "jvmux.proxy.requests".equals(m.getName())));
            assertTrue(metrics.stream().anyMatch(m -> "jvmux.proxy.request.duration".equals(m.getName())));
            assertTrue(metrics.stream().anyMatch(m -> "jvmux.upstream.requests".equals(m.getName())));
            assertTrue(metrics.stream().anyMatch(m -> "jvmux.upstream.duration".equals(m.getName())));

            // Assert Log4j 2 -> OTel LogRecords with Trace Correlation
            List<LogRecordData> logs = logExporter.getFinishedLogRecordItems();
            assertTrue(logs.stream().anyMatch(lr ->
                    lr.getBodyValue() != null
                            && lr.getBodyValue().asString().contains("GET /trace-test -> 200")
                            && incomingTraceId.equals(lr.getSpanContext().getTraceId())
            ), "Expected Log4j 2 access log bridged to OTel with matching traceId");
        }
    }

    @Test
    @DisplayName("Should suppress exception stack traces by default and include them when configured")
    void shouldConfigureExceptionStackTracesInErrorLogs() {
        InMemoryLogRecordExporter logExporter = InMemoryLogRecordExporter.create();
        SdkLoggerProvider loggerProvider = SdkLoggerProvider.builder()
                .addLogRecordProcessor(SimpleLogRecordProcessor.create(logExporter))
                .build();
        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
                .setLoggerProvider(loggerProvider)
                .build();

        var request = com.jvmux.network.http.model.HttpRequest.builder()
                .method(com.jvmux.network.http.constant.HttpMethod.GET)
                .path("/boom")
                .headers(Map.of())
                .build();
        var client = new com.jvmux.network.model.Client("127.0.0.1", 12345, 8080);
        RuntimeException failure = new RuntimeException("upstream down", new java.io.IOException("connection reset"));
        var stacktraceKey = io.opentelemetry.api.common.AttributeKey.stringKey("exception.stacktrace");

        // 1. Default (includeStackTrace = false): concise error summary, no stacktrace attached
        try (JvmuxTelemetry withoutStack = JvmuxTelemetry.forTesting(sdk, true, false)) {
            logExporter.reset();
            var span = withoutStack.startServerSpan(io.opentelemetry.context.Context.current(), request, client);
            withoutStack.events().onRequestFailed(request, client, null, null, span, failure, 502, 4.5);
            span.end();
        }

        List<LogRecordData> withoutStackLogs = logExporter.getFinishedLogRecordItems().stream()
                .filter(lr -> lr.getBodyValue() != null && lr.getBodyValue().asString().contains("GET /boom"))
                .toList();
        assertEquals(1, withoutStackLogs.size(), () -> "Unexpected log records: " + withoutStackLogs);
        LogRecordData conciseLog = withoutStackLogs.get(0);
        assertTrue(conciseLog.getBodyValue().asString().contains("error=RuntimeException: upstream down (caused by IOException: connection reset)"));
        assertNull(conciseLog.getAttributes().get(stacktraceKey));

        logExporter.reset();

        // 2. Enabled (includeStackTrace = true): full exception stacktrace included
        try (JvmuxTelemetry withStack = JvmuxTelemetry.forTesting(sdk, true, true)) {
            var span = withStack.startServerSpan(io.opentelemetry.context.Context.current(), request, client);
            withStack.events().onRequestFailed(request, client, null, null, span, failure, 502, 4.5);
            span.end();
        }

        List<LogRecordData> withStackLogs = logExporter.getFinishedLogRecordItems();
        assertEquals(1, withStackLogs.size());
        String stacktrace = withStackLogs.get(0).getAttributes().get(stacktraceKey);
        assertNotNull(stacktrace);
        assertTrue(stacktrace.contains("RuntimeException: upstream down"));
        assertTrue(stacktrace.contains("IOException: connection reset"));
    }

    private static HttpRawResponse sendHttpGet(int port, String path, String traceparent) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            OutputStream out = socket.getOutputStream();
            StringBuilder req = new StringBuilder();
            req.append("GET ").append(path).append(" HTTP/1.1\r\n");
            req.append("Host: localhost\r\n");
            if (traceparent != null) {
                req.append("traceparent: ").append(traceparent).append("\r\n");
            }
            req.append("Connection: close\r\n\r\n");
            out.write(req.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();

            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String statusLine = in.readLine();
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(
                            line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            line.substring(colon + 1).trim()
                    );
                }
            }
            while (in.readLine() != null) {
                // drain remaining body until connection closes
            }
            return new HttpRawResponse(statusLine, headers);
        }
    }

    private record HttpRawResponse(String statusLine, Map<String, String> headers) {}
}
