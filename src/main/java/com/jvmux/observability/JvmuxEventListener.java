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

import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;

/**
 * Centralized event listener responsible for emitting structured Log4j 2 logs
 * alongside OpenTelemetry span attributes and metrics via {@link JvmuxTelemetry}.
 */
public final class JvmuxEventListener {

    private static final Logger lifecycleLog = LogManager.getLogger("com.jvmux.lifecycle");
    private static final Logger accessLog = LogManager.getLogger("com.jvmux.access");
    private static final Logger upstreamLog = LogManager.getLogger("com.jvmux.upstream");

    private final JvmuxTelemetry telemetry;
    private final boolean includeStackTrace;

    JvmuxEventListener(JvmuxTelemetry telemetry, boolean includeStackTrace) {
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry cannot be null");
        this.includeStackTrace = includeStackTrace;
    }

    /* Pre-runtime Bootstrap Events */

    public static void logBootstrapStarted() {
        lifecycleLog.info("Bootstrapping JVMux...");
    }

    public static void logConfigSource(String source, String location) {
        lifecycleLog.info("Loading configuration from {}: {}", source, location);
    }

    public static void logStartupFailure(Throwable error) {
        logError(lifecycleLog, Level.FATAL, Boolean.getBoolean("jvmux.log.stacktrace"), error,
                "JVMux failed to start cleanly");
    }

    static void logTelemetryDisabled() {
        lifecycleLog.info("OpenTelemetry telemetry is disabled via configuration");
    }

    static void logOtlpConfigured(String serviceName, String endpoint) {
        lifecycleLog.info("Configuring OTLP gRPC exporters for service '{}' -> endpoint '{}'", serviceName, endpoint);
    }

    static void logLocalTelemetryMode(String serviceName) {
        lifecycleLog.info("OpenTelemetry SDK initialized in local mode for service '{}' (no OTLP endpoint configured)", serviceName);
    }

    static void logTelemetryShutdownStarted() {
        lifecycleLog.info("Shutting down OpenTelemetry SDK and flushing pending telemetry");
    }

    static void logTelemetryShutdownError(Throwable error) {
        logError(lifecycleLog, Level.WARN, Boolean.getBoolean("jvmux.log.stacktrace"), error,
                "Error shutting down OpenTelemetry SDK cleanly");
    }

    /* Runtime Lifecycle Events */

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
        logError(lifecycleLog, Level.ERROR, includeStackTrace, error,
                "Error accepting incoming client connection");
    }

    public void onShutdownStarted() {
        lifecycleLog.info("Shutting down JVMux listener and worker threads...");
    }

    public void onShutdownCompleted() {
        lifecycleLog.info("JVMux shutdown complete");
    }

    public void onShutdownError(String context, Throwable error) {
        logError(lifecycleLog, Level.ERROR, includeStackTrace, error,
                "Error during shutdown ({})", context);
    }

    /* Connection & Proxy Request Boundary Events */

    public void onConnectionOpened(Client client) {
        telemetry.recordActiveConnectionDelta(1);
        lifecycleLog.debug("Client connection opened: {}:{}", client.clientIp(), client.clientPort());
    }

    public void onConnectionClosed(Client client) {
        telemetry.recordActiveConnectionDelta(-1);
        lifecycleLog.debug("Client connection closed: {}:{}", client.clientIp(), client.clientPort());
    }

    public void onConnectionFailure(Client client, Throwable error) {
        logError(lifecycleLog, Level.ERROR, includeStackTrace, error,
                "Unhandled failure in proxy relay for client {}:{}",
                client.clientIp(), client.clientPort());
    }

    public void onDownstreamError(Client client, Throwable error, int statusCode) {
        telemetry.recordMalformedRequest(statusCode);
        if (statusCode >= 500) {
            logError(accessLog, Level.ERROR, includeStackTrace, error,
                    "Downstream I/O error -> {} client={}", statusCode, client.clientIp());
        } else {
            accessLog.warn("Malformed downstream request -> {} client={} reason={}",
                    statusCode, client.clientIp(), errorSummary(error));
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

        serverSpan.setAttribute(JvmuxTelemetry.ATTR_HTTP_STATUS, (long) response.getStatus());
        serverSpan.setAttribute(JvmuxTelemetry.ATTR_CLUSTER, clusterName);

        telemetry.injectResponseTraceHeaders(serverSpan.getSpanContext(), response, durationMs);
        telemetry.recordProxyRequest(request, response.getStatus(), clusterName, "found", durationMs);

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
        } else {
            accessLog.warn("{} {} -> {} ({} ms) client={} reason={}",
                    request.getMethod(), request.getPath(), statusCode,
                    String.format(Locale.ROOT, "%.2f", durationMs),
                    client.clientIp(), errorSummary(error));
        }
    }

    /* Upstream & Load Balancing Events */

    public void onUpstreamSelected(Cluster cluster, Server server) {
        upstreamLog.debug("Selected upstream {} in cluster '{}' (strategy={}, activeConns={})",
                server.getUrl(), cluster.name(), cluster.strategy(), server.getActiveConns());
    }

    public void onUpstreamAttemptSuccess(Cluster cluster, Server server, Span upstreamSpan, int statusCode, double durationMs) {
        upstreamSpan.setAttribute(JvmuxTelemetry.ATTR_HTTP_STATUS, (long) statusCode);
        telemetry.recordUpstreamAttempt(cluster, server, "success", durationMs);
        upstreamLog.debug("Upstream HTTP {} from {} in {} ms (cluster='{}')",
                statusCode, server.getUrl(), String.format(Locale.ROOT, "%.2f", durationMs), cluster.name());
    }

    public void onUpstreamEmptyResponse(
            Cluster cluster,
            Server server,
            int attempt,
            int maxAttempts,
            double durationMs
    ) {
        telemetry.recordUpstreamAttempt(cluster, server, "empty_response", durationMs);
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
        JvmuxTelemetry.recordSpanError(upstreamSpan, error);
        telemetry.recordUpstreamAttempt(cluster, server, "io_error", durationMs);
        telemetry.recordUpstreamRetry(cluster);
        upstreamLog.warn("Upstream I/O failure on attempt {}/{} for cluster '{}' (server={}); retrying: {}",
                attempt, maxAttempts, cluster.name(),
                server != null ? server.getUrl() : "unknown", errorSummary(error));
    }

    public void onUpstreamExhausted(Cluster cluster, Server server, Span upstreamSpan, double durationMs, Throwable error) {
        JvmuxTelemetry.recordSpanError(upstreamSpan, error);
        telemetry.recordUpstreamAttempt(cluster, server, "io_error", durationMs);
    }

    private static void logError(
            Logger logger,
            Level level,
            boolean includeStackTrace,
            Throwable error,
            String basePattern,
            Object... baseArgs
    ) {
        String pattern = basePattern + " error={}";
        String summary = errorSummary(error);
        if (includeStackTrace && error != null) {
            Object[] params = Arrays.copyOf(baseArgs, baseArgs.length + 2);
            params[baseArgs.length] = summary;
            params[baseArgs.length + 1] = error;
            logger.log(level, pattern, params);
        } else {
            Object[] params = Arrays.copyOf(baseArgs, baseArgs.length + 1);
            params[baseArgs.length] = summary;
            logger.log(level, pattern, params);
        }
    }

    private static String errorSummary(Throwable error) {
        if (error == null) {
            return "unknown";
        }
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

    private static String classifyRouteStatus(Throwable error, int status) {
        if (error instanceof HttpException) {
            if (status == 404) return "not_found";
            if (status == 405) return "method_not_allowed";
        }
        return "error";
    }
}
