package com.jvmux.network.proxy;

import com.jvmux.network.balancer.BalancingStrategy;
import com.jvmux.network.balancer.LoadBalancer;
import com.jvmux.network.balancer.LoadBalancerFactory;
import com.jvmux.network.balancer.SelectionContext;
import com.jvmux.network.http.constant.HttpHeader;
import com.jvmux.network.http.exception.HttpException;
import com.jvmux.network.http.io.HttpClient;
import com.jvmux.network.http.model.HttpRequest;
import com.jvmux.network.http.model.HttpResponse;
import com.jvmux.network.model.Client;
import com.jvmux.network.model.Cluster;
import com.jvmux.network.model.Server;
import com.jvmux.network.routing.LookupKind;
import com.jvmux.network.routing.LookupResult;
import com.jvmux.network.routing.RouteTree;
import org.jetbrains.annotations.NotNull;
import com.jvmux.network.tcp.TCPClient;
import com.jvmux.observability.JvmuxTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import lombok.Getter;

import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;

/**
 * Routes HTTP requests to healthy upstream servers, managing connections, retries, and metrics.
 */
public class UpstreamHandler implements AutoCloseable {

    private static final int MAX_ATTEMPTS = 2;

    private final @NotNull RouteTree routeTree;
    private final @NotNull Client client;
    private final LoadBalancer loadBalancer;
    private final @NotNull JvmuxTelemetry telemetry;
    @Getter private Cluster currentCluster;
    private Socket upstreamSocket;
    @Getter private Server currentServer;
    private StreamPair pipe;

    public UpstreamHandler(
            @NotNull RouteTree routeTree,
            @NotNull Client clientContext,
            @NotNull LoadBalancer loadBalancer
    ) {
        this(routeTree, clientContext, loadBalancer, JvmuxTelemetry.noop());
    }

    public UpstreamHandler(
            @NotNull RouteTree routeTree,
            @NotNull Client clientContext,
            @NotNull LoadBalancer loadBalancer,
            @NotNull JvmuxTelemetry telemetry
    ) {
        this.routeTree = routeTree;
        this.client = clientContext;
        this.loadBalancer = loadBalancer;
        this.telemetry = telemetry;
    }

    public UpstreamHandler(
            @NotNull RouteTree routeTree,
            @NotNull Client clientContext,
            @NotNull BalancingStrategy strategy
    ) {
        this(routeTree, clientContext, LoadBalancerFactory.create(strategy), JvmuxTelemetry.noop());
    }

    public UpstreamHandler(
            @NotNull RouteTree routeTree,
            @NotNull Client clientContext,
            @NotNull JvmuxTelemetry telemetry
    ) {
        this.routeTree = routeTree;
        this.client = clientContext;
        this.loadBalancer = null;
        this.telemetry = telemetry;
    }

    /**
     * Resolves the target route and forwards the request to the matched upstream cluster.
     */
    public @NotNull HttpResponse forward(@NotNull HttpRequest request) {
        LookupResult routeMatch = resolveRoute(request);
        request.setPath(routeMatch.resolvedPath());
        return forwardWithRetry(routeMatch.cluster(), request);
    }

    /**
     * Attempts to send the request up to MAX_ATTEMPTS times, reconnecting between failures.
     */
    private @NotNull HttpResponse forwardWithRetry(@NotNull Cluster targetCluster, @NotNull HttpRequest request) {
        var events = telemetry.events();
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            ensureConnection(targetCluster);

            long attemptStart = System.nanoTime();
            Span upstreamSpan = telemetry.startUpstreamSpan(targetCluster, this.currentServer, attempt);

            try (Scope ignored = upstreamSpan.makeCurrent()) {
                HttpResponse response = sendAndReceive(request);
                double durationMs = (System.nanoTime() - attemptStart) / 1_000_000.0;

                if (response != null) {
                    events.onUpstreamAttemptSuccess(targetCluster, this.currentServer, upstreamSpan, response.getStatus(), durationMs);
                    return response;
                }

                events.onUpstreamEmptyResponse(targetCluster, this.currentServer, attempt, MAX_ATTEMPTS, durationMs);
            } catch (IOException e) {
                double durationMs = (System.nanoTime() - attemptStart) / 1_000_000.0;
                if (attempt == MAX_ATTEMPTS) {
                    events.onUpstreamExhausted(targetCluster, this.currentServer, upstreamSpan, durationMs, e);
                    throw HttpException.badGateway("Failed communicating with upstream backend", e);
                }
                events.onUpstreamAttemptRetry(targetCluster, this.currentServer, upstreamSpan, attempt, MAX_ATTEMPTS, durationMs, e);
            } finally {
                upstreamSpan.end();
            }

            close();
        }

        throw HttpException.badGateway();
    }

    /**
     * Transforms headers, sends the request upstream, records latency, and adapts the response.
     */
    private HttpResponse sendAndReceive(HttpRequest request) throws IOException {
        request = HttpTransformer.prepareForUpstream(request, this.currentServer, this.client);
        telemetry.injectContext(Context.current(), request);
        HttpClient.writeRequest(request, pipe.out());

        long start = System.nanoTime();
        var response = HttpClient.readResponse(pipe.in());
        long responseTimeNanos = System.nanoTime() - start;

        if (response == null) {
            return null;
        }

        this.currentServer.recordResponseTime(responseTimeNanos);

        return HttpTransformer.prepareForDownstream(
                response,
                request.getHeader(HttpHeader.HOST),
                this.currentServer.getUrl()
        );
    }

    /**
     * Looks up the request in the route tree or throws a 404/405 HttpException on miss.
     */
    private @NotNull LookupResult resolveRoute(@NotNull HttpRequest request) {
        var lookupResult = this.routeTree.lookup(request.getMethod(), request.getPath());
        if (lookupResult.kind() == LookupKind.NOT_FOUND) {
            throw HttpException.notFound();
        }
        if (lookupResult.kind() == LookupKind.METHOD_NOT_ALLOWED) {
            throw HttpException.methodNotAllowed();
        }
        return lookupResult;
    }

    /**
     * Opens or reuses a TCP connection to a load-balanced server in the target cluster.
     */
    private void ensureConnection(@NotNull Cluster targetCluster) {
        if (this.currentCluster != targetCluster || upstreamSocket == null || upstreamSocket.isClosed()) {
            close();
            this.currentCluster = targetCluster;

            var context = new SelectionContext(this.client.clientIp());

            LoadBalancer balancer = this.loadBalancer != null
                    ? this.loadBalancer
                    : LoadBalancerFactory.create(targetCluster.strategy());

            try {
                this.currentServer = balancer.select(targetCluster, context);
            } catch (IllegalStateException e) {
                throw HttpException.badGateway("No healthy servers in cluster: " + targetCluster.name(), e);
            }

            telemetry.events().onUpstreamSelected(targetCluster, this.currentServer);

            try {
                this.upstreamSocket = TCPClient.connect(
                        this.currentServer.getHost(),
                        this.currentServer.getPort()
                );
                this.currentServer.incConns();
                this.pipe = StreamPair.from(this.upstreamSocket);
            } catch (SocketTimeoutException e) {
                throw HttpException.gatewayTimeout(e);
            } catch (IOException e) {
                throw HttpException.badGateway(
                        "Failed to connect to upstream server ", e
                );
            }
        }
    }

    /**
     * Closes the active upstream socket and decrements the server's active connection count.
     */
    @Override
    public void close() {
        if (this.upstreamSocket != null && !this.upstreamSocket.isClosed()) {
            try {
                this.upstreamSocket.close();
            } catch (IOException ignored) {
            } finally {
                this.currentServer.decConns();
            }
        }
    }
}