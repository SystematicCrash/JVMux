package com.jvmux.routing;

import com.jvmux.config.ConfigException;
import com.jvmux.http.constant.HttpMethod;
import com.jvmux.model.Cluster;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Radix-style trie node storing static and parameterized child segments and method-keyed route targets.
 */
public class RouteNode {

    private final Map<String, RouteNode> children = new HashMap<>();
    private @Nullable RouteNode paramChild;
    private @Nullable String paramName;
    public final EnumMap<HttpMethod, Cluster> targets = new EnumMap<>(HttpMethod.class);

    /**
     * Recursively matches static segments first, then parameterized segments, falling back to
     * targets on the deepest matched node.
     */
    public @NotNull LookupResult lookup(
            @NotNull HttpMethod method,
            @NotNull String[] segments,
            int idx,
            @NotNull Map<String, String> params
    ) {
        if (idx == segments.length) {
            return lookupTarget(method, params);
        }

        RouteNode staticChild = children.get(segments[idx]);
        if (staticChild != null) {
            LookupResult staticResult = staticChild.lookup(method, segments, idx + 1, params);
            if (staticResult.kind() != LookupKind.NOT_FOUND) {
                return staticResult;
            }
        }

        if (paramChild != null && paramName != null) {
            params.put(paramName, segments[idx]);
            LookupResult paramResult = paramChild.lookup(method, segments, idx + 1, params);
            if (paramResult.kind() != LookupKind.NOT_FOUND) {
                return paramResult;
            }
            params.remove(paramName);
        }

        return lookupTarget(method, params);
    }

    /**
     * Inserts or reuses a static or {@code {variable}} child node for the given segment.
     */
    public @NotNull RouteNode insert(@NotNull String segment, @NotNull String host, @NotNull String path) {
        if (!RouteNormalizer.isPathVariable(segment)) {
            return children.computeIfAbsent(segment, k -> new RouteNode());
        }

        String varName = RouteNormalizer.extractVariableName(segment);
        if (this.paramChild == null) {
            this.paramName = varName;
            this.paramChild = new RouteNode();
            return this.paramChild;
        }
        if (!varName.equals(this.paramName)) {
            throw new ConfigException(
                    "Conflicting path variable '{" + varName + "}' in route '" + path
                            + "' for host '" + host + "': already defined as '{" + this.paramName + "}'");
        }
        return this.paramChild;
    }

    /**
     * Resolves an exact method or {@link HttpMethod#ANY} target on this node,
     * returning {@code METHOD_NOT_ALLOWED} or {@code NOT_FOUND} if unmatched.
     */
    private @NotNull LookupResult lookupTarget(@NotNull HttpMethod method, @NotNull Map<String, String> params) {
        var clusterOpt = Optional.ofNullable(targets.get(method))
                .or(() -> Optional.ofNullable(targets.get(HttpMethod.ANY)));

        if (clusterOpt.isPresent()) {
            return LookupResult.builder()
                    .kind(LookupKind.FOUND)
                    .cluster(clusterOpt.get())
                    .params(params.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(params)))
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
