package com.jvmux.network.tcp;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

import static com.jvmux.network.tcp.Constants.CLIENT_IDLE_TIMEOUT;
import static com.jvmux.network.tcp.Constants.TCP_NO_DELAY;

public class TCPClient {

    private static final Logger log = LogManager.getLogger(TCPClient.class);

    public static Socket connect(String host, int port) throws IOException {
        var socket = new Socket();
        socket.setTcpNoDelay(TCP_NO_DELAY);
        socket.setSoTimeout(CLIENT_IDLE_TIMEOUT);
        socket.connect(new InetSocketAddress(host, port), CLIENT_IDLE_TIMEOUT);
        log.debug("Established upstream TCP connection to {}:{}", host, port);

        return socket;
    }
}
