package com.jvmux.network.proxy;

import com.jvmux.network.balancer.BalancingStrategy;
import com.jvmux.network.balancer.LoadBalancer;
import com.jvmux.network.http.exception.ErrorHandler;
import com.jvmux.network.http.model.HttpRequest;
import com.jvmux.network.http.model.HttpResponse;
import com.jvmux.network.model.Client;
import com.jvmux.network.routing.RouteTree;
import com.jvmux.observability.JvmuxTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

import java.io.IOException;
import java.net.Socket;
import java.util.Objects;

public class ProxyRelay implements Runnable, AutoCloseable {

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
        telemetry.onConnectionOpened(client);
        try (this) {
            connectionLoop();
        } catch (Exception e) {
            telemetry.onConnectionFailure(client, e);
        } finally {
            telemetry.onConnectionClosed(client);
        }
    }

    private void connectionLoop() {
        while (downstream.isConnected()) {
            HttpRequest request;
            try {
                request = downstream.receiveOrThrow();
            } catch (Exception e) {
                int status = ErrorHandler.statusOf(e);
                telemetry.onDownstreamError(client, e, status);
                downstream.forwardErr(ErrorHandler.toResponse(e));
                break;
            }

            if (request == null) {
                break;
            }

            long startNanos = System.nanoTime();
            Context parentContext = telemetry.extractContext(request);
            Span serverSpan = telemetry.startServerSpan(parentContext, request, client);

            try (Scope ignored = serverSpan.makeCurrent()) {
                HttpResponse response = upstream.forward(request);
                double durationMs = (System.nanoTime() - startNanos) / 1_000_000.0;

                telemetry.onRequestCompleted(
                        request,
                        response,
                        client,
                        upstream.getCurrentCluster(),
                        upstream.getCurrentServer(),
                        serverSpan,
                        durationMs
                );

                downstream.forward(response);

                if (response.isCloseConnection()) {
                    upstream.close();
                }
            } catch (Exception e) {
                double durationMs = (System.nanoTime() - startNanos) / 1_000_000.0;
                int status = ErrorHandler.statusOf(e);

                telemetry.onRequestFailed(
                        request,
                        client,
                        upstream.getCurrentCluster(),
                        upstream.getCurrentServer(),
                        serverSpan,
                        e,
                        status,
                        durationMs
                );

                HttpResponse errorResponse = ErrorHandler.toResponse(e);
                telemetry.injectResponseTraceHeaders(serverSpan.getSpanContext(), errorResponse, durationMs);
                downstream.forwardErr(errorResponse);
                break;
            } finally {
                serverSpan.end();
            }
        }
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
