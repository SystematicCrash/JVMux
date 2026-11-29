package com.jvmux;

import com.jvmux.config.JvmuxConfig;
import com.jvmux.config.ListenerConfig;
import com.jvmux.config.YamlConfigLoader;
import com.jvmux.network.proxy.ProxyRelay;
import com.jvmux.network.routing.RouteTree;
import com.jvmux.network.routing.Router;
import com.jvmux.network.tcp.TCPServer;
import com.jvmux.observability.JvmuxEventListener;
import com.jvmux.observability.JvmuxTelemetry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class Application implements AutoCloseable {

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
        this.telemetry.events().onRuntimeInitialized(config);
    }

    public static void bootstrap() throws Exception {
        bootstrap(null);
    }

    public static void bootstrap(String configPath) throws Exception {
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

    public void start() throws Exception {
        ListenerConfig listener = config.getListener();
        this.tcpServer = new TCPServer(listener.getHost(), listener.getPort(), listener.getBacklog());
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
    }
}
