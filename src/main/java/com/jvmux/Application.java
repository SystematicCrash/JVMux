package com.jvmux;

import com.jvmux.config.AdvancedConfig;
import com.jvmux.config.JvmuxConfig;
import com.jvmux.config.ListenerConfig;
import com.jvmux.config.YamlConfigLoader;
import com.jvmux.http.constant.HttpConstants;
import com.jvmux.proxy.ProxyRelay;
import com.jvmux.routing.RouteTree;
import com.jvmux.routing.Router;
import com.jvmux.tcp.TcpConstants;
import com.jvmux.tcp.TcpServer;
import com.jvmux.observability.JvmuxEventListener;
import com.jvmux.observability.JvmuxTelemetry;
import lombok.Getter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Manages the lifecycle of the JVMux TCP proxy server, routing tree, and telemetry.
 */
public class Application implements AutoCloseable {

    @Getter
    private final @NotNull JvmuxConfig config;
    @Getter
    private final @NotNull RouteTree routeTree;
    @Getter
    private final @NotNull JvmuxTelemetry telemetry;
    private TcpServer tcpServer;
    private ExecutorService executor;
    /**
     * Indicates whether the accept loop is currently active across threads.
     */
    @Getter
    private volatile boolean running = false;

    /**
     * Callback executed with an initialized, lifecycle-managed {@link Application}.
     */
    @FunctionalInterface
    public interface ScopedConsumer {
        void accept(@NotNull Application app) throws Exception;
    }

    private Application(
            @NotNull JvmuxConfig config,
            @NotNull RouteTree routeTree,
            @NotNull JvmuxTelemetry telemetry
    ) {
        config.getAdvanced().validate();
        configureNetwork(config.getAdvanced());
        this.config = config;
        this.routeTree = routeTree;
        this.telemetry = telemetry;
        this.telemetry.events().onRuntimeInitialized(config);
    }

    public static void bootstrap() throws Exception {
        bootstrap(null);
    }

    /**
     * Loads configuration, registers a shutdown hook, and starts the proxy accept loop.
     */
    public static void bootstrap(@Nullable String configPath) throws Exception {
        JvmuxEventListener.logBootstrapStarted();
        JvmuxConfig config = loadConfiguration(configPath);
        runScoped(config, app -> {
            Thread shutdownHook = Thread.ofVirtual().unstarted(() -> {
                try {
                    app.close();
                } catch (Exception e) {
                    app.telemetry.events().onShutdownError("shutdown hook", e);
                }
            });
            Runtime.getRuntime().addShutdownHook(shutdownHook);
            try {
                app.start();
            } finally {
                try {
                    Runtime.getRuntime().removeShutdownHook(shutdownHook);
                } catch (IllegalStateException ignored) {
                    // JVM shutdown already in progress
                }
            }
        });
    }

    /**
     * Builds routing and telemetry from config and runs the action inside an auto-closed scope.
     */
    public static void runScoped(@NotNull JvmuxConfig config, @NotNull ScopedConsumer action) throws Exception {
        config.getAdvanced().validate();
        RouteTree routeTree = Router.fromConfig(config).build();
        JvmuxTelemetry telemetry = JvmuxTelemetry.fromConfig(config.getTelemetry());
        try (Application app = new Application(config, routeTree, telemetry)) {
            action.accept(app);
        }
    }

    /**
     * Runs the action inside an auto-closed application scope using a caller-provided telemetry instance.
     */
    public static void runScoped(
            @NotNull JvmuxConfig config,
            @NotNull JvmuxTelemetry telemetry,
            @NotNull ScopedConsumer action
    ) throws Exception {
        config.getAdvanced().validate();
        RouteTree routeTree = Router.fromConfig(config).build();
        try (Application app = new Application(config, routeTree, telemetry)) {
            action.accept(app);
        }
    }

    /**
     * Resolves and loads YAML configuration by CLI path, system property, env var, local file, or classpath.
     */
    public static @NotNull JvmuxConfig loadConfiguration(@Nullable String configPath) {
        YamlConfigLoader loader = new YamlConfigLoader();

        if (configPath != null && !configPath.isBlank()) {
            JvmuxEventListener.logConfigSource("CLI argument", configPath);
            return loader.load(Path.of(configPath));
        }

        String sysProp = System.getProperty("jvmux.config");
        if (sysProp != null && !sysProp.isBlank()) {
            JvmuxEventListener.logConfigSource("system property jvmux.config", sysProp);
            return loader.load(Path.of(sysProp));
        }

        String envVar = System.getenv("JVMUX_CONFIG");
        if (envVar != null && !envVar.isBlank()) {
            JvmuxEventListener.logConfigSource("JVMUX_CONFIG environment variable", envVar);
            return loader.load(Path.of(envVar));
        }

        Path localFile = Path.of("jvmux.yaml");
        if (Files.exists(localFile)) {
            JvmuxEventListener.logConfigSource("local file", localFile.toAbsolutePath().toString());
            return loader.load(localFile);
        }

        JvmuxEventListener.logConfigSource("classpath resource", "jvmux.yaml");
        return loader.loadFromClasspath("jvmux.yaml");
    }

    /**
     * Binds the TCP server and dispatches accepted connections onto virtual threads until stopped.
     */
    public void start() throws Exception {
        ListenerConfig listener = config.getListener();
        this.tcpServer = new TcpServer(listener.getHost(), listener.getPort(), listener.getBacklog());
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        this.running = true;

        telemetry.events().onListenerStarted(listener.getHost(), tcpServer.getPort(), listener.getBacklog());

        while (running && !tcpServer.isClosed()) {
            try {
                var socket = tcpServer.accept();
                executor.submit(() -> {
                    try (var proxy = new ProxyRelay(socket, routeTree, telemetry)) {
                        proxy.run();
                    } catch (Exception e) {
                        telemetry.events().onAcceptError(e);
                    }
                });
            } catch (Exception e) {
                if (!running || tcpServer.isClosed()) {
                    break;
                }
                telemetry.events().onAcceptError(e);
            }
        }
    }

    public int getPort() {
        return tcpServer != null ? tcpServer.getPort() : -1;
    }

    /**
     * Stops the TCP listener, shuts down the virtual-thread executor, and closes telemetry.
     */
    @Override
    public void close() throws Exception {
        try {
            if (!running && (tcpServer == null || tcpServer.isClosed())) {
                telemetry.close();
                return;
            }
            telemetry.events().onShutdownStarted();
            this.running = false;
            if (tcpServer != null && !tcpServer.isClosed()) {
                tcpServer.close();
            }
            if (executor != null && !executor.isShutdown()) {
                executor.shutdownNow();
                executor.awaitTermination(500, TimeUnit.MILLISECONDS);
            }
            telemetry.close();
            telemetry.events().onShutdownCompleted();
        } finally {
            configureNetwork(new AdvancedConfig());
        }
    }

    private static void configureNetwork(@NotNull AdvancedConfig advanced) {
        TcpConstants.configure(advanced);
        HttpConstants.configure(advanced);
    }
}