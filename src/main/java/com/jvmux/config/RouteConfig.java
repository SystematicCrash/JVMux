package com.jvmux.config;

import com.jvmux.http.constant.HttpMethod;
import com.jvmux.routing.RouteNormalizer;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * Configuration entry mapping a virtual host, HTTP path, and methods to a cluster.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RouteConfig {

    private String host;
    private String path;
    private String cluster;

    @Builder.Default
    private @NotNull List<String> methods = new ArrayList<>();

    /**
     * Parses configured HTTP method strings into an {@link EnumSet}, defaulting to ANY.
     */
    public @NotNull EnumSet<HttpMethod> resolveMethods() {
        if (methods.isEmpty()) {
            return EnumSet.of(HttpMethod.ANY);
        }

        EnumSet<HttpMethod> methodSet = EnumSet.noneOf(HttpMethod.class);
        for (String m : methods) {
            if (m == null || m.isBlank()) continue;
            String normalized = m.trim().toUpperCase();
            if ("*".equals(normalized) || "ANY".equals(normalized)) {
                return EnumSet.of(HttpMethod.ANY);
            }
            try {
                methodSet.add(HttpMethod.valueOf(normalized));
            } catch (IllegalArgumentException e) {
                throw new ConfigException("Unknown HTTP method: '" + m + "' in route path '" + path + "'", e);
            }
        }

        return methodSet.isEmpty() ? EnumSet.of(HttpMethod.ANY) : methodSet;
    }

    /**
     * Validates the configured route host, path syntax, and path variable delimiters.
     */
    public void validate() {
        RouteNormalizer.normalizeHost(host);
        if (path != null) {
            RouteNormalizer.normalizePath(path);
        }
    }
}
