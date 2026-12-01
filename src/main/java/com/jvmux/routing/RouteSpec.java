package com.jvmux.routing;

import com.jvmux.http.constant.HttpMethod;
import com.jvmux.model.Cluster;
import lombok.Builder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.EnumSet;

/**
 * Immutable route definition binding an optional host, path, HTTP methods, and target cluster.
 */
@Builder
public record RouteSpec(
        @Nullable String host,
        @NotNull String path,
        @NotNull EnumSet<HttpMethod> methods,
        @NotNull Cluster cluster
) {
    public RouteSpec(@NotNull String path, @NotNull EnumSet<HttpMethod> methods, @NotNull Cluster cluster) {
        this(null, path, methods, cluster);
    }
}
