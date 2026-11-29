package com.jvmux.network.routing;

import com.jvmux.network.http.constant.HttpMethod;
import com.jvmux.network.model.Cluster;
import lombok.Builder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.EnumSet;

@Builder
public record RouteSpec(
        @NotNull String path,
        @Nullable String prefix,
        @NotNull EnumSet<HttpMethod> methods,
        @NotNull Cluster cluster
) {
    public RouteSpec(@NotNull String path, @NotNull EnumSet<HttpMethod> methods, @NotNull Cluster cluster) {
        this(path, null, methods, cluster);
    }
}
