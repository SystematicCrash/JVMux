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
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.net.Socket;

/**
 * Relays HTTP traffic between a downstream client socket and routed upstream servers.
 */
public class ProxyRelay implements Runnable, AutoCloseable {

    private final @NotNull UpstreamHandler upstream;
    private final @NotNull DownstreamHandler downstream;
    private final @NotNull Client client;
    private final @NotNull JvmuxTelemetry telemetry;

    public ProxyRelay(
            @NotNull Socket clientSocket,
            @NotNull RouteTree routeTree,
            @NotNull JvmuxTelemetry telemetry
    ) throws IOException {
        this.client = Client.from(clientSocket);
        this.telemetry = telemetry;
        this.downstream = new DownstreamHandler(clientSocket);
        this.upstream = new UpstreamHandler(routeTree, this.client, this.telemetry);
    }

    public ProxyRelay(
            @NotNull Socket clientSocket,
            @NotNull RouteTree routeTree,
            @NotNull LoadBalancer loadBalancer
    ) throws IOException {
        this(clientSocket, routeTree, loadBalancer, JvmuxTelemetry.noop());
    }

    public ProxyRelay(
            @NotNull Socket clientSocket,
            @NotNull RouteTree routeTree,
            @NotNull LoadBalancer loadBalancer,
            @NotNull JvmuxTelemetry telemetry
    ) throws IOException {
        this.client = Client.from(clientSocket);
        this.telemetry = telemetry;
        this.downstream = new DownstreamHandler(clientSocket);
        this.upstream = new UpstreamHandler(routeTree, this.client, loadBalancer, this.telemetry);
    }

    /**
     * Runs the client connection lifecycle and ensures both handlers are closed afterward.
     */
    @Override
    public void run() {
        var events = telemetry.events();
        events.onConnectionOpened(client);
        try (this) {
            connectionLoop();
        } catch (Exception e) {
            events.onConnectionFailure(client, e);
        } finally {
            events.onConnectionClosed(client);
        }
    }

    /**
     * Reads client requests in a loop, forwards them upstream with tracing, and writes responses back.
     */
    private void connectionLoop() {
        var events = telemetry.events();
        while (downstream.isConnected()) {
            HttpRequest request;
            try {
                request = downstream.receiveOrThrow();
            } catch (Exception e) {
                int status = ErrorHandler.statusOf(e);
                events.onDownstreamError(client, e, status);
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

                events.onRequestCompleted(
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

                events.onRequestFailed(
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
