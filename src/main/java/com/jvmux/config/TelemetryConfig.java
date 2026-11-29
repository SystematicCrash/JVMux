package com.jvmux.config;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * OpenTelemetry and observability configuration for JVMux.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TelemetryConfig {

    @Builder.Default
    private boolean enabled = true;

    @Builder.Default
    private String serviceName = "jvmux";

    @Builder.Default
    private String otlpEndpoint = "";

    @Builder.Default
    private long exportIntervalMs = 5000L;

    @Builder.Default
    private boolean propagateTraceHeaders = true;

    @Builder.Default
    private boolean includeStackTrace = false;
}
