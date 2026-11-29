package com.jvmux.network.balancer.latency;

import com.jvmux.network.balancer.AbstractLoadBalancer;
import com.jvmux.network.model.Cluster;
import com.jvmux.network.model.Server;

import java.util.Comparator;
import java.util.List;

/**
 * Load balancer that selects the healthy server with the lowest EWMA response time.
 */
public class PeakEWMABalancer extends AbstractLoadBalancer {

    /**
     * Picks the server with the smallest tracked response-time EWMA in nanoseconds.
     */
    @Override
    protected Server selectFrom(Cluster cluster, List<Server> healthy) {
        return healthy.stream()
                .min(Comparator.comparingLong(s -> s.getResponseTimeEwmaNanos().get()))
                .orElse(healthy.getFirst());
    }
}
