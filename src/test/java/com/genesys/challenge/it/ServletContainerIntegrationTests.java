package com.genesys.challenge.it;

import com.genesys.challenge.it.ApiCalls.Reply;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Behaviour that exists only once a servlet container is in the path: its own rejection of a request
 * the application never sees, and the media type every error carries. A dispatcher-level test cannot
 * reach any of it, because there is no request line to be malformed.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ServletContainerIntegrationTests {

    @LocalServerPort
    private int port;

    @Test
    void answersAnUnknownPathWithAProblemDocument() {
        Reply response = ApiCalls.get(port, "/nothing-here");

        assertEquals(404, response.status(), response.body());
        assertTrue(response.contentType().startsWith("application/problem+json"), response.contentType());
        assertEquals("urn:problem-type:not-found", response.json().get("type").asString());
    }

    @Test
    void marksADeleteOfACollectionAsNotAllowedAndNotRetryable() {
        Reply response = ApiCalls.send(port, "DELETE", "/measurements", null, java.util.Map.of());

        assertEquals(405, response.status(), response.body());
        assertTrue(response.contentType().startsWith("application/problem+json"), response.contentType());
        assertEquals(false, response.json().get("retryable").asBoolean());
    }

    @Test
    void rejectsARequestLineTheContainerCannotParse() throws IOException {
        // %zz is not a valid escape: the container refuses the request before any mapping runs
        String status = sendRaw("GET /%zz HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n");

        assertTrue(status != null && status.startsWith("HTTP/1.1 400"), String.valueOf(status));
    }

    @Test
    void rejectsAVerbTheHttpSpecificationDoesNotDefine() throws IOException {
        String status = sendRaw("BREW /measurements HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n");

        assertTrue(status != null && (status.startsWith("HTTP/1.1 400") || status.startsWith("HTTP/1.1 405")),
                String.valueOf(status));
    }

    @Test
    void refusesARepresentationTheClientCannotAccept() {
        Reply response = ApiCalls.getAccepting(port, "/measurements", "application/xml");

        assertTrue(response.status() >= 400 && response.status() < 500,
                response.status() + " " + response.body());
    }

    /** Speaks HTTP by hand: the only way to send a request no client library would build. */
    private String sendRaw(String request) throws IOException {
        try (Socket socket = new Socket("localhost", port)) {
            socket.setSoTimeout(10_000);
            OutputStream out = socket.getOutputStream();
            out.write(request.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
            return reader.readLine();
        }
    }
}
