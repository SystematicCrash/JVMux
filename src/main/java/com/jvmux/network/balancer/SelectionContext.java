package com.jvmux.network.balancer;

/**
 * Per-request metadata passed to load balancers during server selection.
 */
public record SelectionContext(String clientIp) {
    public static SelectionContext empty() {
        return new SelectionContext(null);
    }
}