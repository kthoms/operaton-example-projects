package org.operaton.examples.liabilityclaimsopenshift.it;

import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The Bash worker container against the real engine and portal: a claim without a usable image gets
 * {@code photoCheck=unclear} with a reason (never {@code no}) and no incident (Review Focus); only the {@code llm}
 * test sends a photo through Ollama and a vision model.
 *
 * <p>The ITs reach {@code Task_CheckPhotos} the way {@link PortalIT} reaches the document wait: the claim is reported
 * through the portal, then the instance is moved from the policy lookup (no Java worker here) and the classification
 * (an LLM call) to the photo check by a process instance modification.
 */
class PhotoCheckIT {

    static final CapitolStack STACK = new CapitolStack()
        .withEngineReplicas(1)
        .withEngineEnv("OLLAMA_BASE_URL", EngineIT.UNREACHABLE_OLLAMA)
        .withBashWorker();

    @BeforeAll
    static void startStack() {
        STACK.start();
    }

    @AfterAll
    static void stopStack() {
        STACK.close();
    }

    static RequestSpecification engine() {
        return given().baseUri(STACK.engineRestUrl()).auth().preemptive().basic("demo", "demo");
    }

    @Test
    void noImagesGivesUnclear() throws Exception {
        String instance = claimAtPhotoCheck("Mein Hund hat ein Fahrrad beschädigt.", Map.of(), Map.of(), null);

        assertUnclearWithReasonAndNoIncident(instance, "keine Fotos");
    }

    /**
     * The portal sniffs the content of every upload and refuses what is not a JPEG, PNG or PDF, so a corrupt image
     * cannot get in through the UI. The test inserts it into the portal's table instead, which is how an image that
     * became unreadable after the upload (storage damage, a truncated copy) would look to the worker.
     */
    @Test
    void corruptImageGivesUnclear() throws Exception {
        byte[] noise = new byte[64];
        new Random(42).nextBytes(noise);
        noise[0] = 0; // neither the JPEG nor the PNG signature
        String instance = claimAtPhotoCheck("Mein Hund hat ein Fahrrad beschädigt.", Map.of(), Map.of(), noise);

        assertUnclearWithReasonAndNoIncident(instance, "nicht lesbar");
        // The listing returned the inserted document and the handler skipped it: not the no-image branch.
        assertThat(STACK.bashWorker.getLogs()).contains("is no valid JPEG/PNG, skipped");
    }

    /** A valid image and an Ollama that cannot be reached (the host does not exist): retries, then an incident. */
    @Test
    void ollamaUnreachableRaisesIncident() throws Exception {
        String instance = claimAtPhotoCheck("Mein Hund hat ein Fahrrad beschädigt.",
            Map.of("foto.png", PortalIT.PNG), Map.of("foto.png", "image/png"), null);

        try {
            await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> {
                JsonPath incidents = engine().queryParam("processInstanceId", instance)
                    .when().get("/incident").then().statusCode(200).extract().jsonPath();
                assertThat(incidents.getList("activityId")).containsExactly("Task_CheckPhotos");
                assertThat(incidents.getString("[0].incidentType")).isEqualTo("failedExternalTask");
            });
        } catch (ConditionTimeoutException e) {
            throw new AssertionError("No incident for " + instance + "; worker log:\n" + STACK.bashWorker.getLogs(), e);
        }
        assertThat(engine().queryParam("processInstanceId", instance).when().get("/external-task")
            .then().statusCode(200).extract().jsonPath().getInt("[0].retries")).isZero();
        assertThat(engine().when().get("/process-instance/" + instance + "/variables")
            .then().statusCode(200).extract().jsonPath().getMap("$")).doesNotContainKeys("photoCheck", "photoCheckReason");
        assertThat(activities(instance)).containsExactly("Task_CheckPhotos");
    }

    @Test
    @Tag("llm")
    void fixturePhotoIsChecked() throws Exception {
        STACK.startOllama();
        byte[] photo = getClass().getResourceAsStream("/photo-check/broken-laptop.png").readAllBytes();
        String instance = claimAtPhotoCheck(
            "Ich habe mir den Laptop meines Nachbarn geliehen. Er ist mir vom Tisch gefallen, "
                + "und das Display ist zersplittert.",
            Map.of("laptop.png", photo), Map.of("laptop.png", "image/png"), null);

        // A 3B vision model on a CPU takes minutes for the first request.
        JsonPath variables = awaitReviewTask(instance, Duration.ofMinutes(15));
        assertThat(variables.getString("photoCheck.value")).isIn("yes", "unclear");
        assertThat(variables.getString("photoCheckReason.value")).isNotBlank()
            .doesNotContain("keine verwertbare Antwort").doesNotContain("Keine Begründung angegeben");
        assertThat(incidents(instance)).isEmpty();
    }

    private static void assertUnclearWithReasonAndNoIncident(String instance, String reasonPart) {
        JsonPath variables = awaitReviewTask(instance, Duration.ofSeconds(90));
        assertThat(variables.getString("photoCheck.value")).isEqualTo("unclear");
        assertThat(variables.getString("photoCheckReason.value")).contains(reasonPart);
        assertThat(incidents(instance)).isEmpty();
    }

    /** Waits until the photo check completed and the instance reached the case handler's task; returns the variables. */
    private static JsonPath awaitReviewTask(String instance, Duration timeout) {
        try {
            await().atMost(timeout).pollInterval(Duration.ofSeconds(1)).untilAsserted(() ->
                assertThat(activities(instance)).containsExactly("Task_ReviewClaim"));
        } catch (ConditionTimeoutException e) {
            throw new AssertionError("Instance " + instance + " did not reach Task_ReviewClaim; worker log:\n"
                + STACK.bashWorker.getLogs(), e);
        }
        return engine().when().get("/process-instance/" + instance + "/variables")
            .then().statusCode(200).extract().jsonPath();
    }

    private static List<String> activities(String instance) {
        return engine().when().get("/process-instance/" + instance + "/activity-instances")
            .then().statusCode(200).extract().jsonPath().getList("childActivityInstances.activityId");
    }

    private static String instanceId(String claimNumber) {
        List<String> ids = engine().queryParam("processInstanceBusinessKey", claimNumber)
            .when().get("/history/process-instance").then().statusCode(200).extract().jsonPath().getList("id");
        assertThat(ids).hasSize(1);
        return ids.get(0);
    }

    private static List<String> incidents(String instance) {
        return engine().queryParam("processInstanceId", instance).when().get("/incident")
            .then().statusCode(200).extract().jsonPath().getList("id");
    }

    /**
     * Reports a claim through the portal (with the given uploads), optionally stores one more image file directly in
     * the portal's database and moves the instance to {@code Task_CheckPhotos}; returns the instance id.
     */
    private static String claimAtPhotoCheck(String description, Map<String, byte[]> files, Map<String, String> types,
                                            byte[] storedImage) throws Exception {
        PortalBrowser browser = new PortalBrowser(STACK);
        assertThat(browser.login(STACK.portalUrl(), "pwagner", "capitol").status()).isEqualTo(200);
        PortalBrowser.Page form = browser.get(STACK.portalUrl() + "/claims/new");
        PortalBrowser.Page claim = browser.postMultipart(STACK.portalUrl() + "/claims",
            Map.of("_csrf", PortalBrowser.csrf(form), "policyNumber", "PHV-100001", "incidentDate", "2026-12-01",
                "claimDescription", description, "statedAmount", "1500"),
            files, types);
        assertThat(claim.status()).isEqualTo(200);
        Matcher number = Pattern.compile("/claims/(CLM-\\d{4}-\\d{6})").matcher(claim.url());
        assertThat(number.find()).as(claim.url()).isTrue();
        String claimNumber = number.group(1);

        if (storedImage != null) {
            insertDocument(claimNumber, "foto.jpg", "image/jpeg", storedImage);
        }

        String instance = instanceId(claimNumber);
        // What the skipped steps would have set: the user task's candidate group is an expression on it.
        engine().contentType(ContentType.JSON)
            .body("{\"modifications\": {\"responsibleGroup\": {\"value\": \"sb-sachschaden\", \"type\": \"String\"}}}")
            .when().post("/process-instance/" + instance + "/variables").then().statusCode(204);
        engine().contentType(ContentType.JSON).body("""
                {"instructions": [
                  {"type": "cancel", "activityId": "Task_LookupPolicy"},
                  {"type": "startBeforeActivity", "activityId": "Task_CheckPhotos"}]}
                """)
            .when().post("/process-instance/" + instance + "/modification").then().statusCode(204);
        return instance;
    }

    private static void insertDocument(String claimNumber, String fileName, String contentType, byte[] content)
        throws IOException, InterruptedException {
        String sql = "insert into portal.claim_document (claim_number, file_name, content_type, size, content) values ('"
            + claimNumber + "', '" + fileName + "', '" + contentType + "', " + content.length + ", decode('"
            + HexFormat.of().formatHex(content) + "', 'hex'))";
        var result = STACK.postgres.execInContainer("psql", "-U", "postgres", "-d", CapitolStack.DATABASE, "-c", sql);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
    }
}
