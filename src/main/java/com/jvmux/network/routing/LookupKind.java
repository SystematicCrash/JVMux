package com.jvmux.network.routing;

/**
 * Classification of outcomes when resolving an incoming request against the route tree.
 */
public enum LookupKind {
    FOUND,
    NOT_FOUND,
    METHOD_NOT_ALLOWED
}
