package com.jvmux.tcp;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Factory for outbound TCP sockets configured with proxy timeouts and TCP_NODELAY.
 */
public class TcpClient {

    /**
     * Connects to the target host and port using configured idle and connect timeouts.
     */
    public static Socket connect(String host, int port) throws IOException {
        var socket = new Socket();
        socket.setTcpNoDelay(TcpConstants.isTcpNoDelay());
        socket.setSoTimeout(TcpConstants.getClientIdleTimeout());
        socket.connect(new InetSocketAddress(host, port), TcpConstants.getClientIdleTimeout());

        return socket;
    }
}
