package com.jvmux.observability;

import com.jvmux.config.JvmuxConfig;
import com.jvmux.network.http.exception.HttpException;
import com.jvmux.network.http.model.HttpRequest;
import com.jvmux.network.http.model.HttpResponse;
import com.jvmux.network.model.Client;
import com.jvmux.network.model.Cluster;
import com.jvmux.network.model.Server;
import io.opentelemetry.api.trace.Span;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Locale;

/**
 * Centralized event listener responsible for emitting structured Log4j 2 logs
 * alongside OpenTelemetry span attributes and metrics via {@link JvmuxTelemetry}.
 */
public final class JvmuxEventListener {

    private static final Logger lifecycleLog = LogManager.getLogger("com.jvmux.lifecycle");
    private static final Logger accessLog = LogManager.getLogger("com.jvmux.access");
    private static final Logger upstreamLog = LogManager.getLogger("com.jvmux.upstream");

    private final @NotNull JvmuxTelemetry telemetry;
    private final boolean includeStackTrace;

    JvmuxEventListener(@NotNull JvmuxTelemetry telemetry, boolean includeStackTrace) {
        this.telemetry = telemetry;
        this.includeStackTrace = includeStackTrace;
    }

    /* Pre-runtime Bootstrap Events */

    public static void logBootstrapStarted() {
        lifecycleLog.info("Bootstrapping JVMux...");
    }

    public static void logConfigSource(@NotNull String source, @NotNull String location) {
        lifecycleLog.info("Loading configuration from {}: {}", source, location);
    }

    public static void logStartupFailure(@NotNull Throwable error) {
        logError(lifecycleLog, Level.FATAL, Boolean.getBoolean("jvmux.log.stacktrace"), error,
                "JVMux failed to start cleanly");
    }

    static void logTelemetryDisabled() {
        lifecycleLog.info("OpenTelemetry telemetry is disabled via configuration");
    }

    static void logOtlpConfigured(@NotNull String serviceName, @NotNull String endpoint) {
        lifecycleLog.info("Configuring OTLP gRPC exporters for service '{}' -> endpoint '{}'", serviceName, endpoint);
    }

    static void logLocalTelemetryMode(@NotNull String serviceName) {
        lifecycleLog.info("OpenTelemetry SDK initialized in local mode for service '{}' (no OTLP endpoint configured)", serviceName);
    }

    static void logTelemetryShutdownStarted() {
        lifecycleLog.info("Shutting down OpenTelemetry SDK and flushing pending telemetry");
    }

    static void logTelemetryShutdownError(@NotNull Throwable error) {
        logError(lifecycleLog, Level.WARN, Boolean.getBoolean("jvmux.log.stacktrace"), error,
                "Error shutting down OpenTelemetry SDK cleanly");
    }

    /* Runtime Lifecycle Events */

    public void onRuntimeInitialized(@NotNull JvmuxConfig config) {
        lifecycleLog.info("Initialized JVMux runtime (clusters={}, routes={}, telemetryEnabled={})",
                config.getClusters().size(),
                config.getRoutes().size(),
                config.getTelemetry().isEnabled());
    }

    public void onListenerStarted(@NotNull String host, int port, int backlog) {
        lifecycleLog.info("JVMux is up and running on {}:{} (backlog={})", host, port, backlog);
    }

    public void onAcceptError(@NotNull Throwable error) {
        logError(lifecycleLog, Level.ERROR, includeStackTrace, error,
                "Error accepting incoming client connection");
    }

    public void onShutdownStarted() {
        lifecycleLog.info("Shutting down JVMux listener and worker threads...");
    }

    public void onShutdownCompleted() {
        lifecycleLog.info("JVMux shutdown complete");
    }

    public void onShutdownError(@NotNull String context, @NotNull Throwable error) {
        logError(lifecycleLog, Level.ERROR, includeStackTrace, error,
                "Error during shutdown ({})", context);
    }

    /* Connection & Proxy Request Boundary Events */

    public void onConnectionOpened(@NotNull Client client) {
        telemetry.recordActiveConnectionDelta(1);
        lifecycleLog.debug("Client connection opened: {}:{}", client.clientIp(), client.clientPort());
    }

    public void onConnectionClosed(@NotNull Client client) {
        telemetry.recordActiveConnectionDelta(-1);
        lifecycleLog.debug("Client connection closed: {}:{}", client.clientIp(), client.clientPort());
    }

    public void onConnectionFailure(@NotNull Client client, @NotNull Throwable error) {
        logError(lifecycleLog, Level.ERROR, includeStackTrace, error,
                "Unhandled failure in proxy relay for client {}:{}",
                client.clientIp(), client.clientPort());
    }

    /**
     * Records a malformed or failed downstream request metric and logs the failure.
     */
    public void onDownstreamError(@NotNull Client client, @NotNull Throwable error, int statusCode) {
        telemetry.recordMalformedRequest(statusCode);
        if (statusCode >= 500) {
            logError(accessLog, Level.ERROR, includeStackTrace, error,
                    "Downstream I/O error -> {} client={}", statusCode, client.clientIp());
            return;
        }
        accessLog.warn("Malformed downstream request -> {} client={} reason={}",
                statusCode, client.clientIp(), errorSummary(error));
    }

    /**
     * Annotates the server span, injects response trace headers, records proxy metrics,
     * and emits an access log entry for a completed request.
     */
    public void onRequestCompleted(
            @NotNull HttpRequest request,
            @NotNull HttpResponse response,
            @NotNull Client client,
            @NotNull Cluster cluster,
            @NotNull Server server,
            @NotNull Span serverSpan,
            double durationMs
    ) {
        serverSpan.setAttribute(JvmuxTelemetry.ATTR_HTTP_STATUS, (long) response.getStatus());
        serverSpan.setAttribute(JvmuxTelemetry.ATTR_CLUSTER, cluster.name());

        telemetry.injectResponseTraceHeaders(serverSpan.getSpanContext(), response, durationMs);
        telemetry.recordProxyRequest(request, response.getStatus(), cluster.name(), "found", durationMs);

        accessLog.info("{} {} -> {} ({} ms) client={} cluster={} upstream={}",
                request.getMethod(),
                request.getPath(),
                response.getStatus(),
                String.format(Locale.ROOT, "%.2f", durationMs),
                client.clientIp(),
                cluster.name(),
                server.getUrl());
    }

    /**
     * Marks the server span with error details, records failure metrics, and logs the failed request.
     */
    public void onRequestFailed(
            @NotNull HttpRequest request,
            @NotNull Client client,
            @Nullable Cluster cluster,
            @Nullable Server server,
            @NotNull Span serverSpan,
            @NotNull Throwable error,
            int statusCode,
            double durationMs
    ) {
        String clusterName = cluster != null ? cluster.name() : "none";
        String upstreamUrl = server != null ? server.getUrl() : "none";
        String routeStatus = classifyRouteStatus(error, statusCode);

        JvmuxTelemetry.recordSpanError(serverSpan, error);
        serverSpan.setAttribute(JvmuxTelemetry.ATTR_HTTP_STATUS, (long) statusCode);
        serverSpan.setAttribute(JvmuxTelemetry.ATTR_CLUSTER, clusterName);
        telemetry.recordProxyRequest(request, statusCode, clusterName, routeStatus, durationMs);

        if (statusCode >= 500) {
            logError(accessLog, Level.ERROR, includeStackTrace, error,
                    "{} {} -> {} ({} ms) client={} cluster={} upstream={}",
                    request.getMethod(), request.getPath(), statusCode,
                    String.format(Locale.ROOT, "%.2f", durationMs),
                    client.clientIp(), clusterName, upstreamUrl);
            return;
        }
        accessLog.warn("{} {} -> {} ({} ms) client={} reason={}",
                request.getMethod(), request.getPath(), statusCode,
                String.format(Locale.ROOT, "%.2f", durationMs),
                client.clientIp(), errorSummary(error));
    }

    /* Upstream & Load Balancing Events */

    public void onUpstreamSelected(@NotNull Cluster cluster, @NotNull Server server) {
        upstreamLog.debug("Selected upstream {} in cluster '{}' (strategy={}, activeConns={})",
                server.getUrl(), cluster.name(), cluster.strategy(), server.getActiveConns());
    }

    /**
     * Records a successful upstream attempt on the span and metrics, and logs it at debug level.
     */
    public void onUpstreamAttemptSuccess(
            @NotNull Cluster cluster,
            @NotNull Server server,
            @NotNull Span upstreamSpan,
            int statusCode,
            double durationMs
    ) {
        upstreamSpan.setAttribute(JvmuxTelemetry.ATTR_HTTP_STATUS, (long) statusCode);
        telemetry.recordUpstreamAttempt(cluster, server, "success", durationMs);
        upstreamLog.debug("Upstream HTTP {} from {} in {} ms (cluster='{}')",
                statusCode, server.getUrl(), String.format(Locale.ROOT, "%.2f", durationMs), cluster.name());
    }

    /**
     * Records an {@code empty_response} upstream attempt metric and logs a retry warning.
     */
    public void onUpstreamEmptyResponse(
            @NotNull Cluster cluster,
            @NotNull Server server,
            int attempt,
            int maxAttempts,
            double durationMs
    ) {
        telemetry.recordUpstreamAttempt(cluster, server, "empty_response", durationMs);
        upstreamLog.warn("Upstream server {} returned empty response (attempt {}/{}, cluster='{}')",
                server.getUrl(), attempt, maxAttempts, cluster.name());
    }

    /**
     * Records an I/O failure and retry metric for an upstream attempt and logs a warning.
     */
    public void onUpstreamAttemptRetry(
            @NotNull Cluster cluster,
            @NotNull Server server,
            @NotNull Span upstreamSpan,
            int attempt,
            int maxAttempts,
            double durationMs,
            @NotNull Throwable error
    ) {
        JvmuxTelemetry.recordSpanError(upstreamSpan, error);
        telemetry.recordUpstreamAttempt(cluster, server, "io_error", durationMs);
        telemetry.recordUpstreamRetry(cluster);
        upstreamLog.warn("Upstream I/O failure on attempt {}/{} for cluster '{}' (server={}); retrying: {}",
                attempt, maxAttempts, cluster.name(), server.getUrl(), errorSummary(error));
    }

    /**
     * Records the final {@code io_error} span status and attempt metric when upstream retries are exhausted.
     */
    public void onUpstreamExhausted(
            @NotNull Cluster cluster,
            @NotNull Server server,
            @NotNull Span upstreamSpan,
            double durationMs,
            @NotNull Throwable error
    ) {
        JvmuxTelemetry.recordSpanError(upstreamSpan, error);
        telemetry.recordUpstreamAttempt(cluster, server, "io_error", durationMs);
    }

    /**
     * Formats and logs an error message, appending the full {@link Throwable} when stack traces are enabled.
     */
    private static void logError(
            @NotNull Logger logger,
            @NotNull Level level,
            boolean includeStackTrace,
            @NotNull Throwable error,
            @NotNull String basePattern,
            Object... baseArgs
    ) {
        String pattern = basePattern + " error={}";
        String summary = errorSummary(error);
        if (includeStackTrace) {
            Object[] params = Arrays.copyOf(baseArgs, baseArgs.length + 2);
            params[baseArgs.length] = summary;
            params[baseArgs.length + 1] = error;
            logger.log(level, pattern, params);
            return;
        }
        Object[] params = Arrays.copyOf(baseArgs, baseArgs.length + 1);
        params[baseArgs.length] = summary;
        logger.log(level, pattern, params);
    }

    /**
     * Builds a concise single-line summary containing the exception type, message, and direct cause.
     */
    private static @NotNull String errorSummary(@NotNull Throwable error) {
        String type = error.getClass().getSimpleName();
        String msg = error.getMessage();
        StringBuilder sb = new StringBuilder(type);
        if (msg != null && !msg.isBlank()) {
            sb.append(": ").append(msg);
        }
        Throwable cause = error.getCause();
        if (cause != null && cause != error) {
            sb.append(" (caused by ").append(cause.getClass().getSimpleName());
            if (cause.getMessage() != null && !cause.getMessage().isBlank()) {
                sb.append(": ").append(cause.getMessage());
            }
            sb.append(')');
        }
        return sb.toString();
    }

    /**
     * Maps HTTP routing exceptions to telemetry {@code jvmux.route.status} attribute values.
     */
    private static @NotNull String classifyRouteStatus(@NotNull Throwable error, int status) {
        if (error instanceof HttpException) {
            if (status == 404) return "not_found";
            if (status == 405) return "method_not_allowed";
        }
        return "error";
    }
}
