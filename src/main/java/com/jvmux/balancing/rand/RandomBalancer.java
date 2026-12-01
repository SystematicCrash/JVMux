package com.jvmux.balancing.rand;

import com.jvmux.balancing.AbstractLoadBalancer;
import com.jvmux.model.Cluster;
import com.jvmux.model.Server;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Load balancer that selects a healthy server uniformly at random.
 */
public class RandomBalancer extends AbstractLoadBalancer {

    /**
     * Picks a random server index from the healthy list using {@link ThreadLocalRandom}.
     */
    @Override
    protected Server selectFrom(Cluster cluster, List<Server> healthy) {
        int index = ThreadLocalRandom.current().nextInt(healthy.size());
        return healthy.get(index);
    }
}
