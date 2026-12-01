package com.genesys.challenge.it;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * HTTP to the running server through the JDK client: one connection per call, no test client in the
 * way, so what a test sees is what a real client would.
 */
final class ApiCalls {

    static final ObjectMapper JSON = new ObjectMapper();

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    record Reply(int status, String body, HttpHeaders headers) {

        JsonNode json() {
            return JSON.readTree(body);
        }

        String contentType() {
            return headers.firstValue("Content-Type").orElse("");
        }
    }

    static Reply get(int port, String path) {
        return send(port, "GET", path, null, Map.of());
    }

    static Reply getAccepting(int port, String path, String accept) {
        return send(port, "GET", path, null, Map.of("Accept", accept));
    }

    static Reply postJson(int port, String body) {
        return send(port, "POST", "/measurements", body, Map.of("Content-Type", "application/json"));
    }

    static Reply post(int port, String path, String body, String contentType) {
        return send(port, "POST", path, body, Map.of("Content-Type", contentType));
    }

    static Reply send(int port, String method, String path, String body, Map<String, String> headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20));
        headers.forEach(request::header);
        request.method(method, null == body
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        try {
            HttpResponse<String> response = CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Reply(response.statusCode(), response.body(), response.headers());
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(method + " " + path + " did not complete", e);
        }
    }

    static String reading(int sensor, String metric, String value, java.time.Instant at) {
        return "{\"sensor\":" + sensor + ",\"type\":\"" + metric + "\",\"value\":" + value
                + ",\"recorded_at\":\"" + at + "\"}";
    }

    private ApiCalls() {
    }
}
