package com.jvmux.network.proxy;

import com.jvmux.network.balancer.BalancingStrategy;
import com.jvmux.network.balancer.LoadBalancer;
import com.jvmux.network.http.exception.ErrorHandler;
import com.jvmux.network.http.exception.HttpException;
import com.jvmux.network.http.model.HttpRequest;
import com.jvmux.network.http.model.HttpResponse;
import com.jvmux.network.model.Client;
import com.jvmux.network.model.Cluster;
import com.jvmux.network.model.Server;
import com.jvmux.network.routing.RouteTree;
import com.jvmux.observability.JvmuxTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.Socket;
import java.util.Locale;
import java.util.Objects;

public class ProxyRelay implements Runnable, AutoCloseable {

    private static final Logger log = LogManager.getLogger(ProxyRelay.class);

    private final UpstreamHandler upstream;
    private final DownstreamHandler downstream;
    private final Client client;
    private final JvmuxTelemetry telemetry;

    public ProxyRelay(Socket clientSocket, RouteTree routeTree) throws IOException {
        this(clientSocket, routeTree, JvmuxTelemetry.noop());
    }

    public ProxyRelay(Socket clientSocket, RouteTree routeTree, JvmuxTelemetry telemetry) throws IOException {
        this.client = Client.from(clientSocket);
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry cannot be null");
        this.downstream = new DownstreamHandler(clientSocket);
        this.upstream = new UpstreamHandler(routeTree, this.client, this.telemetry);
    }

    public ProxyRelay(Socket clientSocket, RouteTree routeTree, LoadBalancer loadBalancer) throws IOException {
        this(clientSocket, routeTree, loadBalancer, JvmuxTelemetry.noop());
    }

    public ProxyRelay(Socket clientSocket, RouteTree routeTree, LoadBalancer loadBalancer, JvmuxTelemetry telemetry) throws IOException {
        this.client = Client.from(clientSocket);
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry cannot be null");
        this.downstream = new DownstreamHandler(clientSocket);
        this.upstream = new UpstreamHandler(routeTree, this.client, loadBalancer, this.telemetry);
    }

    public ProxyRelay(Socket clientSocket, RouteTree routeTree, BalancingStrategy strategy) throws IOException {
        this(clientSocket, routeTree, strategy, JvmuxTelemetry.noop());
    }

    public ProxyRelay(Socket clientSocket, RouteTree routeTree, BalancingStrategy strategy, JvmuxTelemetry telemetry) throws IOException {
        this.client = Client.from(clientSocket);
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry cannot be null");
        this.downstream = new DownstreamHandler(clientSocket);
        this.upstream = new UpstreamHandler(routeTree, this.client, strategy, this.telemetry);
    }

    @Override
    public void run() {
        telemetry.recordConnectionOpened();
        log.debug("Proxy relay started for client {}:{}", client.clientIp(), client.clientPort());
        try (this) {
            connectionLoop();
        } catch (Exception e) {
            log.error("Unexpected failure in proxy relay for client {}:{}",
                    client.clientIp(), client.clientPort(), e);
        } finally {
            telemetry.recordConnectionClosed();
        }
    }

    private void connectionLoop() {
        while (downstream.isConnected()) {
            HttpRequest request = downstream.receive();

            if (request == null) {
                break;
            }

            long startNanos = System.nanoTime();
            Context parentContext = telemetry.extractContext(request);
            Span serverSpan = telemetry.startServerSpan(parentContext, request, client);

            try (Scope ignored = serverSpan.makeCurrent()) {
                HttpResponse response = upstream.forward(request);
                double durationMs = (System.nanoTime() - startNanos) / 1_000_000.0;

                Cluster cluster = upstream.getCurrentCluster();
                Server server = upstream.getCurrentServer();
                String clusterName = cluster != null ? cluster.name() : "none";
                String upstreamUrl = server != null ? server.getUrl() : "none";

                serverSpan.setAttribute(JvmuxTelemetry.ATTR_HTTP_STATUS, (long) response.getStatus());
                serverSpan.setAttribute(JvmuxTelemetry.ATTR_CLUSTER, clusterName);

                telemetry.injectResponseTraceHeaders(serverSpan.getSpanContext(), response, durationMs);
                telemetry.recordProxyRequest(request, response.getStatus(), clusterName, "found", durationMs);

                log.info("{} {} -> {} ({} ms) client={} cluster={} upstream={}",
                        request.getMethod(),
                        request.getPath(),
                        response.getStatus(),
                        String.format(Locale.ROOT, "%.2f", durationMs),
                        client.clientIp(),
                        clusterName,
                        upstreamUrl);

                downstream.forward(response);

                if (response.isCloseConnection()) {
                    upstream.close();
                }
            } catch (Exception e) {
                double durationMs = (System.nanoTime() - startNanos) / 1_000_000.0;
                int status = ErrorHandler.statusOf(e);
                Cluster cluster = upstream.getCurrentCluster();
                String clusterName = cluster != null ? cluster.name() : "none";
                String routeStatus = classifyRouteStatus(e, status);

                JvmuxTelemetry.recordSpanError(serverSpan, e);
                serverSpan.setAttribute(JvmuxTelemetry.ATTR_HTTP_STATUS, (long) status);
                telemetry.recordProxyRequest(request, status, clusterName, routeStatus, durationMs);

                if (status >= 500) {
                    log.error("{} {} -> {} ({} ms) client={} cluster={} error={}",
                            request.getMethod(), request.getPath(), status,
                            String.format(Locale.ROOT, "%.2f", durationMs),
                            client.clientIp(), clusterName, e.getMessage(), e);
                } else {
                    log.warn("{} {} -> {} ({} ms) client={} reason={}",
                            request.getMethod(), request.getPath(), status,
                            String.format(Locale.ROOT, "%.2f", durationMs),
                            client.clientIp(), e.getMessage());
                }

                HttpResponse errorResponse = ErrorHandler.toResponse(e);
                telemetry.injectResponseTraceHeaders(serverSpan.getSpanContext(), errorResponse, durationMs);
                downstream.forwardErr(errorResponse);
                break;
            } finally {
                serverSpan.end();
            }
        }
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
        try {
            upstream.close();
        } finally {
            downstream.close();
        }
    }
}
