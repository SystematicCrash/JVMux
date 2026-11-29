package com.jvmux.network.http.body;

import lombok.AllArgsConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Streams an HTTP message body from an input stream to an output stream.
 */
@AllArgsConstructor
public abstract class BodyWriter {
    protected final InputStream inputStream;

    /**
     * Writes the framed HTTP body bytes to the target output stream.
     */
    public abstract void write(OutputStream clientOut) throws IOException;
}
