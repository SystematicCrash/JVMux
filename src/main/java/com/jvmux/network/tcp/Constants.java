package com.jvmux.network.tcp;

import com.jvmux.config.AdvancedConfig;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.jetbrains.annotations.NotNull;

/**
 * TCP socket configuration defaults and runtime overrides for client and server connections.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class Constants {

    @Getter
    private static boolean tcpNoDelay;
    @Getter
    private static int serverIdleTimeout;
    @Getter
    private static int clientIdleTimeout;

    static {
        configure(new AdvancedConfig());
    }

    /**
     * Applies validated TCP settings from {@link AdvancedConfig}.
     */
    public static void configure(@NotNull AdvancedConfig config) {
        config.validate();
        tcpNoDelay = config.isTcpNoDelay();
        serverIdleTimeout = config.getServerIdleTimeout();
        clientIdleTimeout = config.getClientIdleTimeout();
    }
}