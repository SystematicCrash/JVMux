package com.jvmux.network.http.body;

import com.jvmux.network.http.constant.Constants;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Relays a fixed number of body bytes determined by Content-Length.
 */
public class FixedBodyWriter extends BodyWriter {
    private final long length;

    public FixedBodyWriter(InputStream inputStream, long length) {
        super(inputStream);
        this.length = length;
    }

    /**
     * Copies exactly {@code length} bytes from the input stream to {@code clientOut}.
     */
    @Override
    public void write(OutputStream clientOut) throws IOException {
        var remaining = this.length;
        var buffer = new byte[Constants.getReadBufferSize()];

        while (remaining > 0) {
            var toRead = (int) Math.min(remaining, buffer.length);
            var bytes = inputStream.read(buffer, 0, toRead);

            if (bytes == -1) {
                throw new IOException("Unexpected EOF while reading");
            }
            clientOut.write(buffer, 0, bytes);
            remaining -= bytes;
        }
        clientOut.flush();
    }
}
