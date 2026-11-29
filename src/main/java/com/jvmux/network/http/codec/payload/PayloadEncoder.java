package com.jvmux.network.http.codec.payload;

/**
 * Encodes an HTTP response payload object and provides its Content-Type.
 */
public interface PayloadEncoder {

    /**
     * Serializes the given payload object into bytes.
     */
    byte[] encode(Object content);

    String contentType();
}
