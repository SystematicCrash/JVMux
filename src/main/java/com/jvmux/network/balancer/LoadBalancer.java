package com.jvmux.network.balancer;

import com.jvmux.network.model.Cluster;
import com.jvmux.network.model.Server;

/**
 * Strategy interface for choosing a backend server from a cluster.
 */
public interface LoadBalancer {

    Server select(Cluster cluster, SelectionContext context);

    default Server select(Cluster cluster) {
        return select(cluster, SelectionContext.empty());
    }
}
