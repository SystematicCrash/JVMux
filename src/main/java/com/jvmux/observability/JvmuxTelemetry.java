package com.jvmux.observability;

import com.jvmux.config.TelemetryConfig;
import com.jvmux.network.http.constant.HttpHeader;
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
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Core OpenTelemetry integration managing SDK lifecycle, trace propagation,
 * span builders, and metric instruments for JVMux.
 */
public final class JvmuxTelemetry implements AutoCloseable {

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

        /**
         * Reads a propagation header from the request, falling back to lowercase lookup.
         */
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

    private final @NotNull OpenTelemetry openTelemetry;
    private final @NotNull Tracer tracer;
    private final boolean propagateTraceHeaders;
    private final @Nullable OpenTelemetrySdk managedSdk;
    private final @NotNull JvmuxEventListener eventListener;

    private final @NotNull LongCounter proxyRequestsCounter;
    private final @NotNull DoubleHistogram proxyDurationHistogram;
    private final @NotNull LongUpDownCounter activeConnectionsCounter;
    private final @NotNull LongCounter upstreamRequestsCounter;
    private final @NotNull DoubleHistogram upstreamDurationHistogram;
    private final @NotNull LongCounter upstreamRetriesCounter;

    private JvmuxTelemetry(
            @NotNull OpenTelemetry openTelemetry,
            @Nullable OpenTelemetrySdk managedSdk,
            boolean propagateTraceHeaders,
            boolean includeStackTrace
    ) {
        this.openTelemetry = openTelemetry;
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

        this.eventListener = new JvmuxEventListener(this, includeStackTrace);
    }

    public static @NotNull JvmuxTelemetry noop() {
        return new JvmuxTelemetry(OpenTelemetry.noop(), null, false, resolveIncludeStackTrace(false));
    }

    public static @NotNull JvmuxTelemetry forTesting(@NotNull OpenTelemetry openTelemetry, boolean propagateTraceHeaders) {
        return forTesting(openTelemetry, propagateTraceHeaders, false);
    }

    /**
     * Creates a test telemetry instance with configurable trace propagation and stack trace logging.
     */
    public static @NotNull JvmuxTelemetry forTesting(
            @NotNull OpenTelemetry openTelemetry,
            boolean propagateTraceHeaders,
            boolean includeStackTrace
    ) {
        OpenTelemetryAppender.install(openTelemetry);
        return new JvmuxTelemetry(openTelemetry, null, propagateTraceHeaders, includeStackTrace);
    }

    /**
     * Builds and registers an {@link OpenTelemetrySdk}-backed telemetry instance from {@code config},
     * or returns {@link #noop()} when telemetry is disabled.
     */
    public static @NotNull JvmuxTelemetry fromConfig(@Nullable TelemetryConfig config) {
        TelemetryConfig effective = config != null ? config : new TelemetryConfig();
        if (!effective.isEnabled()) {
            JvmuxEventListener.logTelemetryDisabled();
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
            JvmuxEventListener.logOtlpConfigured(serviceName, endpoint);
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
            JvmuxEventListener.logLocalTelemetryMode(serviceName);
        }

        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
                .setTracerProvider(tracerBuilder.build())
                .setMeterProvider(meterBuilder.build())
                .setLoggerProvider(loggerBuilder.build())
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                .build();

        OpenTelemetryAppender.install(sdk);
        boolean includeStackTrace = resolveIncludeStackTrace(effective.isIncludeStackTrace());
        return new JvmuxTelemetry(sdk, sdk, effective.isPropagateTraceHeaders(), includeStackTrace);
    }

    /**
     * Resolves whether error logs include stack traces, giving precedence to {@code jvmux.log.stacktrace}.
     */
    private static boolean resolveIncludeStackTrace(boolean configDefault) {
        String sysProp = System.getProperty("jvmux.log.stacktrace");
        if (sysProp != null && !sysProp.isBlank()) {
            return Boolean.parseBoolean(sysProp.trim());
        }
        return configDefault;
    }

    /**
     * Resolves the OTLP endpoint from config, system property {@code otel.exporter.otlp.endpoint},
     * or environment variable {@code OTEL_EXPORTER_OTLP_ENDPOINT}.
     */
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

    public @NotNull JvmuxEventListener events() {
        return eventListener;
    }

    public @NotNull OpenTelemetry getOpenTelemetry() {
        return openTelemetry;
    }

    public @NotNull Tracer getTracer() {
        return tracer;
    }

    /**
     * Extracts an OpenTelemetry {@link Context} from the incoming request's propagation headers.
     */
    public @NotNull Context extractContext(@NotNull HttpRequest request) {
        return openTelemetry.getPropagators()
                .getTextMapPropagator()
                .extract(Context.current(), request, REQUEST_GETTER);
    }

    /**
     * Injects W3C trace context headers into an outgoing upstream request when propagation is enabled.
     */
    public void injectContext(@NotNull Context context, @NotNull HttpRequest request) {
        if (!propagateTraceHeaders) {
            return;
        }
        openTelemetry.getPropagators()
                .getTextMapPropagator()
                .inject(context, request, REQUEST_SETTER);
    }

    /**
     * Adds {@code X-Trace-Id}, {@code traceparent}, and {@code Server-Timing} headers to the client response
     * when trace propagation is enabled.
     */
    public void injectResponseTraceHeaders(
            @NotNull SpanContext spanContext,
            @NotNull HttpResponse response,
            double durationMs
    ) {
        if (!propagateTraceHeaders) {
            return;
        }
        if (spanContext.isValid()) {
            String traceId = spanContext.getTraceId();
            String spanId = spanContext.getSpanId();
            String traceFlags = spanContext.getTraceFlags().asHex();
            response.setHeader(HttpHeader.X_TRACE_ID, traceId);
            response.setHeader(HttpHeader.TRACEPARENT, String.format("00-%s-%s-%s", traceId, spanId, traceFlags));
        }
        response.setHeader(HttpHeader.SERVER_TIMING, String.format(Locale.ROOT, "jvmux;dur=%.2f", durationMs));
    }

    /**
     * Starts a {@link SpanKind#SERVER} span for an incoming client HTTP request.
     */
    public @NotNull Span startServerSpan(
            @NotNull Context parentContext,
            @NotNull HttpRequest request,
            @NotNull Client client
    ) {
        String method = request.getMethod().name();
        String path = request.getPath();

        return tracer.spanBuilder(method + " " + path)
                .setParent(parentContext)
                .setSpanKind(SpanKind.SERVER)
                .setAttribute(ATTR_HTTP_METHOD, method)
                .setAttribute(ATTR_URL_PATH, path)
                .setAttribute(ATTR_CLIENT_ADDRESS, client.clientIp())
                .startSpan();
    }

    /**
     * Starts a child {@link SpanKind#CLIENT} span for an upstream attempt to {@code server}.
     */
    public @NotNull Span startUpstreamSpan(@NotNull Cluster cluster, @NotNull Server server, int attempt) {
        return tracer.spanBuilder("upstream " + cluster.name())
                .setParent(Context.current())
                .setSpanKind(SpanKind.CLIENT)
                .setAttribute(ATTR_CLUSTER, cluster.name())
                .setAttribute(ATTR_UPSTREAM_ATTEMPT, (long) attempt)
                .setAttribute(ATTR_STRATEGY, cluster.strategy().name())
                .setAttribute(ATTR_SERVER_ADDRESS, server.getHost())
                .setAttribute(ATTR_SERVER_PORT, (long) server.getPort())
                .startSpan();
    }

    /**
     * Records an exception, {@code error.type} attribute, and {@link StatusCode#ERROR} on {@code span}.
     */
    public static void recordSpanError(@NotNull Span span, @NotNull Throwable error) {
        span.recordException(error);
        span.setAttribute(ATTR_ERROR_TYPE, error.getClass().getSimpleName());
        span.setStatus(StatusCode.ERROR, error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName());
    }

    public void recordActiveConnectionDelta(long delta) {
        activeConnectionsCounter.add(delta);
    }

    /**
     * Increments the proxy request counter for a malformed downstream request.
     */
    public void recordMalformedRequest(int statusCode) {
        proxyRequestsCounter.add(1, Attributes.of(
                ATTR_HTTP_METHOD, "UNKNOWN",
                ATTR_HTTP_STATUS, (long) statusCode,
                ATTR_CLUSTER, "none",
                ATTR_ROUTE_STATUS, "malformed"
        ));
    }

    /**
     * Records request count and duration histogram metrics for a handled proxy request.
     */
    public void recordProxyRequest(
            @NotNull HttpRequest request,
            int statusCode,
            @NotNull String clusterName,
            @NotNull String routeStatus,
            double durationMs
    ) {
        Attributes attrs = Attributes.of(
                ATTR_HTTP_METHOD, request.getMethod().name(),
                ATTR_HTTP_STATUS, (long) statusCode,
                ATTR_CLUSTER, clusterName,
                ATTR_ROUTE_STATUS, routeStatus
        );
        proxyRequestsCounter.add(1, attrs);
        proxyDurationHistogram.record(durationMs, attrs);
    }

    /**
     * Records attempt count and round-trip duration metrics for an upstream server call.
     */
    public void recordUpstreamAttempt(
            @NotNull Cluster cluster,
            @NotNull Server server,
            @NotNull String outcome,
            double durationMs
    ) {
        Attributes attrs = Attributes.of(
                ATTR_CLUSTER, cluster.name(),
                ATTR_SERVER_ADDRESS, server.getHost(),
                ATTR_SERVER_PORT, (long) server.getPort(),
                ATTR_STRATEGY, cluster.strategy().name(),
                ATTR_OUTCOME, outcome
        );
        upstreamRequestsCounter.add(1, attrs);
        upstreamDurationHistogram.record(durationMs, attrs);
    }

    public void recordUpstreamRetry(@NotNull Cluster cluster) {
        upstreamRetriesCounter.add(1, Attributes.of(ATTR_CLUSTER, cluster.name()));
    }

    /**
     * Shuts down and flushes the managed OpenTelemetry trace, metric, and log providers.
     */
    @Override
    public void close() {
        if (managedSdk != null) {
            JvmuxEventListener.logTelemetryShutdownStarted();
            try {
                managedSdk.getSdkTracerProvider().shutdown().join(5, TimeUnit.SECONDS);
                managedSdk.getSdkMeterProvider().shutdown().join(5, TimeUnit.SECONDS);
                managedSdk.getSdkLoggerProvider().shutdown().join(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                JvmuxEventListener.logTelemetryShutdownError(e);
            }
        }
    }
}
