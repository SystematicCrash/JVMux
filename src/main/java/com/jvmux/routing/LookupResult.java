package com.jvmux.routing;

import com.jvmux.http.constant.HttpMethod;
import com.jvmux.model.Cluster;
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
