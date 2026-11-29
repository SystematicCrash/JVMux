package com.jvmux.network.balancer.rand;

import com.jvmux.network.balancer.AbstractLoadBalancer;
import com.jvmux.network.model.Cluster;
import com.jvmux.network.model.Server;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Load balancer implementing smooth weighted round-robin selection per cluster.
 */
public class WeightedRoundRobinBalancer extends AbstractLoadBalancer {

    /**
     * Per-server dynamic credit counters keyed by {@code cluster:serverUrl} for smooth WRR.
     */
    private final ConcurrentHashMap<String, AtomicInteger> currentWeights = new ConcurrentHashMap<>();

    /**
     * Increments each healthy server's credit by its weight, picks the highest, and subtracts total weight.
     */
    @Override
    protected Server selectFrom(Cluster cluster, List<Server> healthy) {
        int totalWeight = 0;
        Server best = null;
        int maxWeight = Integer.MIN_VALUE;

        for (Server server : healthy) {
            totalWeight += server.getWeight();

            String key = cluster.name() + ":" + server.getUrl();
            AtomicInteger cur = currentWeights
                    .computeIfAbsent(key, k -> new AtomicInteger(0));

            int updatedWeight = cur.addAndGet(server.getWeight());

            if (updatedWeight > maxWeight) {
                maxWeight = updatedWeight;
                best = server;
            }
        }

        if (best != null) {
            String bestKey = cluster.name() + ":" + best.getUrl();
            currentWeights.get(bestKey).addAndGet(-totalWeight);
        }

        return best;
    }
}
