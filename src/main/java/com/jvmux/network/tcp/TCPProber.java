package com.jvmux.network.tcp;

import com.jvmux.network.model.Server;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

public class TCPProber {

    private static final Logger log = LogManager.getLogger(TCPProber.class);

    public static long measureRTT(Server server, int timeoutMs) {
        long start = System.nanoTime();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(
                    server.getHost(),
                    server.getPort()
            ), timeoutMs);
            long rttMs = (System.nanoTime() - start) / 1_000_000;
            log.debug("TCP probe to {} succeeded in {} ms", server.getUrl(), rttMs);
            return rttMs;
        } catch (IOException e) {
            log.warn("TCP probe to {} failed (timeout={} ms): {}", server.getUrl(), timeoutMs, e.getMessage());
            return -1;
        }
    }
}
