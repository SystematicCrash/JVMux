package com.jvmux.network.http.constant;

import com.jvmux.config.AdvancedConfig;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.jetbrains.annotations.NotNull;

import java.util.Set;

/**
 * Defines protocol delimiters, size limits, and validation sets for HTTP processing.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Constants {

    // Primitives for fast byte-level stream inspection
    public static final char CR = '\r';
    public static final char LF = '\n';
    public static final char SP = ' ';
    public static final char COLON = ':';
    public static final char SEMI_COLON = ';';

    // Strings for header parsing, building responses, and splitting
    public static final String CRLF = "\r\n";

    // limitations
    @Getter
    private static int maxHeaderCount;
    @Getter
    private static int maxHeaderSize;
    @Getter
    private static int maxRequestLineLen;
    @Getter
    private static int readBufferSize;
    @Getter
    private static int idleTimeout;
    @Getter
    private static int maxRequests;

    static {
        configure(new AdvancedConfig());
    }

    /**
     * Applies validated HTTP tuning settings from {@link AdvancedConfig}.
     */
    public static void configure(@NotNull AdvancedConfig config) {
        config.validate();
        maxHeaderCount = config.getMaxHeaderCount();
        maxHeaderSize = config.getMaxHeaderSize();
        maxRequestLineLen = config.getMaxRequestLineLen();
        readBufferSize = config.getReadBufferSize();
        idleTimeout = config.getServerIdleTimeout();
        maxRequests = config.getMaxRequests();
    }

    // validation
    public static final Set<String> VALID_METHODS = Set.of(
            HttpMethod.GET.value(),
            HttpMethod.HEAD.value(),
            HttpMethod.OPTIONS.value(),
            HttpMethod.DELETE.value(),
            HttpMethod.POST.value(),
            HttpMethod.PATCH.value()
    );
    public static final Set<String> SUPPORTED_VERSIONS = Set.of(
            HttpVersion.HTTP_1_1.value()
    );
    public static final Set<String> VALID_VERSIONS = Set.of(
            HttpVersion.HTTP_1_0.value(),
            HttpVersion.HTTP_1_1.value(),
            HttpVersion.HTTP_2.value(),
            HttpVersion.HTTP_3.value()
    );
    public static final Set<String> UNIQUE_HEADERS = Set.of(
            HttpHeader.HOST,
            HttpHeader.CONTENT_LENGTH,
            HttpHeader.TRANSFER_ENCODING,
            HttpHeader.CONTENT_TYPE,
            HttpHeader.AUTHORIZATION,
            HttpHeader.USER_AGENT,
            HttpHeader.REFERER,
            HttpHeader.DATE,
            HttpHeader.LOCATION,
            HttpHeader.ETAG,
            HttpHeader.LAST_MODIFIED,
            HttpHeader.RETRY_AFTER,
            HttpHeader.SERVER
    );

    public static final Set<String> REQUEST_MANDATORY_HEADERS = Set.of(
            HttpHeader.HOST
    );

    public static final Set<String> PAYLOAD_SPECIFIER_HEADERS = Set.of(
            HttpHeader.CONTENT_LENGTH,
            HttpHeader.TRANSFER_ENCODING
    );
}