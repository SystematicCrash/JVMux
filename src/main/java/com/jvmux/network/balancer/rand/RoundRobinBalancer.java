package com.jvmux.network.balancer.rand;

import com.jvmux.network.balancer.AbstractLoadBalancer;
import com.jvmux.network.model.Cluster;
import com.jvmux.network.model.Server;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Load balancer that cycles sequentially through healthy servers per cluster.
 */
public class RoundRobinBalancer extends AbstractLoadBalancer {

    /**
     * Atomic per-cluster round-robin index counters keyed by cluster name.
     */
    private final ConcurrentHashMap<String, AtomicInteger> pointers = new ConcurrentHashMap<>();

    /**
     * Advances the cluster's round-robin index modulo the healthy server count and returns that server.
     */
    @Override
    protected Server selectFrom(Cluster cluster, List<Server> healthy) {
        int size = healthy.size();

        AtomicInteger counter = pointers.computeIfAbsent(cluster.name(), k -> new AtomicInteger(0));

        int index = counter.getAndUpdate(cur -> (cur + 1) % size);
        return healthy.get(index);
    }
}
