package com.jvmux.network.routing;

import com.jvmux.config.ConfigException;
import com.jvmux.network.http.constant.HttpMethod;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;

/**
 * Segment-based routing trie that normalizes route paths, detects conflicts,
 * and resolves incoming HTTP requests to backend clusters.
 */
public class RouteTree {
    private RouteNode root;

    public static @NotNull RouteTree from(@NotNull List<RouteSpec> routes) {
        return new RouteTree().buildTree(routes);
    }

    /**
     * Looks up the best matching route for the given HTTP method and request path,
     * ignoring any query string during segment traversal.
     */
    public @NotNull LookupResult lookup(@NotNull HttpMethod method, @NotNull String path) {
        int queryIdx = path.indexOf('?');
        String pathOnly = queryIdx >= 0 ? path.substring(0, queryIdx) : path;
        return root.lookup(method, pathOnly.split("/"), 0, path, new HashMap<>());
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

    /**
     * Validates and normalizes an optional route prefix, returning an empty string when blank.
     */
    public static @NotNull String normalizePrefix(@Nullable String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return "";
        }
        String trimmed = prefix.trim();
        if (!trimmed.startsWith("/")) {
            throw new ConfigException("Route prefix must start with '/': " + prefix);
        }
        if (trimmed.contains("?") || trimmed.contains("#") || trimmed.contains("//")
                || trimmed.chars().anyMatch(Character::isWhitespace)) {
            throw new ConfigException("Invalid route prefix: " + prefix);
        }
        return trimmed.replaceAll("/+$", "");
    }

    /**
     * Combines a normalized prefix and normalized route path into the full matched path.
     */
    public static @NotNull String effectivePath(@NotNull String normalizedPrefix, @NotNull String normalizedPath) {
        if (normalizedPrefix.isEmpty()) {
            return normalizedPath;
        }
        if (normalizedPath.isEmpty() || normalizedPath.equals("/")) {
            return normalizedPrefix;
        }
        return normalizedPrefix + normalizedPath;
    }

    /**
     * Strips a matched segment-aligned prefix from {@code requestPath} while preserving any query string.
     */
    public static @NotNull String stripPrefix(@NotNull String requestPath, @NotNull String prefix) {
        if (prefix.isEmpty()) {
            return requestPath;
        }
        int queryIdx = requestPath.indexOf('?');
        String pathOnly = queryIdx >= 0 ? requestPath.substring(0, queryIdx) : requestPath;
        String query = queryIdx >= 0 ? requestPath.substring(queryIdx) : "";

        if (!pathOnly.startsWith(prefix)) {
            return requestPath;
        }
        if (pathOnly.length() == prefix.length()) {
            return "/" + query;
        }
        if (pathOnly.charAt(prefix.length()) != '/') {
            return requestPath;
        }
        return pathOnly.substring(prefix.length()) + query;
    }

    private @NotNull RouteTree buildTree(@NotNull List<RouteSpec> routes) {
        this.root = new RouteNode();
        for (var route : routes) {
            insertRoute(route);
        }
        return this;
    }

    /**
     * Normalizes a single route specification and inserts its target for each configured method.
     */
    private void insertRoute(@NotNull RouteSpec route) {
        String prefix = normalizePrefix(route.prefix());
        String path = normalizePath(route.path());
        String fullPath = effectivePath(prefix, path);

        RouteNode node = root;
        for (String segment : fullPath.split("/")) {
            node = node.insert(segment);
        }

        var target = new RouteNode.RouteTarget(route.cluster(), prefix);
        for (HttpMethod method : route.methods()) {
            insertMethodTarget(node, fullPath, method, target);
            if (method == HttpMethod.ANY) {
                return;
            }
        }
    }

    /**
     * Registers a method target on {@code node}, throwing {@link ConfigException} on duplicate
     * or conflicting {@link HttpMethod#ANY} registrations.
     */
    private static void insertMethodTarget(
            @NotNull RouteNode node,
            @NotNull String fullPath,
            @NotNull HttpMethod method,
            @NotNull RouteNode.RouteTarget target
    ) {
        if (method == HttpMethod.ANY && !node.targets.isEmpty()) {
            throw new ConfigException(
                    "Duplicate route path '" + fullPath + "': ANY conflicts with " + node.targets.keySet());
        }
        if (node.targets.containsKey(HttpMethod.ANY) || node.targets.containsKey(method)) {
            throw new ConfigException("Duplicate route path '" + fullPath + "' for method " + method);
        }
        node.targets.put(method, target);
    }
}
