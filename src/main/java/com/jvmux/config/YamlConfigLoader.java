package com.jvmux.config;

import com.jvmux.model.Cluster;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * SnakeYAML-backed {@link ConfigLoader} supporting full proxy configs and cluster lists.
 */
public class YamlConfigLoader implements ConfigLoader {

    private final Yaml yaml;

    public YamlConfigLoader() {
        LoaderOptions loaderOptions = new LoaderOptions();
        loaderOptions.setAllowDuplicateKeys(false);
        loaderOptions.setMaxAliasesForCollections(50);
        this.yaml = new Yaml(new SafeConstructor(loaderOptions));
    }

    /**
     * Parses a {@link JvmuxConfig} from the provided YAML input stream.
     */
    @Override
    public JvmuxConfig load(InputStream inputStream) {
        if (inputStream == null) {
            throw new ConfigException("Input stream cannot be null");
        }

        try {
            Object parsed = yaml.load(inputStream);
            return parseJvmuxConfig(parsed);
        } catch (ConfigException e) {
            throw e;
        } catch (Exception e) {
            throw new ConfigException("Failed to parse YAML configuration: " + e.getMessage(), e);
        }
    }

    @Override
    public JvmuxConfig load(Path path) {
        if (path == null) {
            throw new ConfigException("Path cannot be null");
        }
        if (!Files.exists(path)) {
            throw new ConfigException("Configuration file does not exist: " + path);
        }

        try (InputStream in = Files.newInputStream(path)) {
            return load(in);
        } catch (IOException e) {
            throw new ConfigException("Failed to read configuration file: " + path, e);
        }
    }

    @Override
    public JvmuxConfig load(String yamlContent) {
        if (yamlContent == null || yamlContent.isBlank()) {
            throw new ConfigException("YAML content cannot be null or blank");
        }
        return load(new ByteArrayInputStream(yamlContent.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * Loads and parses a {@link JvmuxConfig} from a classpath resource.
     */
    public JvmuxConfig loadFromClasspath(String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            throw new ConfigException("Classpath resource cannot be null or blank");
        }

        String path = resourcePath.startsWith("/") ? resourcePath : "/" + resourcePath;
        try (InputStream in = getClass().getResourceAsStream(path)) {
            if (in == null) {
                throw new ConfigException("Resource not found on classpath: " + resourcePath);
            }
            return load(in);
        } catch (IOException e) {
            throw new ConfigException("Failed to read classpath resource: " + resourcePath, e);
        }
    }

    @Override
    public List<Cluster> loadClusters(InputStream inputStream) {
        return load(inputStream).toClusters();
    }

    @Override
    public List<Cluster> loadClusters(Path path) {
        return load(path).toClusters();
    }

    @Override
    public List<Cluster> loadClusters(String yamlContent) {
        return load(yamlContent).toClusters();
    }

    @Override
    public Map<String, Cluster> loadClusterMap(InputStream inputStream) {
        return load(inputStream).toClusterMap();
    }

    @Override
    public Map<String, Cluster> loadClusterMap(Path path) {
        return load(path).toClusterMap();
    }

    @Override
    public Map<String, Cluster> loadClusterMap(String yamlContent) {
        return load(yamlContent).toClusterMap();
    }

    /**
     * Converts a parsed YAML root object (mapping or cluster list) into a {@link JvmuxConfig}.
     */
    private JvmuxConfig parseJvmuxConfig(Object root) {
        if (root == null) {
            return new JvmuxConfig();
        }

        if (root instanceof List<?> list) {
            List<ClusterConfig> clusterConfigs = parseClusterList(list);
            return JvmuxConfig.builder().clusters(clusterConfigs).build();
        }

        if (!(root instanceof Map<?, ?> rootMap)) {
            throw new ConfigException("YAML root must be a mapping or a list of clusters, got: " + root.getClass().getSimpleName());
        }

        JvmuxConfig config = new JvmuxConfig();

        Object listenerObj = rootMap.get("listener");
        if (listenerObj instanceof Map<?, ?> listenerMap) {
            config.setListener(parseListener(listenerMap));
        }

        Object telemetryObj = rootMap.get("telemetry");
        if (telemetryObj instanceof Map<?, ?> telemetryMap) {
            config.setTelemetry(parseTelemetry(telemetryMap));
        }

        Object advancedObj = rootMap.get("advanced");
        if (advancedObj instanceof Map<?, ?> advancedMap) {
            config.setAdvanced(parseAdvanced(advancedMap));
        } else if (advancedObj != null) {
            throw new ConfigException("Expected 'advanced' section to be a mapping, got: " + advancedObj.getClass().getSimpleName());
        }

        Object clustersObj = rootMap.get("clusters");
        if (clustersObj instanceof List<?> clusterList) {
            config.setClusters(parseClusterList(clusterList));
        }

        Object routesObj = rootMap.get("routes");
        if (routesObj instanceof List<?> routeList) {
            config.setRoutes(parseRouteList(routeList));
        }

        return config;
    }

    /**
     * Extracts telemetry settings from a YAML mapping, accepting snake_case or camelCase keys.
     */
    private TelemetryConfig parseTelemetry(Map<?, ?> map) {
        TelemetryConfig.TelemetryConfigBuilder builder = TelemetryConfig.builder();

        if (map.containsKey("enabled")) {
            builder.enabled(Boolean.parseBoolean(String.valueOf(map.get("enabled"))));
        }
        Object serviceName = firstPresent(map, "service_name", "serviceName");
        if (serviceName != null && !String.valueOf(serviceName).isBlank()) {
            builder.serviceName(String.valueOf(serviceName).trim());
        }
        Object otlpEndpoint = firstPresent(map, "otlp_endpoint", "otlpEndpoint");
        if (otlpEndpoint != null) {
            builder.otlpEndpoint(String.valueOf(otlpEndpoint).trim());
        }
        Object exportInterval = firstPresent(map, "export_interval_ms", "exportIntervalMs");
        if (exportInterval != null) {
            long intervalMs = parseLong(exportInterval, "telemetry.export_interval_ms");
            if (intervalMs <= 0) {
                throw new ConfigException("telemetry.export_interval_ms must be positive, got: " + intervalMs);
            }
            builder.exportIntervalMs(intervalMs);
        }
        Object propagate = firstPresent(map, "propagate_trace_headers", "propagateTraceHeaders");
        if (propagate != null) {
            builder.propagateTraceHeaders(Boolean.parseBoolean(String.valueOf(propagate)));
        }
        Object includeStackTrace = firstPresent(map, "include_stack_trace", "includeStackTrace");
        if (includeStackTrace != null) {
            builder.includeStackTrace(Boolean.parseBoolean(String.valueOf(includeStackTrace)));
        }

        return builder.build();
    }

    /**
     * Extracts and validates advanced TCP/HTTP tuning settings from a YAML mapping.
     */
    private AdvancedConfig parseAdvanced(Map<?, ?> map) {
        AdvancedConfig.AdvancedConfigBuilder builder = AdvancedConfig.builder();

        Object tcpNoDelay = firstPresent(map, "tcp_no_delay", "tcpNoDelay");
        if (tcpNoDelay != null) {
            builder.tcpNoDelay(parseBoolean(tcpNoDelay, "advanced.tcp_no_delay"));
        }
        Optional.ofNullable(parseOptionalInt(map, "server_idle_timeout", "serverIdleTimeout"))
                .ifPresent(builder::serverIdleTimeout);
        Optional.ofNullable(parseOptionalInt(map, "client_idle_timeout", "clientIdleTimeout"))
                .ifPresent(builder::clientIdleTimeout);
        Optional.ofNullable(parseOptionalInt(map, "max_header_count", "maxHeaderCount"))
                .ifPresent(builder::maxHeaderCount);
        Optional.ofNullable(parseOptionalInt(map, "max_header_size", "maxHeaderSize"))
                .ifPresent(builder::maxHeaderSize);
        Optional.ofNullable(parseOptionalInt(map, "max_request_line_len", "maxRequestLineLen"))
                .ifPresent(builder::maxRequestLineLen);
        Optional.ofNullable(parseOptionalInt(map, "read_buffer_size", "readBufferSize"))
                .ifPresent(builder::readBufferSize);
        Optional.ofNullable(parseOptionalInt(map, "max_requests", "maxRequests"))
                .ifPresent(builder::maxRequests);

        AdvancedConfig advanced = builder.build();
        advanced.validate();
        return advanced;
    }

    /**
     * Extracts listener settings from a YAML mapping.
     */
    private ListenerConfig parseListener(Map<?, ?> map) {
        ListenerConfig.ListenerConfigBuilder builder = ListenerConfig.builder();

        if (map.containsKey("host")) {
            builder.host(String.valueOf(map.get("host")));
        }
        if (map.containsKey("port")) {
            builder.port(parseInt(map.get("port"), "listener.port"));
        }
        if (map.containsKey("backlog")) {
            builder.backlog(parseInt(map.get("backlog"), "listener.backlog"));
        }
        if (map.containsKey("max_requests_per_connection") || map.containsKey("maxRequestsPerConnection")) {
            Object val = map.containsKey("max_requests_per_connection")
                    ? map.get("max_requests_per_connection")
                    : map.get("maxRequestsPerConnection");
            builder.maxRequestsPerConnection(parseInt(val, "listener.max_requests_per_connection"));
        }

        return builder.build();
    }

    /**
     * Parses a YAML list of cluster entries into {@link ClusterConfig} objects.
     */
    private List<ClusterConfig> parseClusterList(List<?> list) {
        List<ClusterConfig> clusters = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> clusterMap) {
                clusters.add(parseCluster(clusterMap));
            } else if (item != null) {
                throw new ConfigException("Expected cluster mapping, got: " + item.getClass().getSimpleName());
            }
        }
        return clusters;
    }

    /**
     * Parses a single cluster mapping including its strategy and backend server list.
     */
    private ClusterConfig parseCluster(Map<?, ?> map) {
        Object nameObj = map.get("name");
        if (nameObj == null || String.valueOf(nameObj).isBlank()) {
            throw new ConfigException("Cluster name is required and cannot be empty");
        }

        String name = String.valueOf(nameObj).trim();
        String strategy = map.containsKey("strategy") ? String.valueOf(map.get("strategy")) : null;

        List<ServerConfig> servers = new ArrayList<>();
        Object serversObj = map.get("servers");
        if (serversObj instanceof List<?> serverList) {
            for (Object sObj : serverList) {
                if (sObj instanceof Map<?, ?> serverMap) {
                    servers.add(parseServer(serverMap));
                } else if (sObj != null) {
                    throw new ConfigException("Expected server mapping in cluster '" + name + "', got: " + sObj.getClass().getSimpleName());
                }
            }
        }

        return ClusterConfig.builder()
                .name(name)
                .strategy(strategy)
                .servers(servers)
                .build();
    }

    /**
     * Parses an individual upstream server mapping into a {@link ServerConfig}.
     */
    private ServerConfig parseServer(Map<?, ?> map) {
        ServerConfig.ServerConfigBuilder builder = ServerConfig.builder();

        if (map.containsKey("host")) {
            builder.host(String.valueOf(map.get("host")));
        }
        if (map.containsKey("port")) {
            builder.port(parseInt(map.get("port"), "server.port"));
        }
        if (map.containsKey("weight")) {
            builder.weight(parseInt(map.get("weight"), "server.weight"));
        }
        if (map.containsKey("healthy")) {
            builder.healthy(Boolean.parseBoolean(String.valueOf(map.get("healthy"))));
        }

        return builder.build();
    }

    /**
     * Parses a YAML list of route entries into {@link RouteConfig} objects.
     */
    private List<RouteConfig> parseRouteList(List<?> list) {
        List<RouteConfig> routes = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> routeMap) {
                routes.add(parseRoute(routeMap));
            }
        }
        return routes;
    }

    /**
     * Parses a single route mapping into a {@link RouteConfig}.
     */
    private RouteConfig parseRoute(Map<?, ?> map) {
        String host = map.get("host") != null ? String.valueOf(map.get("host")).trim() : null;
        String path = map.get("path") != null ? String.valueOf(map.get("path")).trim() : "/*";
        String cluster = map.get("cluster") != null ? String.valueOf(map.get("cluster")).trim() : null;

        List<String> methods = new ArrayList<>();
        Object methodsObj = map.get("methods");
        if (methodsObj instanceof List<?> mList) {
            for (Object m : mList) {
                if (m != null) methods.add(String.valueOf(m));
            }
        } else if (methodsObj != null) {
            methods.add(String.valueOf(methodsObj));
        }

        RouteConfig routeConfig = RouteConfig.builder()
                .host(host)
                .path(path)
                .cluster(cluster)
                .methods(methods)
                .build();
        routeConfig.validate();
        return routeConfig;
    }

    /**
     * Returns the value for the snake_case key if present, otherwise the camelCase key.
     */
    private Object firstPresent(Map<?, ?> map, String snakeKey, String camelKey) {
        if (map.containsKey(snakeKey)) {
            return map.get(snakeKey);
        }
        return map.get(camelKey);
    }

    private Integer parseOptionalInt(Map<?, ?> map, String snakeKey, String camelKey) {
        Object val = firstPresent(map, snakeKey, camelKey);
        if (val == null) {
            return null;
        }
        return parseInt(val, "advanced." + snakeKey);
    }

    private boolean parseBoolean(Object value, String fieldName) {
        if (value instanceof Boolean b) {
            return b;
        }
        String str = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        if ("true".equals(str)) return true;
        if ("false".equals(str)) return false;
        throw new ConfigException("Invalid boolean value for field '" + fieldName + "': " + value);
    }

    /**
     * Parses a numeric or string YAML value as a {@code long}, throwing {@link ConfigException} on failure.
     */
    private long parseLong(Object value, String fieldName) {
        if (value instanceof Number num) {
            return num.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new ConfigException("Invalid long value for field '" + fieldName + "': " + value, e);
        }
    }

    /**
     * Parses a numeric or string YAML value as an {@code int}, throwing {@link ConfigException} on failure.
     */
    private int parseInt(Object value, String fieldName) {
        if (value instanceof Number num) {
            return num.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new ConfigException("Invalid integer value for field '" + fieldName + "': " + value, e);
        }
    }
}
