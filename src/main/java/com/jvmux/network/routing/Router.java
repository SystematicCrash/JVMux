package com.jvmux.network.routing;

import com.jvmux.config.ConfigException;
import com.jvmux.config.JvmuxConfig;
import com.jvmux.config.RouteConfig;
import com.jvmux.network.http.constant.HttpMethod;
import com.jvmux.network.model.Cluster;
import lombok.Getter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;

import static com.jvmux.network.http.constant.HttpMethod.*;

/**
 * Builder and registry for collecting route definitions and compiling them into a {@link RouteTree}.
 */
@Getter
public class Router {

    private final List<RouteSpec> routes = new ArrayList<>();

    public Router() {
        this(true);
    }

    public Router(boolean includeDefaultRoutes) {
        if (includeDefaultRoutes) {
            this.registerDefaultRoutes();
        }
    }

    public void add(@NotNull String path, @NotNull Cluster handler, HttpMethod... methods) {
        this.add(path, null, handler, methods);
    }

    /**
     * Registers a route for {@code path} with an optional {@code prefix} and varargs HTTP methods.
     */
    public void add(@NotNull String path, @Nullable String prefix, @NotNull Cluster handler, HttpMethod... methods) {
        var set = methods.length == 0
                ? EnumSet.of(HttpMethod.ANY)
                : EnumSet.copyOf(Arrays.asList(methods));

        this.routes.add(RouteSpec.builder()
                .methods(set)
                .path(path)
                .prefix(prefix)
                .cluster(handler)
                .build());
    }

    public void add(@NotNull String path, @NotNull Cluster handler, @NotNull Set<HttpMethod> methods) {
        this.add(path, null, handler, methods);
    }

    /**
     * Registers a route for {@code path} with an optional {@code prefix} and a set of HTTP methods.
     */
    public void add(
            @NotNull String path,
            @Nullable String prefix,
            @NotNull Cluster handler,
            @NotNull Set<HttpMethod> methods
    ) {
        var set = methods.isEmpty()
                ? EnumSet.of(HttpMethod.ANY)
                : EnumSet.copyOf(methods);

        this.routes.add(RouteSpec.builder()
                .methods(set)
                .path(path)
                .prefix(prefix)
                .cluster(handler)
                .build());
    }

    /**
     * Constructs and validates a {@link Router} from the clusters and routes in {@code config}.
     */
    public static @NotNull Router fromConfig(@NotNull JvmuxConfig config) {
        Router router = new Router(false);
        if (config.getRoutes().isEmpty()) {
            return router;
        }

        Map<String, Cluster> clusterMap = config.toClusterMap();
        for (RouteConfig routeConfig : config.getRoutes()) {
            if (routeConfig == null) continue;

            String clusterName = routeConfig.getCluster();
            Cluster cluster = clusterMap.get(clusterName);
            if (cluster == null) {
                throw new ConfigException("Route path '" + routeConfig.getPath() +
                        "' references unknown cluster: '" + clusterName + "'");
            }

            router.add(routeConfig.getPath(), routeConfig.getPrefix(), cluster, routeConfig.resolveMethods());
        }

        router.build();
        return router;
    }

    public @NotNull RouteTree build() {
        return RouteTree.from(this.routes);
    }

    private void registerDefaultRoutes() {
        this.add("/", new Cluster("Dummy", Set.of()), GET, DELETE, POST);
    }
}
