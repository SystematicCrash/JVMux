package com.jvmux.routing;

import com.jvmux.config.ConfigException;
import com.jvmux.http.constant.HttpMethod;
import com.jvmux.model.Cluster;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Host-keyed segment routing table that normalizes hosts and paths, detects conflicts,
 * and resolves incoming HTTP requests to backend clusters.
 */
public class RouteTree {

    public static final String WILDCARD_HOST = "*";

    private Map<String, RouteNode> hostRoots;

    public static @NotNull RouteTree from(@NotNull List<RouteSpec> routes) {
        return new RouteTree().buildTree(routes);
    }

    /**
     * Looks up the best matching route for the wildcard host, HTTP method, and request path.
     */
    public @NotNull LookupResult lookup(@NotNull HttpMethod method, @NotNull String path) {
        return lookup(null, method, path);
    }

    /**
     * Looks up the best matching route for the incoming Host header, HTTP method, and request path,
     * falling back to the wildcard host when no host-specific tree is registered.
     */
    public @NotNull LookupResult lookup(@Nullable String host, @NotNull HttpMethod method, @NotNull String path) {
        RouteNode hostRoot = resolveHostRoot(host);
        if (hostRoot == null) {
            return LookupResult.builder()
                    .kind(LookupKind.NOT_FOUND)
                    .build();
        }

        int queryIdx = path.indexOf('?');
        String pathOnly = queryIdx >= 0 ? path.substring(0, queryIdx) : path;
        return hostRoot.lookup(method, splitPath(pathOnly), 0, new HashMap<>());
    }

    /**
     * Validates and normalizes a route host, defaulting blank or {@code "*"} hosts to {@link #WILDCARD_HOST}.
     */
    public static @NotNull String normalizeHost(@Nullable String host) {
        if (host == null || host.isBlank()) {
            return WILDCARD_HOST;
        }
        String trimmed = host.trim().toLowerCase(Locale.ROOT);
        if (WILDCARD_HOST.equals(trimmed)) {
            return WILDCARD_HOST;
        }
        if (trimmed.contains("/") || trimmed.contains("?") || trimmed.contains("#")
                || trimmed.chars().anyMatch(Character::isWhitespace)) {
            throw new ConfigException("Invalid route host: " + host);
        }
        return trimmed;
    }

    /**
     * Validates and normalizes a route path by trimming whitespace and stripping trailing slashes.
     */
    public static @NotNull String normalizePath(@NotNull String path) {
        String trimmed = path.trim();
        if (trimmed.equals("/") || trimmed.isEmpty()) {
            return trimmed;
        }
        if (!trimmed.startsWith("/")) {
            throw new ConfigException("Route path must start with '/': " + path);
        }
        return trimmed.replaceAll("/+$", "");
    }

    private @Nullable RouteNode resolveHostRoot(@Nullable String hostHeader) {
        if (hostHeader == null || hostHeader.isBlank()) {
            return hostRoots.get(WILDCARD_HOST);
        }

        String normalized = hostHeader.trim().toLowerCase(Locale.ROOT);
        RouteNode exact = hostRoots.get(normalized);
        if (exact != null) {
            return exact;
        }

        String withoutPort = stripPort(normalized);
        if (withoutPort != null) {
            RouteNode hostOnly = hostRoots.get(withoutPort);
            if (hostOnly != null) {
                return hostOnly;
            }
        }

        return hostRoots.get(WILDCARD_HOST);
    }

    private static @Nullable String stripPort(@NotNull String host) {
        int colonIdx = host.lastIndexOf(':');
        if (colonIdx <= 0) {
            return null;
        }
        if (host.startsWith("[") && host.indexOf(']') > colonIdx) {
            return null;
        }
        return host.substring(0, colonIdx);
    }

    private static @NotNull String[] splitPath(@NotNull String path) {
        if (path.isEmpty() || "/".equals(path)) {
            return new String[0];
        }
        return Arrays.stream(path.split("/"))
                .filter(segment -> !segment.isEmpty())
                .toArray(String[]::new);
    }

    private @NotNull RouteTree buildTree(@NotNull List<RouteSpec> routes) {
        this.hostRoots = new HashMap<>();
        for (var route : routes) {
            insertRoute(route);
        }
        return this;
    }

    /**
     * Normalizes a route specification and inserts its cluster target under its host and path.
     */
    private void insertRoute(@NotNull RouteSpec route) {
        String host = normalizeHost(route.host());
        String path = normalizePath(route.path());

        RouteNode node = hostRoots.computeIfAbsent(host, k -> new RouteNode());
        for (String segment : splitPath(path)) {
            node = node.insert(segment);
        }

        for (HttpMethod method : route.methods()) {
            insertMethodTarget(node, host, path, method, route.cluster());
            if (method == HttpMethod.ANY) {
                return;
            }
        }
    }

    /**
     * Registers a method target on {@code node}, throwing {@link ConfigException} on duplicate
     * or conflicting {@link HttpMethod#ANY} registrations for the same host and path.
     */
    private static void insertMethodTarget(
            @NotNull RouteNode node,
            @NotNull String host,
            @NotNull String path,
            @NotNull HttpMethod method,
            @NotNull Cluster cluster
    ) {
        if (method == HttpMethod.ANY && !node.targets.isEmpty()) {
            throw new ConfigException(
                    "Duplicate route path '" + path + "' for host '" + host + "': ANY conflicts with " + node.targets.keySet());
        }
        if (node.targets.containsKey(HttpMethod.ANY) || node.targets.containsKey(method)) {
            throw new ConfigException(
                    "Duplicate route path '" + path + "' for host '" + host + "' and method " + method);
        }
        node.targets.put(method, cluster);
    }
}
