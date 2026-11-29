package com.jvmux.network.balancer.connection;

import com.jvmux.network.balancer.AbstractLoadBalancer;
import com.jvmux.network.model.Cluster;
import com.jvmux.network.model.Server;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Load balancer that samples two distinct healthy servers and picks the one with fewer active connections.
 */
public class PowerOfTwoChoicesBalancer extends AbstractLoadBalancer {

    /**
     * Randomly picks two distinct healthy servers and returns the one with lower active connections.
     */
    @Override
    protected Server selectFrom(Cluster cluster, List<Server> healthy) {
        var random = ThreadLocalRandom.current();

        Server first = healthy.get(random.nextInt(healthy.size()));
        Server second = healthy.get(random.nextInt(healthy.size()));

        while (second == first) {
            second = healthy.get(random.nextInt(healthy.size()));
        }

        return first.getActiveConns() <= second.getActiveConns() ? first : second;
    }
}
