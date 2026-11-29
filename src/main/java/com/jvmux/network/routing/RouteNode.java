package com.jvmux.network.routing;

import com.jvmux.network.http.constant.HttpMethod;
import com.jvmux.network.model.Cluster;
import org.jetbrains.annotations.NotNull;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Radix-style trie node storing child path segments and method-keyed route targets.
 */
public class RouteNode {

    /**
     * Target backend cluster paired with the route prefix to strip before forwarding.
     */
    public record RouteTarget(@NotNull Cluster cluster, @NotNull String prefix) {}

    private final Map<String, RouteNode> children = new HashMap<>();
    public final EnumMap<HttpMethod, RouteTarget> targets = new EnumMap<>(HttpMethod.class);

    /**
     * Recursively matches path segments against child nodes, falling back to
     * targets on the deepest matched node as a prefix match.
     */
    public @NotNull LookupResult lookup(
            @NotNull HttpMethod method,
            @NotNull String[] segments,
            int idx,
            @NotNull String rawPath,
            @NotNull Map<String, String> params
    ) {
        if (idx == segments.length) {
            return lookupTarget(method, rawPath);
        }

        RouteNode child = children.get(segments[idx]);
        if (child == null) {
            return lookupTarget(method, rawPath);
        }

        return child.lookup(method, segments, idx + 1, rawPath, params);
    }

    public @NotNull RouteNode insert(@NotNull String segment) {
        return children.computeIfAbsent(segment, k -> new RouteNode());
    }

    /**
     * Resolves an exact method or {@link HttpMethod#ANY} target on this node,
     * returning {@code METHOD_NOT_ALLOWED} or {@code NOT_FOUND} if unmatched.
     */
    private @NotNull LookupResult lookupTarget(@NotNull HttpMethod method, @NotNull String rawPath) {
        var targetOpt = Optional.ofNullable(targets.get(method))
                .or(() -> Optional.ofNullable(targets.get(HttpMethod.ANY)));

        if (targetOpt.isPresent()) {
            RouteTarget target = targetOpt.get();
            return LookupResult.builder()
                    .kind(LookupKind.FOUND)
                    .cluster(target.cluster())
                    .resolvedPath(RouteTree.stripPrefix(rawPath, target.prefix()))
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
