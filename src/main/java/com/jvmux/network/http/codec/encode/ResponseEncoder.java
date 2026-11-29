package com.jvmux.network.http.codec.encode;

import com.jvmux.network.http.constant.HttpVersion;
import com.jvmux.network.http.model.HttpResponse;
import com.jvmux.network.http.constant.HttpStatus;

import java.nio.charset.StandardCharsets;

import static com.jvmux.network.http.constant.Constants.COLON;
import static com.jvmux.network.http.constant.Constants.CRLF;
import static com.jvmux.network.http.constant.Constants.SP;

/**
 * Serializes {@link HttpResponse} status-lines and headers into US-ASCII wire bytes.
 */
public class ResponseEncoder {

    /**
     * Encodes the status-line, headers, and terminating blank line as US-ASCII bytes.
     */
    public static byte[] encode(HttpResponse response) {
        var sb = new StringBuilder();

        sb.append(encodeResponseLine(response.getVersion(), response.getStatus()));

        for (var header : response.getHeaders().entrySet()) {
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
     * Formats the HTTP status-line with version, status code, reason phrase, and CRLF.
     */
    private static String encodeResponseLine(HttpVersion version, int status) {
        var delim = String.valueOf(SP);
        return version.toString()
                + delim
                + status
                + delim
                + HttpStatus.reasonPhrase(status)
                + CRLF;
    }
}
