package com.genesys.challenge.it;

import com.genesys.challenge.it.ApiCalls.Reply;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The published document as a client fetches it, and the redirect the UI page sends. This is the served
 * copy a consumer reads; {@code OpenApiDocumentTests} covers the file the build commits.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OpenApiHttpIntegrationTests {

    @LocalServerPort
    private int port;

    private JsonNode document() {
        Reply response = ApiCalls.get(port, "/v3/api-docs");
        assertEquals(200, response.status(), response.body());
        assertTrue(response.contentType().startsWith("application/json"), response.contentType());
        return response.json();
    }

    @Test
    void servesTheApiDocumentOverHttp() {
        JsonNode document = document();

        assertTrue(document.get("openapi").asString().startsWith("3."), document.get("openapi").toString());
        assertTrue(document.get("paths").has("/measurements"), document.get("paths").toString());
        assertTrue(document.get("paths").has("/measurements/aggregate"), document.get("paths").toString());
    }

    @Test
    void namesOnlyTheHostItWasRequestedOn() {
        JsonNode document = document();

        // springdoc derives one from the request; the build strips it before committing the file
        JsonNode servers = document.get("servers");
        assertTrue(servers != null && servers.size() == 1, String.valueOf(servers));
        assertEquals("http://localhost:" + port, servers.get(0).get("url").asString(), document.toString());
    }

    @Test
    void publishesTheMetricNamesTheServiceAccepts() {
        List<String> accepted = new ArrayList<>();
        document().findValues("enum").stream()
                .filter(JsonNode::isArray)
                .forEach(node -> node.valueStream().map(JsonNode::asString).forEach(accepted::add));

        assertTrue(accepted.contains("temperature"), accepted.toString());
        assertTrue(accepted.contains("wind_speed"), accepted.toString());
        assertTrue(accepted.contains("average"), accepted.toString());
    }

    @Test
    void redirectsTheUiPageToTheDocumentation() {
        Reply response = ApiCalls.get(port, "/swagger-ui.html");

        assertEquals(302, response.status(), response.body());
        assertTrue(response.headers().firstValue("Location").orElse("").contains("swagger-ui"),
                response.headers().map().toString());
    }
}
