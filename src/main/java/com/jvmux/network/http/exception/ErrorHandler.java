package com.jvmux.network.http.exception;

import com.jvmux.network.http.model.HttpResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public final class ErrorHandler {

    private static final Logger log = LogManager.getLogger(ErrorHandler.class);
    private static final int DEFAULT_STATUS = 500;
    private static final String DEFAULT_MESSAGE = "Internal Server Error";

    private ErrorHandler() {}

    public static HttpResponse toResponse(Throwable error) {
        int status = statusOf(error);
        String body = bodyOf(error);
        if (status >= 500) {
            log.error("Mapping failure to HTTP {} response: {}", status, body, error);
        } else {
            log.debug("Mapping HttpException to HTTP {} response: {}", status, body);
        }
        return HttpResponse.text(status, body);
    }

    public static int statusOf(Throwable error) {
        if (error instanceof HttpException http) {
            return http.getStatus();
        }
        return DEFAULT_STATUS;
    }

    private static String bodyOf(Throwable error) {
        if (error instanceof HttpException exception) {
            var message = exception.getMessage();
            if (message != null && !message.isEmpty()) {
                return message;
            }
        }
        return DEFAULT_MESSAGE;
    }
}
