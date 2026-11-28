package com.jvmux.network.proxy;

import com.jvmux.network.http.constant.Constants;
import com.jvmux.network.http.exception.ErrorHandler;
import com.jvmux.network.http.io.HttpServer;
import com.jvmux.network.http.model.HttpRequest;
import com.jvmux.network.http.model.HttpResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.Socket;

public class DownstreamHandler implements AutoCloseable {

    private static final Logger log = LogManager.getLogger(DownstreamHandler.class);

    private final Socket clientSocket;
    private final StreamPair pipe;
    private int requestCount = 0;
    private boolean wannaClose = false;

    public DownstreamHandler(Socket clientSocket) throws IOException {
        this.clientSocket = clientSocket;
        this.pipe = StreamPair.from(this.clientSocket);
    }

    public HttpRequest receive() {
        try {
            var request = HttpServer.readRequest(pipe.in());
            if (request != null) {
                requestCount++;
                wannaClose = request.isCloseConnection();
                log.debug("Received downstream request #{} ({} {}) from {}",
                        requestCount, request.getMethod(), request.getPath(),
                        clientSocket.getInetAddress().getHostAddress());
            }
            return request;
        } catch (Exception e) {
            log.warn("Error reading/parsing downstream request from {}",
                    clientSocket.getInetAddress().getHostAddress(), e);
            forwardErr(e);
            return null;
        }
    }

    public void forward(HttpResponse response) {
        boolean last = wannaClose || requestCount == Constants.MAX_REQUESTS || response.isCloseConnection();

        if (last) response.setAsLast();

        try {
            HttpServer.writeResponse(response, pipe.out());
        } catch (IOException e) {
            log.warn("Failed writing HTTP {} response to downstream client {}",
                    response.getStatus(), clientSocket.getInetAddress().getHostAddress(), e);
            close();
        }

        if (last) close();
    }

    public void forwardErr(Throwable error) {
        forwardErr(ErrorHandler.toResponse(error));
    }

    public void forwardErr(HttpResponse errorResponse) {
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
                log.debug("Closed downstream connection {} after {} request(s)",
                        clientSocket.getInetAddress().getHostAddress(), requestCount);
            } catch (IOException e) {
                log.debug("Error closing downstream client socket", e);
            }
        }
    }
}
