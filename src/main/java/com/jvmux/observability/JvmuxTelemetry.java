package com.jvmux.observability;

import com.jvmux.config.JvmuxConfig;
import com.jvmux.config.TelemetryConfig;
import com.jvmux.network.http.constant.HttpHeader;
import com.jvmux.network.http.exception.HttpException;
import com.jvmux.network.http.model.HttpRequest;
import com.jvmux.network.http.model.HttpResponse;
import com.jvmux.network.model.Client;
import com.jvmux.network.model.Cluster;
import com.jvmux.network.model.Server;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.LongUpDownCounter;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapSetter;
import io.opentelemetry.exporter.otlp.logs.OtlpGrpcLogRecordExporter;
import io.opentelemetry.exporter.otlp.metrics.OtlpGrpcMetricExporter;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;
import io.opentelemetry.instrumentation.log4j.appender.v2_17.OpenTelemetryAppender;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.SdkLoggerProviderBuilder;
import io.opentelemetry.sdk.logs.export.BatchLogRecordProcessor;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.SdkMeterProviderBuilder;
import io.opentelemetry.sdk.metrics.export.PeriodicMetricReader;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SdkTracerProviderBuilder;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Single centralized observability hub for JVMux combining OpenTelemetry (tracing,
 * metrics, W3C propagation) and Log4j 2 structured logging in one place.
 */
public final class JvmuxTelemetry implements AutoCloseable {

    private static final Logger lifecycleLog = LogManager.getLogger("com.jvmux.lifecycle");
    private static final Logger accessLog = LogManager.getLogger("com.jvmux.access");
    private static final Logger upstreamLog = LogManager.getLogger("com.jvmux.upstream");
    private static final String INSTRUMENTATION_SCOPE = "com.jvmux";

    public static final AttributeKey<String> ATTR_HTTP_METHOD = AttributeKey.stringKey("http.request.method");
    public static final AttributeKey<String> ATTR_URL_PATH = AttributeKey.stringKey("url.path");
    public static final AttributeKey<Long> ATTR_HTTP_STATUS = AttributeKey.longKey("http.response.status_code");
    public static final AttributeKey<String> ATTR_CLIENT_ADDRESS = AttributeKey.stringKey("client.address");
    public static final AttributeKey<String> ATTR_SERVER_ADDRESS = AttributeKey.stringKey("server.address");
    public static final AttributeKey<Long> ATTR_SERVER_PORT = AttributeKey.longKey("server.port");
    public static final AttributeKey<String> ATTR_ERROR_TYPE = AttributeKey.stringKey("error.type");
    public static final AttributeKey<String> ATTR_CLUSTER = AttributeKey.stringKey("jvmux.cluster");
    public static final AttributeKey<String> ATTR_STRATEGY = AttributeKey.stringKey("jvmux.balancing_strategy");
    public static final AttributeKey<String> ATTR_ROUTE_STATUS = AttributeKey.stringKey("jvmux.route.status");
    public static final AttributeKey<Long> ATTR_UPSTREAM_ATTEMPT = AttributeKey.longKey("jvmux.upstream.attempt");
    public static final AttributeKey<String> ATTR_OUTCOME = AttributeKey.stringKey("jvmux.outcome");

    private static final TextMapGetter<HttpRequest> REQUEST_GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(HttpRequest carrier) {
            return carrier.getHeaders().keySet();
        }

        @Override
        public String get(HttpRequest carrier, String key) {
            if (carrier == null || key == null) {
                return null;
            }
            String value = carrier.getHeader(key);
            if (value == null) {
                value = carrier.getHeader(key.toLowerCase(Locale.ROOT));
            }
            return value;
        }
    };

    private static final TextMapSetter<HttpRequest> REQUEST_SETTER = (carrier, key, value) -> {
        if (carrier != null && key != null && value != null) {
            carrier.setHeader(key.toLowerCase(Locale.ROOT), value);
        }
    };

    private final OpenTelemetry openTelemetry;
    private final Tracer tracer;
    private final boolean propagateTraceHeaders;
    private final OpenTelemetrySdk managedSdk;

    private final LongCounter proxyRequestsCounter;
    private final DoubleHistogram proxyDurationHistogram;
    private final LongUpDownCounter activeConnectionsCounter;
    private final LongCounter upstreamRequestsCounter;
    private final DoubleHistogram upstreamDurationHistogram;
    private final LongCounter upstreamRetriesCounter;

    private JvmuxTelemetry(
            OpenTelemetry openTelemetry,
            OpenTelemetrySdk managedSdk,
            boolean propagateTraceHeaders
    ) {
        this.openTelemetry = Objects.requireNonNull(openTelemetry, "openTelemetry cannot be null");
        this.managedSdk = managedSdk;
        this.propagateTraceHeaders = propagateTraceHeaders;
        this.tracer = openTelemetry.getTracer(INSTRUMENTATION_SCOPE);

        Meter meter = openTelemetry.getMeter(INSTRUMENTATION_SCOPE);
        this.proxyRequestsCounter = meter.counterBuilder("jvmux.proxy.requests")
                .setDescription("Total HTTP requests handled by JVMux")
                .setUnit("{request}")
                .build();
        this.proxyDurationHistogram = meter.histogramBuilder("jvmux.proxy.request.duration")
                .setDescription("End-to-end duration of HTTP requests through JVMux")
                .setUnit("ms")
                .build();
        this.activeConnectionsCounter = meter.upDownCounterBuilder("jvmux.proxy.active_connections")
                .setDescription("Active client connections accepted by JVMux")
                .setUnit("{connection}")
                .build();
        this.upstreamRequestsCounter = meter.counterBuilder("jvmux.upstream.requests")
                .setDescription("Total upstream forward attempts made by JVMux")
                .setUnit("{request}")
                .build();
        this.upstreamDurationHistogram = meter.histogramBuilder("jvmux.upstream.duration")
                .setDescription("Round-trip duration of upstream calls")
                .setUnit("ms")
                .build();
        this.upstreamRetriesCounter = meter.counterBuilder("jvmux.upstream.retries")
                .setDescription("Upstream request retry attempts")
                .setUnit("{retry}")
                .build();
    }

    public static JvmuxTelemetry noop() {
        return new JvmuxTelemetry(OpenTelemetry.noop(), null, false);
    }

    public static JvmuxTelemetry forTesting(OpenTelemetry openTelemetry, boolean propagateTraceHeaders) {
        OpenTelemetryAppender.install(openTelemetry);
        return new JvmuxTelemetry(openTelemetry, null, propagateTraceHeaders);
    }

    public static JvmuxTelemetry fromConfig(TelemetryConfig config) {
        TelemetryConfig effective = config != null ? config : new TelemetryConfig();
        if (!effective.isEnabled()) {
            lifecycleLog.info("OpenTelemetry telemetry is disabled via configuration");
            return noop();
        }

        String serviceName = (effective.getServiceName() == null || effective.getServiceName().isBlank())
                ? "jvmux"
                : effective.getServiceName().trim();
        String endpoint = resolveOtlpEndpoint(effective);

        Resource resource = Resource.getDefault().toBuilder()
                .put("service.name", serviceName)
                .build();

        SdkTracerProviderBuilder tracerBuilder = SdkTracerProvider.builder().setResource(resource);
        SdkMeterProviderBuilder meterBuilder = SdkMeterProvider.builder().setResource(resource);
        SdkLoggerProviderBuilder loggerBuilder = SdkLoggerProvider.builder().setResource(resource);

        if (!endpoint.isEmpty()) {
            lifecycleLog.info("Configuring OTLP gRPC exporters for service '{}' -> endpoint '{}'", serviceName, endpoint);
            tracerBuilder.addSpanProcessor(
                    BatchSpanProcessor.builder(
                            OtlpGrpcSpanExporter.builder().setEndpoint(endpoint).build()
                    ).build()
            );
            meterBuilder.registerMetricReader(
                    PeriodicMetricReader.builder(
                            OtlpGrpcMetricExporter.builder().setEndpoint(endpoint).build()
                    ).setInterval(Duration.ofMillis(effective.getExportIntervalMs())).build()
            );
            loggerBuilder.addLogRecordProcessor(
                    BatchLogRecordProcessor.builder(
                            OtlpGrpcLogRecordExporter.builder().setEndpoint(endpoint).build()
                    ).build()
            );
        } else {
            lifecycleLog.info("OpenTelemetry SDK initialized in local mode for service '{}' (no OTLP endpoint configured)", serviceName);
        }

        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
                .setTracerProvider(tracerBuilder.build())
                .setMeterProvider(meterBuilder.build())
                .setLoggerProvider(loggerBuilder.build())
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                .build();

        OpenTelemetryAppender.install(sdk);
        return new JvmuxTelemetry(sdk, sdk, effective.isPropagateTraceHeaders());
    }

    private static String resolveOtlpEndpoint(TelemetryConfig config) {
        if (config.getOtlpEndpoint() != null && !config.getOtlpEndpoint().isBlank()) {
            return config.getOtlpEndpoint().trim();
        }
        String sysProp = System.getProperty("otel.exporter.otlp.endpoint");
        if (sysProp != null && !sysProp.isBlank()) {
            return sysProp.trim();
        }
        String envVar = System.getenv("OTEL_EXPORTER_OTLP_ENDPOINT");
        return envVar != null ? envVar.trim() : "";
    }

    public OpenTelemetry getOpenTelemetry() {
        return openTelemetry;
    }

    public Tracer getTracer() {
        return tracer;
    }

    // ---- Pre-runtime Bootstrap Events ----

    public static void logBootstrapStarted() {
        lifecycleLog.info("Bootstrapping JVMux...");
    }

    public static void logConfigSource(String source, String location) {
        lifecycleLog.info("Loading configuration from {}: {}", source, location);
    }

    public static void logStartupFailure(Throwable error) {
        lifecycleLog.fatal("JVMux failed to start cleanly", error);
    }

    // ---- Runtime Lifecycle Events ----

    public void onRuntimeInitialized(JvmuxConfig config) {
        lifecycleLog.info("Initialized JVMux runtime (clusters={}, routes={}, telemetryEnabled={})",
                config.getClusters().size(),
                config.getRoutes().size(),
                config.getTelemetry() != null && config.getTelemetry().isEnabled());
    }

    public void onListenerStarted(String host, int port, int backlog) {
        lifecycleLog.info("JVMux is up and running on {}:{} (backlog={})", host, port, backlog);
    }

    public void onAcceptError(Throwable error) {
        lifecycleLog.error("Error accepting incoming client connection", error);
    }

    public void onShutdownStarted() {
        lifecycleLog.info("Shutting down JVMux listener and worker threads...");
    }

    public void onShutdownCompleted() {
        lifecycleLog.info("JVMux shutdown complete");
    }

    public void onShutdownError(String context, Throwable error) {
        lifecycleLog.error("Error during shutdown ({})", context, error);
    }

    // ---- Connection & Proxy Request Boundary Events ----

    public void onConnectionOpened(Client client) {
        activeConnectionsCounter.add(1);
        lifecycleLog.debug("Client connection opened: {}:{}", client.clientIp(), client.clientPort());
    }

    public void onConnectionClosed(Client client) {
        activeConnectionsCounter.add(-1);
        lifecycleLog.debug("Client connection closed: {}:{}", client.clientIp(), client.clientPort());
    }

    public void onConnectionFailure(Client client, Throwable error) {
        lifecycleLog.error("Unhandled failure in proxy relay for client {}:{}",
                client.clientIp(), client.clientPort(), error);
    }

    public void onDownstreamError(Client client, Throwable error, int statusCode) {
        proxyRequestsCounter.add(1, Attributes.of(
                ATTR_HTTP_METHOD, "UNKNOWN",
                ATTR_HTTP_STATUS, (long) statusCode,
                ATTR_CLUSTER, "none",
                ATTR_ROUTE_STATUS, "malformed"
        ));
        if (statusCode >= 500) {
            accessLog.error("Downstream I/O error -> {} client={}", statusCode, client.clientIp(), error);
        } else {
            accessLog.warn("Malformed downstream request -> {} client={} reason={}",
                    statusCode, client.clientIp(), error.getMessage());
        }
    }

    public void onRequestCompleted(
            HttpRequest request,
            HttpResponse response,
            Client client,
            Cluster cluster,
            Server server,
            Span serverSpan,
            double durationMs
    ) {
        String clusterName = cluster != null ? cluster.name() : "none";
        String upstreamUrl = server != null ? server.getUrl() : "none";

        serverSpan.setAttribute(ATTR_HTTP_STATUS, (long) response.getStatus());
        serverSpan.setAttribute(ATTR_CLUSTER, clusterName);

        injectResponseTraceHeaders(serverSpan.getSpanContext(), response, durationMs);
        recordProxyRequest(request, response.getStatus(), clusterName, "found", durationMs);

        accessLog.info("{} {} -> {} ({} ms) client={} cluster={} upstream={}",
                request.getMethod(),
                request.getPath(),
                response.getStatus(),
                String.format(Locale.ROOT, "%.2f", durationMs),
                client.clientIp(),
                clusterName,
                upstreamUrl);
    }

    public void onRequestFailed(
            HttpRequest request,
            Client client,
            Cluster cluster,
            Server server,
            Span serverSpan,
            Throwable error,
            int statusCode,
            double durationMs
    ) {
        String clusterName = cluster != null ? cluster.name() : "none";
        String upstreamUrl = server != null ? server.getUrl() : "none";
        String routeStatus = classifyRouteStatus(error, statusCode);

        recordSpanError(serverSpan, error);
        serverSpan.setAttribute(ATTR_HTTP_STATUS, (long) statusCode);
        serverSpan.setAttribute(ATTR_CLUSTER, clusterName);
        recordProxyRequest(request, statusCode, clusterName, routeStatus, durationMs);

        if (statusCode >= 500) {
            accessLog.error("{} {} -> {} ({} ms) client={} cluster={} upstream={} error={}",
                    request.getMethod(), request.getPath(), statusCode,
                    String.format(Locale.ROOT, "%.2f", durationMs),
                    client.clientIp(), clusterName, upstreamUrl, error.getMessage(), error);
        } else {
            accessLog.warn("{} {} -> {} ({} ms) client={} reason={}",
                    request.getMethod(), request.getPath(), statusCode,
                    String.format(Locale.ROOT, "%.2f", durationMs),
                    client.clientIp(), error.getMessage());
        }
    }

    // ---- Upstream & Load Balancing Events ----

    public void onUpstreamSelected(Cluster cluster, Server server) {
        upstreamLog.debug("Selected upstream {} in cluster '{}' (strategy={}, activeConns={})",
                server.getUrl(), cluster.name(), cluster.strategy(), server.getActiveConns());
    }

    public void onUpstreamAttemptSuccess(Cluster cluster, Server server, Span upstreamSpan, int statusCode, double durationMs) {
        upstreamSpan.setAttribute(ATTR_HTTP_STATUS, (long) statusCode);
        recordUpstreamAttempt(cluster, server, "success", durationMs);
        upstreamLog.debug("Upstream HTTP {} from {} in {} ms (cluster='{}')",
                statusCode, server.getUrl(), String.format(Locale.ROOT, "%.2f", durationMs), cluster.name());
    }

    public void onUpstreamEmptyResponse(
            Cluster cluster,
            Server server,
            Span upstreamSpan,
            int attempt,
            int maxAttempts,
            double durationMs
    ) {
        recordUpstreamAttempt(cluster, server, "empty_response", durationMs);
        upstreamLog.warn("Upstream server {} returned empty response (attempt {}/{}, cluster='{}')",
                server != null ? server.getUrl() : "unknown", attempt, maxAttempts, cluster.name());
    }

    public void onUpstreamAttemptRetry(
            Cluster cluster,
            Server server,
            Span upstreamSpan,
            int attempt,
            int maxAttempts,
            double durationMs,
            Throwable error
    ) {
        recordSpanError(upstreamSpan, error);
        recordUpstreamAttempt(cluster, server, "io_error", durationMs);
        recordUpstreamRetry(cluster);
        upstreamLog.warn("Upstream I/O failure on attempt {}/{} for cluster '{}' (server={}); retrying: {}",
                attempt, maxAttempts, cluster.name(),
                server != null ? server.getUrl() : "unknown", error.getMessage());
    }

    public void onUpstreamExhausted(Cluster cluster, Server server, Span upstreamSpan, double durationMs, Throwable error) {
        recordSpanError(upstreamSpan, error);
        recordUpstreamAttempt(cluster, server, "io_error", durationMs);
    }

    // ---- Trace Context & Span Building ----

    public Context extractContext(HttpRequest request) {
        if (request == null) {
            return Context.current();
        }
        return openTelemetry.getPropagators()
                .getTextMapPropagator()
                .extract(Context.current(), request, REQUEST_GETTER);
    }

    public void injectContext(Context context, HttpRequest request) {
        if (!propagateTraceHeaders || request == null || context == null) {
            return;
        }
        openTelemetry.getPropagators()
                .getTextMapPropagator()
                .inject(context, request, REQUEST_SETTER);
    }

    public void injectResponseTraceHeaders(SpanContext spanContext, HttpResponse response, double durationMs) {
        if (!propagateTraceHeaders || response == null) {
            return;
        }
        if (spanContext != null && spanContext.isValid()) {
            String traceId = spanContext.getTraceId();
            String spanId = spanContext.getSpanId();
            String traceFlags = spanContext.getTraceFlags().asHex();
            response.setHeader(HttpHeader.X_TRACE_ID, traceId);
            response.setHeader(HttpHeader.TRACEPARENT, String.format("00-%s-%s-%s", traceId, spanId, traceFlags));
        }
        response.setHeader(HttpHeader.SERVER_TIMING, String.format(Locale.ROOT, "jvmux;dur=%.2f", durationMs));
    }

    public Span startServerSpan(Context parentContext, HttpRequest request, Client client) {
        String method = request != null && request.getMethod() != null ? request.getMethod().name() : "UNKNOWN";
        String path = request != null && request.getPath() != null ? request.getPath() : "/";

        SpanBuilder builder = tracer.spanBuilder(method + " " + path)
                .setParent(parentContext != null ? parentContext : Context.current())
                .setSpanKind(SpanKind.SERVER)
                .setAttribute(ATTR_HTTP_METHOD, method)
                .setAttribute(ATTR_URL_PATH, path);

        if (client != null && client.clientIp() != null) {
            builder.setAttribute(ATTR_CLIENT_ADDRESS, client.clientIp());
        }
        return builder.startSpan();
    }

    public Span startUpstreamSpan(Cluster cluster, Server server, int attempt) {
        String clusterName = cluster != null ? cluster.name() : "unknown";
        SpanBuilder builder = tracer.spanBuilder("upstream " + clusterName)
                .setParent(Context.current())
                .setSpanKind(SpanKind.CLIENT)
                .setAttribute(ATTR_CLUSTER, clusterName)
                .setAttribute(ATTR_UPSTREAM_ATTEMPT, (long) attempt);

        if (cluster != null && cluster.strategy() != null) {
            builder.setAttribute(ATTR_STRATEGY, cluster.strategy().name());
        }
        if (server != null) {
            builder.setAttribute(ATTR_SERVER_ADDRESS, server.getHost())
                    .setAttribute(ATTR_SERVER_PORT, (long) server.getPort());
        }
        return builder.startSpan();
    }

    public static void recordSpanError(Span span, Throwable error) {
        if (span == null || error == null) {
            return;
        }
        span.recordException(error);
        span.setAttribute(ATTR_ERROR_TYPE, error.getClass().getSimpleName());
        span.setStatus(StatusCode.ERROR, error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName());
    }

    public void recordProxyRequest(
            HttpRequest request,
            int statusCode,
            String clusterName,
            String routeStatus,
            double durationMs
    ) {
        String method = request != null && request.getMethod() != null ? request.getMethod().name() : "UNKNOWN";
        Attributes attrs = Attributes.of(
                ATTR_HTTP_METHOD, method,
                ATTR_HTTP_STATUS, (long) statusCode,
                ATTR_CLUSTER, clusterName != null ? clusterName : "none",
                ATTR_ROUTE_STATUS, routeStatus != null ? routeStatus : "unknown"
        );
        proxyRequestsCounter.add(1, attrs);
        proxyDurationHistogram.record(durationMs, attrs);
    }

    public void recordUpstreamAttempt(Cluster cluster, Server server, String outcome, double durationMs) {
        Attributes attrs = Attributes.of(
                ATTR_CLUSTER, cluster != null ? cluster.name() : "unknown",
                ATTR_SERVER_ADDRESS, server != null ? server.getHost() : "unknown",
                ATTR_SERVER_PORT, server != null ? (long) server.getPort() : 0L,
                ATTR_STRATEGY, cluster != null && cluster.strategy() != null ? cluster.strategy().name() : "unknown",
                ATTR_OUTCOME, outcome != null ? outcome : "unknown"
        );
        upstreamRequestsCounter.add(1, attrs);
        upstreamDurationHistogram.record(durationMs, attrs);
    }

    public void recordUpstreamRetry(Cluster cluster) {
        upstreamRetriesCounter.add(1, Attributes.of(
                ATTR_CLUSTER, cluster != null ? cluster.name() : "unknown"
        ));
    }

    private static String classifyRouteStatus(Throwable error, int status) {
        if (error instanceof HttpException) {
            if (status == 404) return "not_found";
            if (status == 405) return "method_not_allowed";
        }
        return "error";
    }

    @Override
    public void close() {
        if (managedSdk != null) {
            lifecycleLog.info("Shutting down OpenTelemetry SDK and flushing pending telemetry");
            try {
                managedSdk.getSdkTracerProvider().shutdown().join(5, TimeUnit.SECONDS);
                managedSdk.getSdkMeterProvider().shutdown().join(5, TimeUnit.SECONDS);
                managedSdk.getSdkLoggerProvider().shutdown().join(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                lifecycleLog.warn("Error shutting down OpenTelemetry SDK cleanly", e);
            }
        }
    }
}
