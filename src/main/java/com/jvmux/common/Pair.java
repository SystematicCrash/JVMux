package com.jvmux.common;

/**
 * Immutable generic key-value pair.
 */
public record Pair<K, V>(K key, V value) {}
