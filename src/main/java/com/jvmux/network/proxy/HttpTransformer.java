package com.jvmux.network.proxy;

import com.jvmux.network.http.codec.encode.HeaderEncoder;
import com.jvmux.network.http.constant.HttpHeader;
import com.jvmux.network.http.model.HttpRequest;
import com.jvmux.network.http.model.HttpResponse;
import com.jvmux.network.model.Client;
import com.jvmux.network.model.Server;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;

/**
 * Rewrites HTTP request and response headers for upstream and downstream proxying.
 */
public class HttpTransformer {

    /**
     * Rewrites the Host header to the selected server and appends X-Forwarded-* headers.
     */
    public static @NotNull HttpRequest prepareForUpstream(
            @NotNull HttpRequest request,
            @NotNull Server server,
            @NotNull Client client
    ) {
        var headers = new HashMap<>(request.getHeaders());

        headers.put(HttpHeader.HOST, server.getUrl());
        headers.put(HttpHeader.X_FORWARDED_FOR, HeaderEncoder.formatForwardedFor(
                request.getHeader(HttpHeader.X_FORWARDED_FOR),
                client.clientIp()
        ));

        var originalHost = request.getHeader(HttpHeader.HOST);
        if (originalHost != null && !request.hasHeader(HttpHeader.X_FORWARDED_HOST)) {
            headers.put(HttpHeader.X_FORWARDED_HOST, originalHost);
        }

        headers.put(HttpHeader.X_FORWARDED_PROTO, "http");
        headers.put(HttpHeader.X_FORWARDED_PORT, String.valueOf(client.localPort()));

        return HttpRequest.builder()
                .method(request.getMethod())
                .path(request.getPath())
                .version(request.getVersion())
                .headers(headers)
                .body(request.getBody())
                .build();
    }

    /**
     * Strips hop-by-hop headers and rewrites Location headers from upstream to client host.
     */
    public static @NotNull HttpResponse prepareForDownstream(
            @NotNull HttpResponse response,
            @Nullable String requestHost,
            @NotNull String upstreamUrl
    ) {
        response.getHeaders().remove(HttpHeader.KEEP_ALIVE);
        response.getHeaders().remove(HttpHeader.UPGRADE);
        response.getHeaders().remove(HttpHeader.PROXY_AUTHENTICATE);
        response.getHeaders().remove(HttpHeader.PROXY_AUTHORIZATION);
        response.getHeaders().remove(HttpHeader.TRAILER);
        response.getHeaders().remove(HttpHeader.TE);

        HeaderEncoder.formatLocation(
                response.getHeader(HttpHeader.LOCATION),
                upstreamUrl,
                requestHost
        ).ifPresent((loc) -> response.setHeader(HttpHeader.LOCATION, loc));

        return response;
    }
}
