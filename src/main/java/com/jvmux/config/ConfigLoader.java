package com.jvmux.config;

import com.jvmux.network.model.Cluster;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Contract for loading JVMux proxy configurations and cluster definitions.
 */
public interface ConfigLoader {

    /**
     * Loads the full JVMux configuration from an input stream.
     */
    JvmuxConfig load(InputStream inputStream);

    JvmuxConfig load(Path path);

    JvmuxConfig load(String yamlContent);

    /**
     * Loads backend clusters from an input stream.
     */
    List<Cluster> loadClusters(InputStream inputStream);

    List<Cluster> loadClusters(Path path);

    List<Cluster> loadClusters(String yamlContent);

    /**
     * Loads backend clusters keyed by cluster name from an input stream.
     */
    Map<String, Cluster> loadClusterMap(InputStream inputStream);

    Map<String, Cluster> loadClusterMap(Path path);

    Map<String, Cluster> loadClusterMap(String yamlContent);
}
