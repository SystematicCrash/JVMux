package com.jvmux;

import com.jvmux.config.JvmuxConfig;
import com.jvmux.config.ListenerConfig;
import com.jvmux.config.YamlConfigLoader;
import com.jvmux.network.proxy.ProxyRelay;
import com.jvmux.network.routing.RouteTree;
import com.jvmux.network.routing.Router;
import com.jvmux.network.tcp.TCPServer;
import com.jvmux.observability.JvmuxTelemetry;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class Application implements AutoCloseable {

    private static final Logger log = LogManager.getLogger(Application.class);

    private final JvmuxConfig config;
    private final RouteTree routeTree;
    private final JvmuxTelemetry telemetry;
    private TCPServer tcpServer;
    private ExecutorService executor;
    private volatile boolean running = false;

    @FunctionalInterface
    public interface ScopedConsumer {
        void accept(Application app) throws Exception;
    }

    private Application(JvmuxConfig config, RouteTree routeTree, JvmuxTelemetry telemetry) {
        this.config = config;
        this.routeTree = routeTree;
        this.telemetry = telemetry;
        log.info("Initialized JVMux runtime (clusters={}, routes={})",
                config.getClusters().size(), config.getRoutes().size());
    }

    public static void bootstrap() throws Exception {
        bootstrap(null);
    }

    public static void bootstrap(String configPath) throws Exception {
        log.info("Bootstrapping JVMux...");
        JvmuxConfig config = loadConfiguration(configPath);
        runScoped(config, app -> {
            Thread shutdownHook = Thread.ofVirtual().unstarted(() -> {
                try {
                    app.close();
                } catch (Exception e) {
                    log.error("Error during JVMux shutdown hook", e);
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

    public static void runScoped(JvmuxConfig config, ScopedConsumer action) throws Exception {
        Objects.requireNonNull(config, "JvmuxConfig cannot be null");
        Objects.requireNonNull(action, "ScopedConsumer cannot be null");
        RouteTree routeTree = Router.fromConfig(config).build();
        JvmuxTelemetry telemetry = JvmuxTelemetry.fromConfig(config.getTelemetry());
        try (Application app = new Application(config, routeTree, telemetry)) {
            action.accept(app);
        }
    }

    public static void runScoped(JvmuxConfig config, JvmuxTelemetry telemetry, ScopedConsumer action) throws Exception {
        Objects.requireNonNull(config, "JvmuxConfig cannot be null");
        Objects.requireNonNull(telemetry, "JvmuxTelemetry cannot be null");
        Objects.requireNonNull(action, "ScopedConsumer cannot be null");
        RouteTree routeTree = Router.fromConfig(config).build();
        try (Application app = new Application(config, routeTree, telemetry)) {
            action.accept(app);
        }
    }

    public static JvmuxConfig loadConfiguration(String configPath) {
        YamlConfigLoader loader = new YamlConfigLoader();

        if (configPath != null && !configPath.isBlank()) {
            log.info("Loading configuration from CLI argument: {}", configPath);
            return loader.load(Path.of(configPath));
        }

        String sysProp = System.getProperty("jvmux.config");
        if (sysProp != null && !sysProp.isBlank()) {
            log.info("Loading configuration from system property jvmux.config: {}", sysProp);
            return loader.load(Path.of(sysProp));
        }

        String envVar = System.getenv("JVMUX_CONFIG");
        if (envVar != null && !envVar.isBlank()) {
            log.info("Loading configuration from JVMUX_CONFIG environment variable: {}", envVar);
            return loader.load(Path.of(envVar));
        }

        Path localFile = Path.of("jvmux.yaml");
        if (Files.exists(localFile)) {
            log.info("Loading configuration from local file: {}", localFile.toAbsolutePath());
            return loader.load(localFile);
        }

        log.info("Loading default configuration from classpath resource: jvmux.yaml");
        return loader.loadFromClasspath("jvmux.yaml");
    }

    public void start() throws Exception {
        ListenerConfig listener = config.getListener();
        this.tcpServer = new TCPServer(listener.getHost(), listener.getPort(), listener.getBacklog());
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        this.running = true;

        log.info("JVMux is up and running on {}:{} (backlog={})",
                listener.getHost(), tcpServer.getPort(), listener.getBacklog());

        while (running && !tcpServer.isClosed()) {
            try {
                var socket = tcpServer.accept();
                log.debug("Accepted downstream connection from {}:{}",
                        socket.getInetAddress().getHostAddress(), socket.getPort());
                executor.submit(() -> {
                    try (var proxy = new ProxyRelay(socket, routeTree, telemetry)) {
                        proxy.run();
                    } catch (Exception e) {
                        log.error("Unhandled exception in proxy relay task", e);
                    }
                });
            } catch (Exception e) {
                if (!running || tcpServer.isClosed()) {
                    log.debug("Accept loop terminated cleanly on server shutdown");
                    break;
                }
                log.error("Error accepting incoming client connection", e);
            }
        }
    }

    public int getPort() {
        return tcpServer != null ? tcpServer.getPort() : -1;
    }

    public JvmuxConfig getConfig() {
        return config;
    }

    public RouteTree getRouteTree() {
        return routeTree;
    }

    public JvmuxTelemetry getTelemetry() {
        return telemetry;
    }

    public boolean isRunning() {
        return running;
    }

    @Override
    public void close() throws Exception {
        if (!running && (tcpServer == null || tcpServer.isClosed())) {
            telemetry.close();
            return;
        }
        log.info("Shutting down JVMux listener and worker threads...");
        this.running = false;
        if (tcpServer != null && !tcpServer.isClosed()) {
            tcpServer.close();
        }
        if (executor != null && !executor.isShutdown()) {
            executor.shutdownNow();
            executor.awaitTermination(500, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
        telemetry.close();
        log.info("JVMux shutdown complete");
    }
}
