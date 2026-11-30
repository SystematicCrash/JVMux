package com.jvmux.balancing;

/**
 * Per-request metadata passed to load balancers during server selection.
 */
public record SelectionContext(String clientIp) {
    public static SelectionContext empty() {
        return new SelectionContext(null);
    }
}