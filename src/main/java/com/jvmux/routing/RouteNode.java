package com.jvmux.routing;

import com.jvmux.http.constant.HttpMethod;
import com.jvmux.model.Cluster;
import org.jetbrains.annotations.NotNull;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Radix-style trie node storing child path segments and method-keyed route targets.
 */
public class RouteNode {

    private final Map<String, RouteNode> children = new HashMap<>();
    public final EnumMap<HttpMethod, Cluster> targets = new EnumMap<>(HttpMethod.class);

    /**
     * Recursively matches path segments against child nodes, falling back to
     * targets on the deepest matched node.
     */
    public @NotNull LookupResult lookup(
            @NotNull HttpMethod method,
            @NotNull String[] segments,
            int idx,
            @NotNull Map<String, String> params
    ) {
        if (idx == segments.length) {
            return lookupTarget(method);
        }

        RouteNode child = children.get(segments[idx]);
        if (child != null) {
            LookupResult childResult = child.lookup(method, segments, idx + 1, params);
            if (childResult.kind() != LookupKind.NOT_FOUND) {
                return childResult;
            }
        }

        return lookupTarget(method);
    }

    public @NotNull RouteNode insert(@NotNull String segment) {
        return children.computeIfAbsent(segment, k -> new RouteNode());
    }

    /**
     * Resolves an exact method or {@link HttpMethod#ANY} target on this node,
     * returning {@code METHOD_NOT_ALLOWED} or {@code NOT_FOUND} if unmatched.
     */
    private @NotNull LookupResult lookupTarget(@NotNull HttpMethod method) {
        var clusterOpt = Optional.ofNullable(targets.get(method))
                .or(() -> Optional.ofNullable(targets.get(HttpMethod.ANY)));

        if (clusterOpt.isPresent()) {
            return LookupResult.builder()
                    .kind(LookupKind.FOUND)
                    .cluster(clusterOpt.get())
                    .build();
        }

        if (!targets.isEmpty()) {
            return LookupResult.builder()
                    .kind(LookupKind.METHOD_NOT_ALLOWED)
                    .allowed(targets.keySet())
                    .build();
        }

        return LookupResult.builder()
                .kind(LookupKind.NOT_FOUND)
                .build();
    }
}
