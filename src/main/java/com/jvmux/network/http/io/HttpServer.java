package com.jvmux.network.http.io;

import com.jvmux.network.http.codec.decode.RequestParser;
import com.jvmux.network.http.codec.encode.ResponseEncoder;
import com.jvmux.network.http.exception.HttpException;
import com.jvmux.network.http.model.HttpRequest;
import com.jvmux.network.http.model.HttpResponse;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Provides blocking I/O helpers for reading client HTTP requests and writing responses.
 */
public class HttpServer {

    /**
     * Reads and parses an incoming client HTTP request from the input stream, returning null on EOF.
     */
    public static HttpRequest readRequest(InputStream in) throws IOException {
        String[] raw = HeaderReader.readHeaders(in, false);
        if (raw == null) {
            return null;
        }

        try {
            return RequestParser.parse(raw, in);
        } catch (IllegalArgumentException e) {
            throw HttpException.badRequest("Malformed client request: " + e.getMessage(), e);
        }
    }

    /**
     * Encodes and writes an HTTP response and its optional body to the output stream.
     */
    public static void writeResponse(HttpResponse response, OutputStream out) throws IOException {
        out.write(ResponseEncoder.encode(response));
        var bodyWriter = response.getWriter();

        if (bodyWriter.isPresent()) {
            bodyWriter.get().write(out);
        }
        out.flush();
    }
}
