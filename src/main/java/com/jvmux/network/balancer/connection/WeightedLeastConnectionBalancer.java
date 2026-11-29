package com.jvmux.network.balancer.connection;

import com.jvmux.network.balancer.AbstractLoadBalancer;
import com.jvmux.network.model.Cluster;
import com.jvmux.network.model.Server;

import java.util.Comparator;
import java.util.List;

/**
 * Load balancer that selects the healthy server with the lowest active-connections-to-weight ratio.
 */
public class WeightedLeastConnectionBalancer extends AbstractLoadBalancer {

    /**
     * Picks the server minimizing {@code activeConns / max(1, weight)}.
     */
    @Override
    protected Server selectFrom(Cluster cluster, List<Server> healthy) {
        return healthy.stream()
                .min(Comparator.comparingDouble(s ->
                        (double) s.getActiveConns() / Math.max(1, s.getWeight())
                ))
                .orElse(healthy.getFirst());
    }
}
