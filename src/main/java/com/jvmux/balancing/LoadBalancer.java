package com.jvmux.balancing;

import com.jvmux.model.Cluster;
import com.jvmux.model.Server;

/**
 * Strategy interface for choosing a backend server from a cluster.
 */
public interface LoadBalancer {

    Server select(Cluster cluster, SelectionContext context);

    default Server select(Cluster cluster) {
        return select(cluster, SelectionContext.empty());
    }
}
