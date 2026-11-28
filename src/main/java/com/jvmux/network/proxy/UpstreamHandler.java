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
import com.jvmux.network.routing.RouteTree;
import com.jvmux.network.tcp.TCPClient;
import com.jvmux.observability.JvmuxTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Objects;

public class UpstreamHandler implements AutoCloseable {

    private static final int MAX_ATTEMPTS = 2;

    private final RouteTree routeTree;
    private final Client client;
    private final LoadBalancer loadBalancer;
    private final JvmuxTelemetry telemetry;
    private Cluster currentCluster;
    private Socket upstreamSocket;
    private Server currentServer;
    private StreamPair pipe;

    public UpstreamHandler(RouteTree routeTree, Client clientContext, LoadBalancer loadBalancer) {
        this(routeTree, clientContext, loadBalancer, JvmuxTelemetry.noop());
    }

    public UpstreamHandler(
            RouteTree routeTree,
            Client clientContext,
            LoadBalancer loadBalancer,
            JvmuxTelemetry telemetry
    ) {
        this.routeTree = routeTree;
        this.client = clientContext;
        this.loadBalancer = Objects.requireNonNull(loadBalancer, "loadBalancer cannot be null");
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry cannot be null");
    }

    public UpstreamHandler(RouteTree routeTree, Client clientContext, BalancingStrategy strategy) {
        this(routeTree, clientContext, LoadBalancerFactory.create(strategy), JvmuxTelemetry.noop());
    }

    public UpstreamHandler(
            RouteTree routeTree,
            Client clientContext,
            BalancingStrategy strategy,
            JvmuxTelemetry telemetry
    ) {
        this(routeTree, clientContext, LoadBalancerFactory.create(strategy), telemetry);
    }

    public UpstreamHandler(RouteTree routeTree, Client clientContext) {
        this(routeTree, clientContext, JvmuxTelemetry.noop());
    }

    public UpstreamHandler(RouteTree routeTree, Client clientContext, JvmuxTelemetry telemetry) {
        this.routeTree = routeTree;
        this.client = clientContext;
        this.loadBalancer = null;
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry cannot be null");
    }

    public Cluster getCurrentCluster() {
        return currentCluster;
    }

    public Server getCurrentServer() {
        return currentServer;
    }

    public HttpResponse forward(HttpRequest request) {
        Cluster targetCluster = resolveRoute(request);
        return forwardWithRetry(targetCluster, request);
    }

    private HttpResponse forwardWithRetry(Cluster targetCluster, HttpRequest request) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            ensureConnection(targetCluster);

            long attemptStart = System.nanoTime();
            Span upstreamSpan = telemetry.startUpstreamSpan(targetCluster, this.currentServer, attempt);

            try (Scope ignored = upstreamSpan.makeCurrent()) {
                HttpResponse response = sendAndReceive(request);
                double durationMs = (System.nanoTime() - attemptStart) / 1_000_000.0;

                if (response != null) {
                    telemetry.onUpstreamAttemptSuccess(targetCluster, this.currentServer, upstreamSpan, response.getStatus(), durationMs);
                    return response;
                }

                telemetry.onUpstreamEmptyResponse(targetCluster, this.currentServer, upstreamSpan, attempt, MAX_ATTEMPTS, durationMs);
            } catch (IOException e) {
                double durationMs = (System.nanoTime() - attemptStart) / 1_000_000.0;
                if (attempt == MAX_ATTEMPTS) {
                    telemetry.onUpstreamExhausted(targetCluster, this.currentServer, upstreamSpan, durationMs, e);
                    throw HttpException.badGateway("Failed communicating with upstream backend", e);
                }
                telemetry.onUpstreamAttemptRetry(targetCluster, this.currentServer, upstreamSpan, attempt, MAX_ATTEMPTS, durationMs, e);
            } finally {
                upstreamSpan.end();
            }

            close();
        }

        throw HttpException.badGateway();
    }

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

    private Cluster resolveRoute(HttpRequest request) {
        var lookupResult = this.routeTree.lookup(request.getMethod(), request.getPath());
        if (lookupResult.kind() == LookupKind.NOT_FOUND) {
            throw HttpException.notFound();
        }
        if (lookupResult.kind() == LookupKind.METHOD_NOT_ALLOWED) {
            throw HttpException.methodNotAllowed();
        }
        return lookupResult.cluster();
    }

    private void ensureConnection(Cluster targetCluster) {
        if (this.currentCluster != targetCluster || upstreamSocket == null || upstreamSocket.isClosed()) {
            close();
            this.currentCluster = targetCluster;

            var context = this.client != null
                    ? new SelectionContext(this.client.clientIp())
                    : SelectionContext.empty();

            LoadBalancer balancer = this.loadBalancer != null
                    ? this.loadBalancer
                    : LoadBalancerFactory.create(targetCluster.strategy());

            try {
                this.currentServer = balancer.select(targetCluster, context);
            } catch (IllegalStateException e) {
                throw HttpException.badGateway("No healthy servers in cluster: " + targetCluster.name(), e);
            }

            telemetry.onUpstreamSelected(targetCluster, this.currentServer);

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
