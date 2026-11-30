package com.jvmux.http.io;

import com.jvmux.http.constant.HttpMethod;
import com.jvmux.http.constant.HttpVersion;
import com.jvmux.http.exception.HttpException;
import com.jvmux.http.model.HttpRequest;
import com.jvmux.http.model.HttpResponse;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class HttpClientServerTest {

    @Test
    void shouldWriteAndReadHttpRequestBetweenClientAndServer() throws IOException {
        String bodyText = "Request payload data";
        byte[] bodyBytes = bodyText.getBytes(StandardCharsets.US_ASCII);

        Map<String, String> headers = new HashMap<>();
        headers.put("host", "backend.local");
        headers.put("content-length", String.valueOf(bodyBytes.length));

        HttpRequest originalRequest = HttpRequest.builder()
                .method(HttpMethod.POST)
                .path("/submit")
                .version(HttpVersion.HTTP_1_1)
                .headers(headers)
                .body(new ByteArrayInputStream(bodyBytes))
                .build();

        ByteArrayOutputStream pipe = new ByteArrayOutputStream();
        HttpClientIO.writeRequest(originalRequest, pipe);

        ByteArrayInputStream serverIn = new ByteArrayInputStream(pipe.toByteArray());
        HttpRequest receivedRequest = HttpServerIO.readRequest(serverIn);

        assertNotNull(receivedRequest);
        assertEquals(HttpMethod.POST, receivedRequest.getMethod());
        assertEquals("/submit", receivedRequest.getPath());
        assertEquals(HttpVersion.HTTP_1_1, receivedRequest.getVersion());
        assertEquals("backend.local", receivedRequest.getHeader("host"));
        assertEquals(String.valueOf(bodyBytes.length), receivedRequest.getHeader("content-length"));

        byte[] readBody = receivedRequest.getBody().readNBytes(bodyBytes.length);
        assertEquals(bodyText, new String(readBody, StandardCharsets.US_ASCII));
    }

    @Test
    void shouldWriteAndReadHttpResponseBetweenServerAndClient() throws IOException {
        String bodyText = "Response message payload";
        byte[] bodyBytes = bodyText.getBytes(StandardCharsets.US_ASCII);

        Map<String, String> headers = new HashMap<>();
        headers.put("content-type", "text/plain");
        headers.put("content-length", String.valueOf(bodyBytes.length));

        HttpResponse originalResponse = HttpResponse.builder()
                .status(200)
                .version(HttpVersion.HTTP_1_1)
                .headers(headers)
                .body(new ByteArrayInputStream(bodyBytes))
                .build();

        ByteArrayOutputStream pipe = new ByteArrayOutputStream();
        HttpServerIO.writeResponse(originalResponse, pipe);

        ByteArrayInputStream clientIn = new ByteArrayInputStream(pipe.toByteArray());
        HttpResponse receivedResponse = HttpClientIO.readResponse(clientIn);

        assertNotNull(receivedResponse);
        assertEquals(200, receivedResponse.getStatus());
        assertEquals(HttpVersion.HTTP_1_1, receivedResponse.getVersion());
        assertEquals("text/plain", receivedResponse.getHeader("content-type"));
        assertEquals(String.valueOf(bodyBytes.length), receivedResponse.getHeader("content-length"));

        byte[] readBody = receivedResponse.getBody().readNBytes(bodyBytes.length);
        assertEquals(bodyText, new String(readBody, StandardCharsets.US_ASCII));
    }

    @Test
    void shouldThrowBadRequestOnMalformedClientRequest() {
        String malformed = "INVALID_LINE\r\n\r\n";
        ByteArrayInputStream in = new ByteArrayInputStream(malformed.getBytes(StandardCharsets.US_ASCII));

        HttpException ex = assertThrows(HttpException.class, () -> HttpServerIO.readRequest(in));
        assertEquals(400, ex.getStatus());
    }

    @Test
    void shouldThrowBadGatewayOnMalformedUpstreamResponse() {
        String malformed = "INVALID_RESPONSE_LINE\r\n\r\n";
        ByteArrayInputStream in = new ByteArrayInputStream(malformed.getBytes(StandardCharsets.US_ASCII));

        HttpException ex = assertThrows(HttpException.class, () -> HttpClientIO.readResponse(in));
        assertEquals(502, ex.getStatus());
    }

    @Test
    void shouldReturnNullWhenStreamIsEmpty() throws IOException {
        ByteArrayInputStream empty = new ByteArrayInputStream(new byte[0]);
        assertNull(HttpServerIO.readRequest(empty));
        assertNull(HttpClientIO.readResponse(empty));
    }
}
