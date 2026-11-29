package com.jvmux.network.model;

import org.jetbrains.annotations.NotNull;

import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Immutable snapshot of a connected client's remote and local socket addresses.
 */
public record Client(
        @NotNull String clientIp,
        int clientPort,
        int localPort
) {
    public static @NotNull Client from(@NotNull Socket socket) {
        var remote = (InetSocketAddress) socket.getRemoteSocketAddress();
        var local = (InetSocketAddress) socket.getLocalSocketAddress();
        return new Client(
                remote.getAddress().getHostAddress(),
                remote.getPort(),
                local.getPort()
        );
    }
}
