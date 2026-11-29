package com.jvmux.network.http.codec.payload;

import java.nio.charset.StandardCharsets;

/**
 * Encodes payload objects as US-ASCII HTML text.
 */
public class HtmlEncoder implements PayloadEncoder {

    @Override
    public byte[] encode(Object content) {
        return String.valueOf(content).getBytes(StandardCharsets.US_ASCII);
    }

    @Override
    public String contentType() {
        return "text/html";
    }
}
