package com.jvmux.proxy;

import com.jvmux.http.constant.HttpConstants;
import com.jvmux.http.exception.HttpErrorMapper;
import com.jvmux.http.io.HttpServerIO;
import com.jvmux.http.model.HttpRequest;
import com.jvmux.http.model.HttpResponse;
import com.jvmux.tcp.StreamPair;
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
        var request = HttpServerIO.readRequest(pipe.in());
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
        boolean last = wannaClose || requestCount == HttpConstants.getMaxRequests() || response.isCloseConnection();

        if (last) response.setAsLast();

        try {
            HttpServerIO.writeResponse(response, pipe.out());
        } catch (IOException e) {
            close();
        }

        if (last) close();
    }

    public void forwardErr(@NotNull Throwable error) {
        forwardErr(HttpErrorMapper.toResponse(error));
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
