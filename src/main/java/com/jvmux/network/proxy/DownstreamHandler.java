package com.jvmux.network.proxy;

import com.jvmux.network.http.constant.Constants;
import com.jvmux.network.http.exception.ErrorHandler;
import com.jvmux.network.http.io.HttpServer;
import com.jvmux.network.http.model.HttpRequest;
import com.jvmux.network.http.model.HttpResponse;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.Socket;

/**
 * Manages HTTP request reading, response writing, and keep-alive lifecycle on a client socket.
 */
public class DownstreamHandler implements AutoCloseable {

    private final @NotNull Socket clientSocket;
    private final @NotNull StreamPair pipe;
    private int requestCount = 0;
    /**
     * Tracks whether the latest client request asked to close the connection after responding.
     */
    private boolean wannaClose = false;

    public DownstreamHandler(@NotNull Socket clientSocket) throws IOException {
        this.clientSocket = clientSocket;
        this.pipe = StreamPair.from(this.clientSocket);
    }

    /**
     * Reads the next client request, forwarding an error response and returning null on failure.
     */
    public @Nullable HttpRequest receive() {
        try {
            return receiveOrThrow();
        } catch (Exception e) {
            forwardErr(e);
            return null;
        }
    }

    /**
     * Reads the next HTTP request from the client socket and updates connection-close state.
     */
    public @Nullable HttpRequest receiveOrThrow() throws IOException {
        var request = HttpServer.readRequest(pipe.in());
        if (request != null) {
            requestCount++;
            wannaClose = request.isCloseConnection();
        }
        return request;
    }

    /**
     * Writes an HTTP response to the client and closes the socket if keep-alive limits are reached.
     */
    public void forward(@NotNull HttpResponse response) {
        boolean last = wannaClose || requestCount == Constants.getMaxRequests() || response.isCloseConnection();

        if (last) response.setAsLast();

        try {
            HttpServer.writeResponse(response, pipe.out());
        } catch (IOException e) {
            close();
        }

        if (last) close();
    }

    public void forwardErr(@NotNull Throwable error) {
        forwardErr(ErrorHandler.toResponse(error));
    }

    public void forwardErr(@NotNull HttpResponse errorResponse) {
        errorResponse.setAsLast();
        forward(errorResponse);
    }

    public boolean isConnected() {
        return !clientSocket.isClosed();
    }

    @Override
    public void close() {
        if (!clientSocket.isClosed()) {
            try {
                clientSocket.close();
            } catch (IOException ignored) {}
        }
    }
}
