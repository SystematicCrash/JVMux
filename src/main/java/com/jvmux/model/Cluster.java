package com.jvmux.model;

import com.jvmux.balancing.BalancingStrategy;
import org.jetbrains.annotations.NotNull;

import java.util.Set;

/**
 * Named pool of upstream backend servers and its load-balancing strategy.
 */
public record Cluster(
        @NotNull String name,
        @NotNull Set<Server> servers,
        @NotNull BalancingStrategy strategy
) {
    public Cluster(@NotNull String name, @NotNull Set<Server> servers) {
        this(name, servers, BalancingStrategy.ROUND_ROBIN);
    }

    public Cluster {
        servers = Set.copyOf(servers);
    }

    public @NotNull Server getRandomServer() {
        return new Server("localhost", 1234, (byte) 5);
    }
}
