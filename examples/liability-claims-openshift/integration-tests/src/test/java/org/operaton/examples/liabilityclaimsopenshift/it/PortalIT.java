package org.operaton.examples.liabilityclaimsopenshift.it;

import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The portal container against the real PostgreSQL, Keycloak (OIDC login through the realm's form) and engine:
 * a claim reported through the UI starts {@code liability-claim} with the business key and the agreed variables,
 * a policyholder sees only their own claims, uploads are accepted only while documents are requested and then
 * correlate {@code documents-uploaded}, and the internal API answers only with the token.
 */
class PortalIT {

    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};

    static final CapitolStack STACK = new CapitolStack()
        .withEngineReplicas(1)
        .withEngineEnv("OLLAMA_BASE_URL", EngineIT.UNREACHABLE_OLLAMA)
        .withPortal();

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

    static RequestSpecification internal() {
        return given().baseUri(STACK.portalUrl());
    }

    /** Logs in as the policyholder and reports a claim with one photo; returns the claim number. */
    static String report(PortalBrowser browser, String policyNumber) throws Exception {
        return report(STACK, browser, policyNumber);
    }

    /** The same on any stack with a portal. */
    static String report(CapitolStack stack, PortalBrowser browser, String policyNumber) throws Exception {
        PortalBrowser.Page form = browser.get(stack.portalUrl() + "/claims/new");
        assertThat(form.status()).isEqualTo(200);
        PortalBrowser.Page claim = browser.postMultipart(stack.portalUrl() + "/claims",
            Map.of("_csrf", PortalBrowser.csrf(form), "policyNumber", policyNumber, "incidentDate", "2026-12-01",
                "claimDescription", "Mein Hund hat beim Spaziergang ein Fahrrad beschädigt.", "statedAmount", "1500"),
            Map.of("foto.png", PNG), Map.of("foto.png", "image/png"));
        assertThat(claim.status()).isEqualTo(200);
        Matcher number = Pattern.compile("/claims/(CLM-\\d{4}-\\d{6})").matcher(claim.url());
        assertThat(number.find()).as(claim.url()).isTrue();
        assertThat(claim.body()).contains("Ihre Schadenmeldung wurde übermittelt");
        return number.group(1);
    }

    static String instanceId(String claimNumber) {
        List<String> ids = engine().queryParam("processInstanceBusinessKey", claimNumber)
            .when().get("/history/process-instance").then().statusCode(200).extract().jsonPath().getList("id");
        assertThat(ids).hasSize(1);
        return ids.get(0);
    }

    @Test
    void reportedClaimStartsTheProcessWithBusinessKeyAndVariables() throws Exception {
        PortalBrowser browser = new PortalBrowser(STACK);
        PortalBrowser.Page afterLogin = browser.login(STACK.portalUrl(), "pwagner", "capitol");
        assertThat(afterLogin.status()).isEqualTo(200);
        assertThat(afterLogin.body()).contains("Meine Schäden").contains("Petra Wagner");

        String claim = report(browser, "PHV-100001");

        JsonPath instance = engine().when().get("/history/process-instance/" + instanceId(claim))
            .then().statusCode(200).extract().jsonPath();
        assertThat(instance.getString("businessKey")).isEqualTo(claim);
        assertThat(instance.getString("processDefinitionKey")).isEqualTo("liability-claim");

        JsonPath variables = engine().when().get("/process-instance/" + instanceId(claim) + "/variables")
            .then().statusCode(200).extract().jsonPath();
        assertThat(variables.getString("claimNumber.value")).isEqualTo(claim);
        assertThat(variables.getString("policyNumber.value")).isEqualTo("PHV-100001");
        assertThat(variables.getString("policyholderName.value")).isEqualTo("Petra Wagner");
        assertThat(variables.getString("policyholderEmail.value")).isEqualTo("pwagner@example.org");
        assertThat(variables.getString("incidentDate.value")).isEqualTo("2026-12-01");
        assertThat(variables.getString("incidentDate.type")).isEqualTo("String");
        assertThat(variables.getString("claimDescription.value")).contains("Fahrrad beschädigt");
        assertThat(variables.getString("statedAmount.type")).isEqualTo("Long");
        assertThat(variables.getLong("statedAmount.value")).isEqualTo(1500L);
        assertThat(variables.getString("portalClaimUrl.value")).isEqualTo(CapitolStack.PORTAL_BASE_URL + "/claims/" + claim);

        // The documents are not process variables, only in the portal: the internal API serves them to the workers.
        internal().header("X-Internal-Token", CapitolStack.PORTAL_TOKEN)
            .when().get("/internal/claims/" + claim + "/documents")
            .then().statusCode(200)
            .body("size()", org.hamcrest.Matchers.equalTo(1))
            .body("[0].fileName", org.hamcrest.Matchers.equalTo("foto.png"))
            .body("[0].contentType", org.hamcrest.Matchers.equalTo("image/png"));

        // The status page is derived from the engine's history: the instance waits for the policy lookup.
        PortalBrowser.Page status = browser.get(STACK.portalUrl() + "/claims/" + claim);
        assertThat(status.status()).isEqualTo(200);
        assertThat(status.body()).contains("Wir prüfen Ihre Police.").doesNotContain("Hochladen");
    }

    @Test
    void policyholderSeesOnlyOwnClaims() throws Exception {
        PortalBrowser wagner = new PortalBrowser(STACK);
        wagner.login(STACK.portalUrl(), "pwagner", "capitol");
        String claim = report(wagner, "PHV-100001");

        PortalBrowser koenig = new PortalBrowser(STACK);
        PortalBrowser.Page list = koenig.login(STACK.portalUrl(), "mkoenig", "capitol");
        assertThat(list.body()).doesNotContain(claim);
        assertThat(koenig.get(STACK.portalUrl() + "/claims/" + claim).status()).isEqualTo(404);
    }

    @Test
    void staffCannotUseThePortal() throws Exception {
        PortalBrowser handler = new PortalBrowser(STACK);
        PortalBrowser.Page page = handler.login(STACK.portalUrl(), "bheisterkamp", "capitol");
        assertThat(page.status()).isEqualTo(403);
        assertThat(page.body()).contains("Kein Zugriff");
    }

    @Test
    void uploadIsAcceptedOnlyWhileDocumentsAreRequestedAndCorrelatesTheMessage() throws Exception {
        PortalBrowser browser = new PortalBrowser(STACK);
        browser.login(STACK.portalUrl(), "pwagner", "capitol");
        String claim = report(browser, "PHV-100001");
        String instance = instanceId(claim);
        String claimUrl = STACK.portalUrl() + "/claims/" + claim;

        // Nothing was requested yet: refused, nothing stored.
        PortalBrowser.Page refused = browser.postMultipart(claimUrl + "/documents",
            Map.of("_csrf", PortalBrowser.csrf(browser.get(STACK.portalUrl() + "/claims/new"))),
            Map.of("zusatz.png", PNG), Map.of("zusatz.png", "image/png"));
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).contains("keine Unterlagen angefordert");

        // The case handler requested documents: the instance waits for "documents-uploaded".
        engine().contentType(ContentType.JSON).body("""
                {"instructions": [
                  {"type": "cancel", "activityId": "Task_LookupPolicy"},
                  {"type": "startBeforeActivity", "activityId": "Gateway_WaitDocuments"}]}
                """)
            .when().post("/process-instance/" + instance + "/modification").then().statusCode(204);

        PortalBrowser.Page waiting = browser.get(claimUrl);
        assertThat(waiting.body()).contains("Wir warten auf Ihre Unterlagen").contains("Hochladen");

        // A refused file changes nothing; a good one is stored and the process continues with the photo check.
        PortalBrowser.Page exe = browser.postMultipart(claimUrl + "/documents",
            Map.of("_csrf", PortalBrowser.csrf(waiting)),
            Map.of("setup.exe", new byte[] {'M', 'Z', 0, 0}), Map.of("setup.exe", "application/x-msdownload"));
        assertThat(exe.status()).isEqualTo(400);
        assertThat(exe.body()).contains("Dateityp nicht erlaubt");
        assertThat(instanceActivities(instance)).contains("Gateway_WaitDocuments");

        PortalBrowser.Page accepted = browser.postMultipart(claimUrl + "/documents",
            Map.of("_csrf", PortalBrowser.csrf(waiting)),
            Map.of("zusatz.png", PNG), Map.of("zusatz.png", "image/png"));
        assertThat(accepted.status()).isEqualTo(200);
        assertThat(accepted.body()).contains("Unterlagen sind bei uns eingegangen").contains("zusatz.png");
        assertThat(instanceActivities(instance)).containsExactly("Task_CheckPhotos");
        assertThat(browser.get(claimUrl).body()).contains("Ein Sachbearbeiter prüft Ihren Schaden.").doesNotContain("Hochladen");
    }

    @Test
    void internalApiAnswersOnlyWithTheToken() {
        internal().when().get("/internal/policies/PHV-100003").then().statusCode(401);
        internal().header("X-Internal-Token", "wrong").when().get("/internal/policies/PHV-100003").then().statusCode(401);
        internal().header("X-Internal-Token", CapitolStack.PORTAL_TOKEN).when().get("/internal/policies/PHV-100003")
            .then().statusCode(200).body("active", org.hamcrest.Matchers.equalTo(false));
    }

    /** The ids of the activities the instance currently waits in. */
    static List<String> instanceActivities(String instance) {
        return engine().when().get("/process-instance/" + instance + "/activity-instances")
            .then().statusCode(200).extract().jsonPath().getList("childActivityInstances.activityId");
    }
}
