package com.jvmux.network.tcp;

/**
 * TCP socket configuration defaults for client and server connections.
 */
public class Constants {
    private Constants() {}

    public static final boolean TCP_NO_DELAY = true;
    public static final int SERVER_IDLE_TIMEOUT = 15_000;
    public static final int CLIENT_IDLE_TIMEOUT = 15_000;
}
