package com.jvmux.network.http.exception;

import com.jvmux.network.http.model.HttpResponse;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jetbrains.annotations.NotNull;

/**
 * Converts thrown exceptions into plain-text HTTP error responses.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ErrorHandler {

    private static final int DEFAULT_STATUS = 500;
    private static final String DEFAULT_MESSAGE = "Internal Server Error";

    /**
     * Builds a plain-text HTTP response using the status and message derived from the error.
     */
    public static @NotNull HttpResponse toResponse(@NotNull Throwable error) {
        return HttpResponse.text(statusOf(error), bodyOf(error));
    }

    public static int statusOf(@NotNull Throwable error) {
        if (error instanceof HttpException http) {
            return http.getStatus();
        }
        return DEFAULT_STATUS;
    }

    private static @NotNull String bodyOf(@NotNull Throwable error) {
        if (error instanceof HttpException exception) {
            var message = exception.getMessage();
            if (message != null && !message.isEmpty()) {
                return message;
            }
        }
        return DEFAULT_MESSAGE;
    }
}
