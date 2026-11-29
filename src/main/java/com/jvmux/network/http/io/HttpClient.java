package com.jvmux.network.http.io;

import com.jvmux.network.http.codec.decode.ResponseParser;
import com.jvmux.network.http.codec.encode.RequestEncoder;
import com.jvmux.network.http.exception.HttpException;
import com.jvmux.network.http.model.HttpRequest;
import com.jvmux.network.http.model.HttpResponse;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Provides blocking I/O helpers for sending upstream HTTP requests and reading responses.
 */
public class HttpClient {

    /**
     * Encodes and writes an HTTP request and its optional body to the output stream.
     */
    public static void writeRequest(HttpRequest request, OutputStream out) throws IOException {
        out.write(RequestEncoder.encode(request));
        var bodyWriter = request.getWriter();

        if (bodyWriter.isPresent()) {
            bodyWriter.get().write(out);
        }
        out.flush();
    }

    /**
     * Reads and parses an upstream HTTP response from the input stream, returning null on EOF.
     */
    public static HttpResponse readResponse(InputStream in) throws IOException {
        String[] raw = HeaderReader.readHeaders(in, true);
        if (raw == null) {
            return null;
        }

        try {
            return ResponseParser.parse(raw, in);
        } catch (IllegalArgumentException e) {
            throw HttpException.badGateway("Malformed upstream response: " + e.getMessage(), e);
        }
    }
}
