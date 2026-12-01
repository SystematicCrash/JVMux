package com.jvmux.balancing.hash;

import com.jvmux.common.util.XxHasher;
import com.jvmux.balancing.AbstractLoadBalancer;
import com.jvmux.balancing.SelectionContext;
import com.jvmux.model.Cluster;
import com.jvmux.model.Server;

import java.util.Comparator;
import java.util.List;

/**
 * Load balancer that hashes the client IP modulo the sorted healthy server list.
 */
public class IpHashBalancer extends AbstractLoadBalancer {

    /**
     * Sorts healthy servers deterministically by host and port and picks one via client IP hash.
     */
    @Override
    protected Server selectFrom(Cluster cluster, List<Server> healthy, SelectionContext context) {
        List<Server> sorted = healthy.stream()
                .sorted(Comparator.comparing(Server::getHost).thenComparingInt(Server::getPort))
                .toList();

        if (context == null || context.clientIp() == null) {
            throw new IllegalArgumentException("ClientIp cannot be null");
        }

        int hash = XxHasher.hash32(context.clientIp()) & 0x7FFFFFFF;
        int index = hash % sorted.size();

        return sorted.get(index);
    }
}