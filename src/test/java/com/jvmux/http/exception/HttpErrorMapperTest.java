package com.jvmux.http.exception;

import com.jvmux.http.constant.HttpHeader;
import com.jvmux.http.model.HttpResponse;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class HttpErrorMapperTest {

    @Test
    void shouldConvertHttpExceptionToResponseWithStatusAndMessage() {
        HttpException exception = HttpException.notFound();
        HttpResponse response = HttpErrorMapper.toResponse(exception);

        assertEquals(404, response.getStatus());
        assertEquals("text/plain", response.getHeader(HttpHeader.CONTENT_TYPE));
    }

    @Test
    void shouldConvertGenericExceptionToDefault500Response() {
        Exception genericException = new IOException("Disk failure");
        HttpResponse response = HttpErrorMapper.toResponse(genericException);

        assertEquals(500, response.getStatus());
        assertEquals("text/plain", response.getHeader(HttpHeader.CONTENT_TYPE));
    }

    @Test
    void shouldHandleHttpExceptionWithEmptyMessage() {
        HttpException exception = new HttpException(400, "");
        HttpResponse response = HttpErrorMapper.toResponse(exception);

        assertEquals(400, response.getStatus());
    }
}
