package org.operaton.examples.liabilityclaimsopenshift.it;

import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.operaton.examples.liabilityclaimsopenshift.it.ClaimSupport.*;

/**
 * The portal container against the real PostgreSQL, Keycloak (OIDC login through the realm's form) and engine:
 * a claim reported through the UI starts {@code liability-claim} with the business key and the agreed variables,
 * a policyholder sees only their own claims, staff read any claim and download its documents but neither report nor
 * upload, uploads are accepted only while documents are requested and then correlate {@code documents-uploaded}, and
 * the internal API answers only with the token.
 */
class PortalIT {

    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};

    /**
     * Keycloak runs with the hostname setup of OpenShift (external issuer, internal back channel), so every login here
     * also proves that the portal works with it: discovery and token exchange on {@code keycloak:8080}, browser login
     * on the external frontend, ID tokens with the external issuer.
     */
    static final CapitolStack STACK = new CapitolStack()
        .withEngineReplicas(1)
        .withEngineEnv("OLLAMA_BASE_URL", EngineIT.UNREACHABLE_OLLAMA)
        .withKeycloakFrontend(CapitolStack.OPENSHIFT_KEYCLOAK_FRONTEND)
        .withPortal();

    @BeforeAll
    static void startStack() {
        STACK.start();
    }

    @AfterAll
    static void stopStack() {
        STACK.close();
    }

    /** Logs in as the policyholder and reports a claim with one photo; returns the claim number. */
    static String report(PortalBrowser browser, String policyNumber) throws Exception {
        return report(STACK, browser, policyNumber);
    }

    /** The same on any stack with a portal. */
    static String report(CapitolStack stack, PortalBrowser browser, String policyNumber) throws Exception {
        return ClaimSupport.report(stack, browser, policyNumber, Map.of("foto.png", PNG), Map.of("foto.png", "image/png"));
    }

    @Test
    void reportedClaimStartsTheProcessWithBusinessKeyAndVariables() throws Exception {
        PortalBrowser browser = new PortalBrowser(STACK);
        PortalBrowser.Page afterLogin = browser.login(STACK.portalUrl(), "pwagner", PASSWORD);
        assertThat(afterLogin.status()).isEqualTo(200);
        assertThat(afterLogin.body()).contains("Meine Schäden").contains("Petra Wagner");

        String claim = report(browser, "PHV-100001");

        JsonPath instance = demo(STACK).when().get("/history/process-instance/" + instanceId(STACK, claim))
            .then().statusCode(200).extract().jsonPath();
        assertThat(instance.getString("businessKey")).isEqualTo(claim);
        assertThat(instance.getString("processDefinitionKey")).isEqualTo("liability-claim");

        JsonPath variables = demo(STACK).when().get("/process-instance/" + instanceId(STACK, claim) + "/variables")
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
        portal(STACK).header("X-Internal-Token", CapitolStack.PORTAL_TOKEN)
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
        wagner.login(STACK.portalUrl(), "pwagner", PASSWORD);
        String claim = report(wagner, "PHV-100001");

        PortalBrowser koenig = new PortalBrowser(STACK);
        PortalBrowser.Page list = koenig.login(STACK.portalUrl(), "mkoenig", PASSWORD);
        assertThat(list.body()).doesNotContain(claim);
        assertThat(koenig.get(STACK.portalUrl() + "/claims/" + claim).status()).isEqualTo(404);
    }

    @Test
    void loginAndLogoutRunThroughKeycloaksExternalFrontend() throws Exception {
        String loginPage = CapitolStack.OPENSHIFT_KEYCLOAK_FRONTEND + "/realms/capitol/protocol/openid-connect/auth?";
        PortalBrowser browser = new PortalBrowser(STACK);
        assertThat(browser.get(STACK.portalUrl() + "/claims").url()).startsWith(loginPage);
        PortalBrowser.Page claims = browser.login(STACK.portalUrl(), "pwagner", PASSWORD);
        assertThat(claims.status()).isEqualTo(200);
        assertThat(claims.body()).contains("Meine Schäden");

        browser.postForm(STACK.portalUrl() + "/logout", Map.of("_csrf", PortalBrowser.csrf(claims)));
        // The logout ended the Keycloak session too (end-session endpoint on the frontend): no silent login again.
        assertThat(browser.get(STACK.portalUrl() + "/claims").url()).startsWith(loginPage);
    }

    /**
     * The review form's link "Unterlagen im Kundenportal" (process variable {@code portalClaimUrl}, also the link in the
     * mails): the case handler reads it from the engine, opens it, logs in and downloads the policyholder's photo.
     */
    @Test
    void caseHandlerDownloadsTheDocumentOfAPolicyholdersClaim() throws Exception {
        PortalBrowser wagner = new PortalBrowser(STACK);
        wagner.login(STACK.portalUrl(), "pwagner", PASSWORD);
        String claim = report(wagner, "PHV-100001");
        String link = engine(STACK, "bheisterkamp").when()
            .get("/process-instance/" + instanceId(STACK, claim) + "/variables/portalClaimUrl")
            .then().statusCode(200).extract().path("value");

        PortalBrowser heisterkamp = new PortalBrowser(STACK);
        PortalBrowser.Page page = heisterkamp.loginAt(link, "bheisterkamp", PASSWORD);
        assertThat(page.status()).isEqualTo(200);
        assertThat(page.url()).startsWith(link);
        assertThat(page.body()).contains(claim).contains("foto.png").contains("Fahrrad beschädigt")
            .doesNotContain("Zurück zur Übersicht");
        Matcher href = Pattern.compile("href=\"(/claims/" + claim + "/documents/\\d+)\"").matcher(page.body());
        assertThat(href.find()).as("document link in %s", page.body()).isTrue();

        PortalBrowser.Download download = heisterkamp.download(CapitolStack.PORTAL_BASE_URL + href.group(1));
        assertThat(download.status()).isEqualTo(200);
        assertThat(download.body()).isEqualTo(PNG);
        assertThat(download.contentType()).isEqualTo("image/png");
        assertThat(download.contentDisposition()).startsWith("attachment;").contains("foto.png");
        // The policyholder downloads it the same way; another policyholder does not get it.
        assertThat(wagner.download(CapitolStack.PORTAL_BASE_URL + href.group(1)).body()).isEqualTo(PNG);
        PortalBrowser koenig = new PortalBrowser(STACK);
        koenig.login(STACK.portalUrl(), "mkoenig", PASSWORD);
        assertThat(koenig.download(CapitolStack.PORTAL_BASE_URL + href.group(1)).status()).isEqualTo(404);
    }

    @Test
    void staffCanReadAndDownloadButNotUploadOrReport() throws Exception {
        PortalBrowser wagner = new PortalBrowser(STACK);
        wagner.login(STACK.portalUrl(), "pwagner", PASSWORD);
        String claim = report(wagner, "PHV-100001");
        String claimUrl = STACK.portalUrl() + "/claims/" + claim;
        // Waiting for documents, so that an upload of the policyholder would be accepted now.
        demo(STACK).contentType(ContentType.JSON).body("""
                {"instructions": [
                  {"type": "cancel", "activityId": "Task_LookupPolicy"},
                  {"type": "startBeforeActivity", "activityId": "Gateway_WaitDocuments"}]}
                """)
            .when().post("/process-instance/" + instanceId(STACK, claim) + "/modification").then().statusCode(204);

        PortalBrowser stromberg = new PortalBrowser(STACK);
        // The portal's own pages (overview, new claim) stay closed to staff.
        PortalBrowser.Page overview = stromberg.login(STACK.portalUrl(), "bstromberg", PASSWORD);
        assertThat(overview.status()).isEqualTo(403);
        assertThat(overview.body()).contains("Kein Zugriff");
        assertThat(stromberg.get(STACK.portalUrl() + "/claims/new").status()).isEqualTo(403);

        PortalBrowser.Page page = stromberg.get(claimUrl);
        assertThat(page.status()).isEqualTo(200);
        assertThat(page.body()).contains("Wir warten auf Ihre Unterlagen").doesNotContain("Hochladen");
        String csrf = PortalBrowser.csrf(page);
        PortalBrowser.Page upload = stromberg.postMultipart(claimUrl + "/documents", Map.of("_csrf", csrf),
            Map.of("zusatz.png", PNG), Map.of("zusatz.png", "image/png"));
        assertThat(upload.status()).isEqualTo(403);
        PortalBrowser.Page reported = stromberg.postMultipart(STACK.portalUrl() + "/claims",
            Map.of("_csrf", csrf, "policyNumber", "PHV-100001", "incidentDate", "2026-12-01",
                "claimDescription", "Test", "statedAmount", "100"), Map.of(), Map.of());
        assertThat(reported.status()).isEqualTo(403);

        // Nothing happened: one document, the instance still waits.
        portal(STACK).header("X-Internal-Token", CapitolStack.PORTAL_TOKEN)
            .when().get("/internal/claims/" + claim + "/documents")
            .then().statusCode(200).body("size()", org.hamcrest.Matchers.equalTo(1));
        assertThat(activities(STACK, instanceId(STACK, claim))).contains("Gateway_WaitDocuments");
    }

    /**
     * Beyond the container's hard limit (20 MB per file) the request fails before any controller (Spring answers 413);
     * the error page still tells the policyholder in German what happened.
     */
    @Test
    void uploadBeyondTheHardLimitGetsTheGermanMessage() throws Exception {
        PortalBrowser browser = new PortalBrowser(STACK);
        browser.login(STACK.portalUrl(), "pwagner", PASSWORD);
        PortalBrowser.Page form = browser.get(STACK.portalUrl() + "/claims/new");
        byte[] huge = new byte[21 * 1024 * 1024];
        System.arraycopy(PNG, 0, huge, 0, PNG.length);
        PortalBrowser.Page refused = browser.postMultipart(STACK.portalUrl() + "/claims",
            Map.of("_csrf", PortalBrowser.csrf(form), "policyNumber", "PHV-100001", "incidentDate", "2026-12-01",
                "claimDescription", "Zu großes Foto", "statedAmount", "100"),
            Map.of("riesig.png", huge), Map.of("riesig.png", "image/png"));
        assertThat(refused.status()).isEqualTo(413);
        assertThat(refused.body()).contains("zu groß").contains("10 MB");
    }

    @Test
    void uploadIsAcceptedOnlyWhileDocumentsAreRequestedAndCorrelatesTheMessage() throws Exception {
        PortalBrowser browser = new PortalBrowser(STACK);
        browser.login(STACK.portalUrl(), "pwagner", PASSWORD);
        String claim = report(browser, "PHV-100001");
        String instance = instanceId(STACK, claim);
        String claimUrl = STACK.portalUrl() + "/claims/" + claim;

        // Nothing was requested yet: refused, nothing stored.
        PortalBrowser.Page refused = browser.postMultipart(claimUrl + "/documents",
            Map.of("_csrf", PortalBrowser.csrf(browser.get(STACK.portalUrl() + "/claims/new"))),
            Map.of("zusatz.png", PNG), Map.of("zusatz.png", "image/png"));
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).contains("keine Unterlagen angefordert");

        // The case handler requested documents: the instance waits for "documents-uploaded".
        demo(STACK).contentType(ContentType.JSON).body("""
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
        assertThat(activities(STACK, instance)).contains("Gateway_WaitDocuments");

        PortalBrowser.Page accepted = browser.postMultipart(claimUrl + "/documents",
            Map.of("_csrf", PortalBrowser.csrf(waiting)),
            Map.of("zusatz.png", PNG), Map.of("zusatz.png", "image/png"));
        assertThat(accepted.status()).isEqualTo(200);
        assertThat(accepted.body()).contains("Unterlagen sind bei uns eingegangen").contains("zusatz.png");
        assertThat(activities(STACK, instance)).containsExactly("Task_CheckPhotos");
        assertThat(browser.get(claimUrl).body()).contains("Ein Sachbearbeiter prüft Ihren Schaden.").doesNotContain("Hochladen");
    }

    @Test
    void internalApiAnswersOnlyWithTheToken() {
        portal(STACK).when().get("/internal/policies/PHV-100003").then().statusCode(401);
        portal(STACK).header("X-Internal-Token", "wrong").when().get("/internal/policies/PHV-100003").then().statusCode(401);
        portal(STACK).header("X-Internal-Token", CapitolStack.PORTAL_TOKEN).when().get("/internal/policies/PHV-100003")
            .then().statusCode(200).body("active", org.hamcrest.Matchers.equalTo(false));
    }
}
