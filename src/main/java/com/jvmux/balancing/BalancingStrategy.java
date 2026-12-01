package com.jvmux.balancing;

/**
 * Supported backend server load-balancing algorithms.
 */
public enum BalancingStrategy {
    ROUND_ROBIN,
    WEIGHTED_ROUND_ROBIN,
    RANDOM,
    WEIGHTED_RANDOM,
    LEAST_CONNECTIONS,
    WEIGHTED_LEAST_CONNECTIONS,
    PEAK_EWMA,
    POWER_OF_TWO_CHOICES,
    CONSISTENT_HASH,
    IP_HASH
}