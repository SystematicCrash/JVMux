package com.jvmux.network.http.codec.encode;

import com.jvmux.network.http.constant.Constants;
import com.jvmux.network.http.constant.HttpVersion;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

/**
 * Formats proxy-generated and rewritten HTTP header values.
 */
public class HeaderEncoder {

    /**
     * Rewrites occurrences of {@code oldDomain} to {@code newDomain} in a Location header.
     */
    public static Optional<String> formatLocation(String location, String oldDomain, String newDomain) {
        if (location == null || oldDomain == null || newDomain == null)
            return Optional.empty();

        if (location.contains(oldDomain))
            return location.replace(oldDomain, newDomain).describeConstable();

        return location.describeConstable();
    }

    /**
     * Appends the client IP to an existing X-Forwarded-For value, or returns it directly.
     */
    public static String formatForwardedFor(String forwardedFor, String clientIp) {
        return forwardedFor == null ? clientIp : forwardedFor + ", " + clientIp;
    }

    /**
     * Formats the current UTC timestamp in RFC 1123 HTTP-date format.
     */
    public static String formatDate() {
        return DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC));
    }

    /**
     * Builds the Keep-Alive header parameter string from configured idle timeout and max requests.
     */
    public static String formatKeepAlive() {
        return "timeout=" + Constants.getIdleTimeout() + ", max=" + Constants.getMaxRequests();
    }

    /**
     * Appends the JVMux hop entry to an existing Via header value.
     */
    public static String formatVia(String existingVia) {
        String jvmuxVia = HttpVersion.HTTP_1_1.value() + " JVMux";
        return (existingVia == null || existingVia.isBlank())
                ? jvmuxVia
                : existingVia + ", " + jvmuxVia;
    }
}
