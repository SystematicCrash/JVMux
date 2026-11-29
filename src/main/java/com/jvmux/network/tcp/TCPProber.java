package com.jvmux.network.tcp;

import com.jvmux.network.model.Server;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Active TCP probe utility for measuring server reachability and round-trip latency.
 */
public class TCPProber {

    /**
     * Measures TCP handshake RTT to the server in milliseconds, or returns -1 on failure.
     */
    public static long measureRTT(Server server, int timeoutMs) {
        long start = System.nanoTime();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(
                    server.getHost(),
                    server.getPort()
            ), timeoutMs);
            return (System.nanoTime() - start) / 1_000_000;
        } catch (IOException e) {
            return -1;
        }
    }
}
