package com.jvmux.balancing;

import com.jvmux.balancing.connection.LeastConnectionBalancer;
import com.jvmux.balancing.connection.PowerOfTwoChoicesBalancer;
import com.jvmux.balancing.connection.WeightedLeastConnectionBalancer;
import com.jvmux.balancing.hash.ConsistentHashBalancer;
import com.jvmux.balancing.hash.IpHashBalancer;
import com.jvmux.balancing.latency.PeakEwmaBalancer;
import com.jvmux.balancing.rand.RandomBalancer;
import com.jvmux.balancing.robin.RoundRobinBalancer;
import com.jvmux.balancing.rand.WeightedRandomBalancer;
import com.jvmux.balancing.robin.WeightedRoundRobinBalancer;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Factory for instantiating {@link LoadBalancer} implementations from a {@link BalancingStrategy}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LoadBalancerFactory {

    /**
     * Creates a load balancer instance matching the requested balancing strategy.
     */
    public static LoadBalancer create(BalancingStrategy strategy) {
        if (strategy == null) {
            throw new IllegalArgumentException("BalancingStrategy cannot be null");
        }

        return switch (strategy) {
            case ROUND_ROBIN -> new RoundRobinBalancer();
            case WEIGHTED_ROUND_ROBIN -> new WeightedRoundRobinBalancer();
            case RANDOM -> new RandomBalancer();
            case WEIGHTED_RANDOM -> new WeightedRandomBalancer();
            case LEAST_CONNECTIONS -> new LeastConnectionBalancer();
            case WEIGHTED_LEAST_CONNECTIONS -> new WeightedLeastConnectionBalancer();
            case POWER_OF_TWO_CHOICES -> new PowerOfTwoChoicesBalancer();
            case CONSISTENT_HASH -> new ConsistentHashBalancer();
            case IP_HASH -> new IpHashBalancer();
            case PEAK_EWMA -> new PeakEwmaBalancer();
            case LEAST_RESPONSE_TIME -> throw new UnsupportedOperationException(
                    "Balancing strategy not implemented: " + strategy
            );
        };
    }

    public static LoadBalancer create() {
        return create(BalancingStrategy.ROUND_ROBIN);
    }
}
