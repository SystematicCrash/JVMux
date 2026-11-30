package com.jvmux.config;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.jetbrains.annotations.NotNull;

/**
 * Advanced TCP and HTTP protocol tuning parameters with validated bounds.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdvancedConfig {

    public static final int MIN_IDLE_TIMEOUT_MS = 100;
    public static final int MAX_IDLE_TIMEOUT_MS = 300_000;
    public static final int MIN_HEADER_COUNT = 1;
    public static final int MAX_HEADER_COUNT = 1_000;
    public static final int MIN_HEADER_SIZE = 1_024;
    public static final int MAX_HEADER_SIZE = 1_048_576;
    public static final int MIN_REQUEST_LINE_LEN = 128;
    public static final int MAX_REQUEST_LINE_LEN = 65_536;
    public static final int MIN_READ_BUFFER_SIZE = 1_024;
    public static final int MAX_READ_BUFFER_SIZE = 1_048_576;
    public static final int MIN_MAX_REQUESTS = 1;
    public static final int MAX_MAX_REQUESTS = 100_000;

    @Builder.Default
    private boolean tcpNoDelay = true;

    @Builder.Default
    private int serverIdleTimeout = 15_000;

    @Builder.Default
    private int clientIdleTimeout = 15_000;

    @Builder.Default
    private int maxHeaderCount = 100;

    @Builder.Default
    private int maxHeaderSize = 8 * 1024;

    @Builder.Default
    private int maxRequestLineLen = 8 * 1024;

    @Builder.Default
    private int readBufferSize = 8 * 1024;

    @Builder.Default
    private int maxRequests = 50;

    /**
     * Validates that all numeric network settings fall within safe operational bounds.
     */
    public void validate() {
        requireRange(serverIdleTimeout, MIN_IDLE_TIMEOUT_MS, MAX_IDLE_TIMEOUT_MS, "advanced.server_idle_timeout");
        requireRange(clientIdleTimeout, MIN_IDLE_TIMEOUT_MS, MAX_IDLE_TIMEOUT_MS, "advanced.client_idle_timeout");
        requireRange(maxHeaderCount, MIN_HEADER_COUNT, MAX_HEADER_COUNT, "advanced.max_header_count");
        requireRange(maxHeaderSize, MIN_HEADER_SIZE, MAX_HEADER_SIZE, "advanced.max_header_size");
        requireRange(maxRequestLineLen, MIN_REQUEST_LINE_LEN, MAX_REQUEST_LINE_LEN, "advanced.max_request_line_len");
        requireRange(readBufferSize, MIN_READ_BUFFER_SIZE, MAX_READ_BUFFER_SIZE, "advanced.read_buffer_size");
        requireRange(maxRequests, MIN_MAX_REQUESTS, MAX_MAX_REQUESTS, "advanced.max_requests");
    }

    private static void requireRange(int value, int min, int max, @NotNull String field) {
        if (value < min || value > max) {
            throw new ConfigException(field + " must be between " + min + " and " + max + ", got: " + value);
        }
    }
}