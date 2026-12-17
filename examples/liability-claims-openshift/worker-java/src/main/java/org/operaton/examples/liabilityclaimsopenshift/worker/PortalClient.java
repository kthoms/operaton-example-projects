package org.operaton.examples.liabilityclaimsopenshift.worker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

/** The portal's internal API (header {@code X-Internal-Token}). */
public class PortalClient {

    /** The policy as the portal returns it; amounts in whole euros. */
    public record Policy(String policyNumber, String holderName, String holderEmail, boolean active, long coverageSum,
                         long deductible) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String baseUrl;
    private final String token;

    public PortalClient(String baseUrl, String token) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.token = token;
    }

    /** The policy, or empty when the portal does not know it (404). */
    public Optional<Policy> policy(String policyNumber) {
        HttpResponse<String> response = send(request("/internal/policies/" + encode(policyNumber)).GET().build());
        if (response.statusCode() == 404) {
            return Optional.empty();
        }
        requireStatus(response, 200);
        try {
            JsonNode json = JSON.readTree(response.body());
            return Optional.of(new Policy(json.path("policyNumber").asText(), json.path("holderName").asText(),
                json.path("holderEmail").asText(), json.path("active").asBoolean(), json.path("coverageSum").asLong(),
                json.path("deductible").asLong()));
        } catch (IOException e) {
            throw new IllegalStateException("Unreadable policy response: " + response.body(), e);
        }
    }

    /**
     * Records the payment of the claim. 201 (new) and 200 (the claim was paid before) both count as done: the call is
     * idempotent, so a retry after a lost completion creates no second payment.
     */
    public void pay(String claimNumber, long amount) {
        HttpResponse<String> response = send(request("/internal/claims/" + encode(claimNumber) + "/payments")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"amount\":" + amount + "}")).build());
        if (response.statusCode() != 200 && response.statusCode() != 201) {
            throw new IllegalStateException("Payment for " + claimNumber + " refused: HTTP " + response.statusCode()
                + " " + response.body());
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(15))
            .header("X-Internal-Token", token);
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException("Portal not reachable: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while calling the portal", e);
        }
    }

    private static void requireStatus(HttpResponse<String> response, int expected) {
        if (response.statusCode() != expected) {
            throw new IllegalStateException("Portal answered HTTP " + response.statusCode() + ": " + response.body());
        }
    }

    private static String encode(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
