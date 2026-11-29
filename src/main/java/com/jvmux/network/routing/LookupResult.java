package com.jvmux.network.routing;

import com.jvmux.network.http.constant.HttpMethod;
import com.jvmux.network.model.Cluster;
import lombok.Builder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Set;

/**
 * Result of a route lookup carrying the match status, target cluster,
 * prefix-stripped path, allowed methods on 405, and extracted parameters.
 */
@Builder
public record LookupResult(
    @NotNull LookupKind kind,
    @Nullable Cluster cluster,
    @Nullable String resolvedPath,
    @Nullable Set<HttpMethod> allowed,
    @Nullable Map<String, String> params
) {}
