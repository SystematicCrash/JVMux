package com.jvmux.routing;

import com.jvmux.config.ConfigException;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Validates, normalizes, and splits host headers and route paths for {@link RouteTree}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class RouteNormalizer {

    public static final String WILDCARD_HOST = "*";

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
     * Validates and normalizes a route path by trimming whitespace, stripping trailing slashes,
     * and validating any {@code {variable}} path segments.
     */
    public static @NotNull String normalizePath(@NotNull String path) {
        String trimmed = path.trim();
        if (trimmed.equals("/") || trimmed.isEmpty()) {
            return trimmed;
        }
        if (!trimmed.startsWith("/")) {
            throw new ConfigException("Route path must start with '/': " + path);
        }
        String normalized = trimmed.replaceAll("/+$", "");
        validatePathVariables(normalized, path);
        return normalized;
    }

    public static boolean isPathVariable(@NotNull String segment) {
        if (segment.length() < 3 || !segment.startsWith("{") || !segment.endsWith("}")) {
            return false;
        }
        String inner = extractVariableName(segment);
        return inner.indexOf('{') < 0
                && inner.indexOf('}') < 0
                && inner.chars().noneMatch(Character::isWhitespace);
    }

    public static @NotNull String extractVariableName(@NotNull String segment) {
        return segment.substring(1, segment.length() - 1);
    }

    private static void validatePathVariables(@NotNull String normalizedPath, @NotNull String rawPath) {
        Set<String> seenVariables = new HashSet<>();
        for (String segment : splitPath(normalizedPath)) {
            if (!hasVariableDelimiter(segment)) {
                continue;
            }
            if (!isPathVariable(segment)) {
                throw new ConfigException("Invalid path variable '" + segment + "' in route path: " + rawPath);
            }
            String varName = extractVariableName(segment);
            if (!seenVariables.add(varName)) {
                throw new ConfigException("Duplicate path variable '{" + varName + "}' in route path: " + rawPath);
            }
        }
    }

    private static boolean hasVariableDelimiter(@NotNull String segment) {
        return segment.indexOf('{') >= 0 || segment.indexOf('}') >= 0;
    }

    /**
     * Extracts the host portion from a {@code host:port} string, or returns {@code null} if no port is present.
     */
    public static @Nullable String stripPort(@NotNull String host) {
        int colonIdx = host.lastIndexOf(':');
        if (colonIdx <= 0) {
            return null;
        }
        if (host.startsWith("[") && host.indexOf(']') > colonIdx) {
            return null;
        }
        return host.substring(0, colonIdx);
    }

    /**
     * Strips any trailing query string from a request target path.
     */
    public static @NotNull String stripQuery(@NotNull String path) {
        int queryIdx = path.indexOf('?');
        return queryIdx >= 0 ? path.substring(0, queryIdx) : path;
    }

    /**
     * Splits a normalized path into non-empty path segments, returning an empty array for {@code "/"}.
     */
    public static @NotNull String[] splitPath(@NotNull String path) {
        if (path.isEmpty() || "/".equals(path)) {
            return new String[0];
        }
        return Arrays.stream(path.split("/"))
                .filter(segment -> !segment.isEmpty())
                .toArray(String[]::new);
    }
}