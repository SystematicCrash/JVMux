package com.jvmux.network.balancer.hash;

import com.jvmux.common.util.XxHasher;
import com.jvmux.network.balancer.AbstractLoadBalancer;
import com.jvmux.network.balancer.SelectionContext;
import com.jvmux.network.model.Cluster;
import com.jvmux.network.model.Server;

import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Load balancer that maps client IPs onto a virtual-node consistent hash ring per cluster.
 */
public class ConsistentHashBalancer extends AbstractLoadBalancer {

    /**
     * Number of virtual ring replicas generated per physical server to smooth key distribution.
     */
    private static final int VIRTUAL_NODES = 100;

    /**
     * Cached hash rings keyed by cluster name, rebuilt when healthy membership changes.
     */
    private final ConcurrentHashMap<String, Ring> rings = new ConcurrentHashMap<>();

    /**
     * Routes the request to the ring server assigned to the client's IP address.
     */
    @Override
    protected Server selectFrom(Cluster cluster, List<Server> healthy, SelectionContext context) {
        if (context == null || context.clientIp() == null) {
            throw new IllegalArgumentException("ClientIp cannot be null");
        }

        return ringFor(cluster, healthy).serverFor(context.clientIp());
    }

    /**
     * Returns the cached ring for the cluster, rebuilding it if healthy membership changed.
     */
    private Ring ringFor(Cluster cluster, List<Server> healthy) {
        List<String> members = memberKey(healthy);
        Ring ring = rings.get(cluster.name());

        if (ring == null || !ring.members().equals(members)) {
            ring = Ring.from(members, healthy);
            rings.put(cluster.name(), ring);
        }

        return ring;
    }

    /**
     * Computes a sorted list of server URLs used to detect cluster membership changes.
     */
    private static List<String> memberKey(List<Server> servers) {
        return servers.stream()
                .map(Server::getUrl)
                .sorted()
                .toList();
    }

    /**
     * Immutable consistent hash ring mapping 32-bit hashes of virtual nodes to servers.
     */
    private record Ring(List<String> members, NavigableMap<Integer, Server> nodes) {

        /**
         * Builds a hash ring containing {@code VIRTUAL_NODES} entries per healthy server.
         */
        private static Ring from(List<String> members, List<Server> servers) {
            NavigableMap<Integer, Server> nodes = new TreeMap<>();

            for (Server server : servers) {
                for (int i = 0; i < VIRTUAL_NODES; i++) {
                    nodes.put(XxHasher.hash32(server.getUrl() + "#" + i), server);
                }
            }

            return new Ring(members, nodes);
        }

        /**
         * Finds the clockwise successor server on the ring for the given key, wrapping around if needed.
         */
        private Server serverFor(String key) {
            var entry = nodes.ceilingEntry(XxHasher.hash32(key));

            if (entry == null) {
                entry = nodes.firstEntry();
            }

            return entry.getValue();
        }
    }
}
