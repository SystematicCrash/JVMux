package com.jvmux.config;

import com.jvmux.network.model.Cluster;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class JvmuxConfig {

    @Builder.Default
    private @NotNull ListenerConfig listener = new ListenerConfig();

    @Builder.Default
    private @NotNull TelemetryConfig telemetry = new TelemetryConfig();

    @Builder.Default
    private @NotNull List<ClusterConfig> clusters = new ArrayList<>();

    @Builder.Default
    private @NotNull List<RouteConfig> routes = new ArrayList<>();

    public @NotNull List<Cluster> toClusters() {
        List<Cluster> result = new ArrayList<>();
        for (ClusterConfig clusterConfig : clusters) {
            if (clusterConfig != null) {
                result.add(clusterConfig.toCluster());
            }
        }
        return result;
    }

    public @NotNull Map<String, Cluster> toClusterMap() {
        Map<String, Cluster> map = new LinkedHashMap<>();
        for (Cluster cluster : toClusters()) {
            if (map.containsKey(cluster.name())) {
                throw new ConfigException("Duplicate cluster name found: " + cluster.name());
            }
            map.put(cluster.name(), cluster);
        }
        return map;
    }
}
