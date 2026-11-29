package com.jvmux.network.http.codec.encode;

import com.jvmux.network.http.constant.HttpMethod;
import com.jvmux.network.http.constant.HttpVersion;
import com.jvmux.network.http.model.HttpRequest;

import java.nio.charset.StandardCharsets;

import static com.jvmux.network.http.constant.Constants.*;

/**
 * Serializes {@link HttpRequest} start-lines and headers into US-ASCII wire bytes.
 */
public class RequestEncoder {

    /**
     * Encodes the request-line, headers, and terminating blank line as US-ASCII bytes.
     */
    public static byte[] encode(HttpRequest request) {
        var sb = new StringBuilder();

        sb.append(encodeRequestLine(request.getVersion(), request.getPath(), request.getMethod()));

        for (var header : request.getHeaders().entrySet()) {
            sb.append(header.getKey())
                    .append(COLON)
                    .append(SP)
                    .append(header.getValue())
                    .append(CRLF);
        }
        sb.append(CRLF);

        return sb.toString().getBytes(StandardCharsets.US_ASCII);
    }

    /**
     * Formats the HTTP request-line with method, request target, version, and CRLF.
     */
    private static String encodeRequestLine(HttpVersion version, String target, HttpMethod method) {
        var delim = String.valueOf(SP);
        return method.value()
                + delim
                + target
                + delim
                + version.value()
                + CRLF;
    }
}
