package org.operaton.examples.liabilityclaimsopenshift.it;

import io.restassured.http.ContentType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.operaton.examples.liabilityclaimsopenshift.it.ClaimSupport.Mail;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.operaton.examples.liabilityclaimsopenshift.it.ClaimSupport.*;

/**
 * Every path of {@code liability-claim} through the whole stack except the LLM: claims are reported in the portal
 * (real claim rows and documents), the policy lookup, mails, payment and photo check run in the Java and Bash worker
 * containers, and the case handlers work their tasks through the engine REST API with their own credentials.
 *
 * <p>Without Ollama the classification fails and the instance stops with an incident at {@code Task_ClassifyClaim}
 * (pinned in {@link EngineIT}). {@link #classifyByHand} then does what the model would have done: it moves the
 * instance past the classification with the classification variables of the path. Claims are reported without a photo:
 * the photo check of a valid image needs the vision model ({@code PhotoCheckIT}, {@code llm}), without an image it
 * answers {@code unclear}, which is what the case handler sees here.
 */
class ClaimPathsIT {

    static final CapitolStack STACK = new CapitolStack()
        .withEngineReplicas(1)
        .withEngineEnv("OLLAMA_BASE_URL", EngineIT.UNREACHABLE_OLLAMA)
        .withJavaWorker()
        .withBashWorker();

    static final String SETTLED_TEXT = "Ihr Schaden wurde reguliert.";
    static final String REJECTED_TEXT = "Ihre Schadenmeldung wurde abgelehnt.";

    @BeforeAll
    static void startStack() {
        STACK.start();
    }

    @AfterAll
    static void stopStack() {
        STACK.close();
    }

    /** A policyholder with a logged-in portal session, and the claim they reported (no uploads). */
    record Claim(PortalBrowser browser, String number, String instance, String email) {
        String url() {
            return STACK.portalUrl() + "/claims/" + number;
        }

        /** The status the policyholder is shown. */
        String status() throws Exception {
            PortalBrowser.Page page = browser.get(url());
            assertThat(page.status()).isEqualTo(200);
            return page.body();
        }
    }

    private static Claim report(String user, String policy, String email) throws Exception {
        PortalBrowser browser = new PortalBrowser(STACK);
        assertThat(browser.login(STACK.portalUrl(), user, PASSWORD).status()).isEqualTo(200);
        String number = ClaimSupport.report(STACK, browser, policy, Map.of(), Map.of());
        return new Claim(browser, number, instanceId(STACK, number), email);
    }

    /**
     * The classification stops with an incident (no model); the instance is moved to the coverage decision with the
     * variables the model would have returned. Afterwards the incident is gone.
     */
    private static void classifyByHand(Claim claim, String claimType, String coverage, String reasoning) {
        await().atMost(Duration.ofMinutes(3)).pollInterval(Duration.ofSeconds(2)).untilAsserted(() ->
            assertThat(incidentActivities(STACK, claim.instance())).containsExactly("Task_ClassifyClaim"));
        demo(STACK).contentType(ContentType.JSON).body(Map.of("instructions", List.of(
                Map.of("type", "cancel", "activityId", "Task_ClassifyClaim"),
                Map.of("type", "startBeforeActivity", "activityId", "Gateway_Coverage", "variables", Map.of(
                    "claimType", Map.of("value", claimType, "type", "String"),
                    "coverage", Map.of("value", coverage, "type", "String"),
                    "coverageReasoning", Map.of("value", reasoning, "type", "String"))))))
            .when().post("/process-instance/" + claim.instance() + "/modification").then().statusCode(204);
        assertThat(incidentActivities(STACK, claim.instance())).as("incidents after the modification").isEmpty();
    }

    /** Waits for the review task as {@code handler} and checks what the photo check (no photo) left for them. */
    private static String awaitReview(Claim claim, String handler) {
        String task = awaitTask(STACK, handler, claim.instance(), "Task_ReviewClaim");
        Map<String, Object> form = engine(STACK, handler).when().get("/task/" + task + "/form-variables")
            .then().statusCode(200).extract().jsonPath().getMap("$");
        assertThat(value(form, "photoCheck")).isEqualTo("unclear");
        assertThat(value(form, "claimNumber")).isEqualTo(claim.number());
        return task;
    }

    @SuppressWarnings("unchecked")
    private static Object value(Map<String, Object> variables, String name) {
        assertThat(variables).containsKey(name);
        return ((Map<String, Object>) variables.get(name)).get("value");
    }

    private static Mail singleMail(Claim claim, String subjectPart) {
        List<Mail> mails = mails(STACK, claim.email(), claim.number());
        assertThat(mails).as("mails to %s about %s", claim.email(), claim.number()).hasSize(1);
        assertThat(mails.get(0).subject()).contains(subjectPart);
        return mails.get(0);
    }

    @Test
    void guaranteedBelowThresholdIsSettled() throws Exception {
        Claim claim = report("pwagner", "PHV-100001", "pwagner@example.org");
        classifyByHand(claim, "third_party_property", "guaranteed", "Sachschaden an fremdem Eigentum.");

        String task = awaitReview(claim, "bheisterkamp");
        // The policy lookup put the policy's limits into the review form (whole euros, seeded for PHV-100001).
        Map<String, Object> form = engine(STACK, "bheisterkamp").when().get("/task/" + task + "/form-variables")
            .then().statusCode(200).extract().jsonPath().getMap("$");
        assertThat(((Number) value(form, "policyCoverageSum")).longValue()).isEqualTo(10_000_000L);
        assertThat(((Number) value(form, "policyDeductible")).longValue()).isEqualTo(150L);
        // The DMN routed the claim to the case handlers of property damage.
        assertThat(demo(STACK).when().get("/process-instance/" + claim.instance() + "/variables/responsibleGroup")
            .then().statusCode(200).extract().jsonPath().getString("value")).isEqualTo("sb-sachschaden");
        claimAndSubmit(STACK, "bheisterkamp", task, Map.of("reviewDecision", "settle", "settledAmount", 850));

        awaitEnd(STACK, claim.instance(), "EndEvent_Settled");
        assertThat(visited(STACK, claim.instance())).doesNotContain("Task_ApproveLargeClaim", "Task_SendRejectionMail");
        assertThat(payments(STACK, claim.number())).isEqualTo("1:850");
        Mail mail = singleMail(claim, "Regulierung");
        assertThat(mailText(STACK, mail)).contains("Sehr geehrte/r Petra Wagner").contains("Der Betrag von 850 EUR")
            .doesNotContain("null");
        assertThat(claim.status()).contains(SETTLED_TEXT).doesNotContain(REJECTED_TEXT);
    }

    @Test
    void notCoveredIsRejected() throws Exception {
        Claim claim = report("mkoenig", "PHV-100002", "mkoenig@example.org");
        String reasoning = "Schäden am eigenen Eigentum sind nicht versichert.";
        classifyByHand(claim, "other", "not_covered", reasoning);

        awaitEnd(STACK, claim.instance(), "EndEvent_Rejected");
        assertThat(visited(STACK, claim.instance())).doesNotContain("Task_ReviewClaim", "Task_CheckPhotos");
        assertThat(demo(STACK).queryParam("processInstanceId", claim.instance()).when().get("/task")
            .then().statusCode(200).extract().jsonPath().getList("$")).isEmpty();
        Mail mail = singleMail(claim, "Ablehnung");
        assertThat(mailText(STACK, mail)).contains("Sehr geehrte/r Michael König").contains("Grund: " + reasoning);
        assertThat(payments(STACK, claim.number())).isEqualTo("0:-1");
        assertThat(claim.status()).contains(REJECTED_TEXT).doesNotContain(SETTLED_TEXT);
    }

    @Test
    void largeClaimNeedsStromberg() throws Exception {
        Claim claim = report("pwagner", "PHV-100001", "pwagner@example.org");
        classifyByHand(claim, "third_party_property", "guaranteed", "Sachschaden an fremdem Eigentum.");

        claimAndSubmit(STACK, "bheisterkamp", awaitReview(claim, "bheisterkamp"),
            Map.of("reviewDecision", "settle", "settledAmount", 15000));
        // At the threshold the department head decides; nothing is paid yet.
        String approval = awaitTask(STACK, "bstromberg", claim.instance(), "Task_ApproveLargeClaim");
        assertThat(payments(STACK, claim.number())).isEqualTo("0:-1");

        claimAndSubmit(STACK, "bstromberg", approval,
            Map.of("approvalDecision", "send-back", "approvalComment", "Bitte die Belege des Geschädigten prüfen."));

        // Back with the case handler, who sees the comment; their earlier decision is cleared.
        String review = awaitTask(STACK, "bheisterkamp", claim.instance(), "Task_ReviewClaim");
        Map<String, Object> form = engine(STACK, "bheisterkamp").when().get("/task/" + review + "/form-variables")
            .then().statusCode(200).extract().jsonPath().getMap("$");
        assertThat(value(form, "approvalComment")).isEqualTo("Bitte die Belege des Geschädigten prüfen.");
        assertThat(demo(STACK).when().get("/process-instance/" + claim.instance() + "/variables")
            .then().statusCode(200).extract().jsonPath().getMap("$")).doesNotContainKeys("reviewDecision", "settledAmount");

        claimAndSubmit(STACK, "bheisterkamp", review, Map.of("reviewDecision", "settle", "settledAmount", 15000));
        // The second approval starts without the first decision: nothing would route without Stromberg deciding again.
        String secondApproval = awaitTask(STACK, "bstromberg", claim.instance(), "Task_ApproveLargeClaim");
        assertThat(demo(STACK).when().get("/process-instance/" + claim.instance() + "/variables")
            .then().statusCode(200).extract().jsonPath().getMap("$")).doesNotContainKey("approvalDecision");
        claimAndSubmit(STACK, "bstromberg", secondApproval, Map.of("approvalDecision", "approve"));

        awaitEnd(STACK, claim.instance(), "EndEvent_Settled");
        assertThat(visited(STACK, claim.instance()).stream().filter("Task_ApproveLargeClaim"::equals)).hasSize(2);
        assertThat(payments(STACK, claim.number())).isEqualTo("1:15000");
        assertThat(mailText(STACK, singleMail(claim, "Regulierung"))).contains("Der Betrag von 15.000 EUR");
        assertThat(claim.status()).contains(SETTLED_TEXT);
    }

    @Test
    void documentRequestWaitsForUpload() throws Exception {
        Claim claim = report("pwagner", "PHV-100001", "pwagner@example.org");
        classifyByHand(claim, "third_party_property", "maybe", "Der Sachverhalt ist unklar.");

        claimAndSubmit(STACK, "bheisterkamp", awaitReview(claim, "bheisterkamp"),
            Map.of("reviewDecision", "request-documents", "documentRequestText", "Bitte senden Sie die Reparaturrechnung."));

        awaitActivity(STACK, claim.instance(), "Gateway_WaitDocuments");
        Mail request = singleMail(claim, "weitere Unterlagen");
        assertThat(mailText(STACK, request)).contains("Bitte senden Sie die Reparaturrechnung.")
            .contains(CapitolStack.PORTAL_BASE_URL + "/claims/" + claim.number());
        String waiting = claim.status();
        assertThat(waiting).contains("Wir warten auf Ihre Unterlagen").contains("Hochladen");

        // The invoice goes in through the portal: the upload correlates "documents-uploaded", the photo check runs
        // again (a PDF is no photo: unclear) and the case handler gets the claim back.
        byte[] invoice = "%PDF-1.4\n1 0 obj\n<< >>\nendobj\ntrailer\n<< >>\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
        PortalBrowser.Page accepted = claim.browser().postMultipart(claim.url() + "/documents",
            Map.of("_csrf", PortalBrowser.csrf(claim.browser().get(claim.url()))),
            Map.of("rechnung.pdf", invoice), Map.of("rechnung.pdf", "application/pdf"));
        assertThat(accepted.status()).isEqualTo(200);
        assertThat(accepted.body()).contains("Unterlagen sind bei uns eingegangen").contains("rechnung.pdf");

        awaitReview(claim, "bheisterkamp");
        assertThat(visited(STACK, claim.instance()).stream().filter("Task_CheckPhotos"::equals)).hasSize(2);
        assertThat(visited(STACK, claim.instance()).stream().filter("Task_ReviewClaim"::equals)).hasSize(2);
        assertThat(incidentActivities(STACK, claim.instance())).isEmpty();
        assertThat(mails(STACK, claim.email(), claim.number())).as("no second mail").hasSize(1);
        assertThat(claim.status()).contains("Ein Sachbearbeiter prüft Ihren Schaden.").doesNotContain("Hochladen");
    }

    @Test
    void questionToTheDepartmentHeadComesBackWithTheAnswer() throws Exception {
        Claim claim = report("pwagner", "PHV-100001", "pwagner@example.org");
        classifyByHand(claim, "third_party_property", "maybe", "Der Sachverhalt ist unklar.");

        String question = "Fällt ein geliehenes Fahrrad unter fremdes Eigentum?";
        claimAndSubmit(STACK, "bheisterkamp", awaitReview(claim, "bheisterkamp"),
            Map.of("reviewDecision", "ask-department-head", "questionText", question));

        // Stromberg sees the question (the case handler does not get the task) and answers it.
        String answerTask = awaitTask(STACK, "bstromberg", claim.instance(), "Task_AnswerQuestion");
        assertThat(engine(STACK, "bheisterkamp").queryParam("processInstanceId", claim.instance())
            .queryParam("taskDefinitionKey", "Task_AnswerQuestion").when().get("/task").then().statusCode(200)
            .extract().jsonPath().getList("$")).isEmpty();
        Map<String, Object> questionForm = engine(STACK, "bstromberg").when().get("/task/" + answerTask + "/form-variables")
            .then().statusCode(200).extract().jsonPath().getMap("$");
        assertThat(value(questionForm, "questionText")).isEqualTo(question);
        String answer = "Ja, geliehene Sachen sind fremdes Eigentum und gedeckt.";
        claimAndSubmit(STACK, "bstromberg", answerTask, Map.of("departmentHeadAnswer", answer));

        // Back with the case handler, who reads the answer in the review form and decides.
        String review = awaitReview(claim, "bheisterkamp");
        Map<String, Object> reviewForm = engine(STACK, "bheisterkamp").when().get("/task/" + review + "/form-variables")
            .then().statusCode(200).extract().jsonPath().getMap("$");
        assertThat(value(reviewForm, "departmentHeadAnswer")).isEqualTo(answer);
        assertThat(visited(STACK, claim.instance()).stream().filter("Task_ReviewClaim"::equals)).hasSize(2);
        claimAndSubmit(STACK, "bheisterkamp", review, Map.of("reviewDecision", "settle", "settledAmount", 400));

        awaitEnd(STACK, claim.instance(), "EndEvent_Settled");
        assertThat(visited(STACK, claim.instance())).containsOnlyOnce("Task_AnswerQuestion");
        assertThat(payments(STACK, claim.number())).isEqualTo("1:400");
    }

    /**
     * Neither 14-day timer is waited for: each is executed as {@code demo} through the job API, which runs the job as
     * the job executor would once it is due.
     */
    @Test
    void documentRequestWithoutUploadRemindsOnceThenReturnsToReview() throws Exception {
        Claim claim = report("pwagner", "PHV-100001", "pwagner@example.org");
        classifyByHand(claim, "third_party_property", "maybe", "Der Sachverhalt ist unklar.");
        claimAndSubmit(STACK, "bheisterkamp", awaitReview(claim, "bheisterkamp"),
            Map.of("reviewDecision", "request-documents", "documentRequestText", "Bitte senden Sie Fotos vom Schaden."));
        awaitActivity(STACK, claim.instance(), "Gateway_WaitDocuments");
        singleMail(claim, "weitere Unterlagen");

        // First timeout: one reminder mail, the instance keeps waiting for the upload.
        executeTimer(claim, "Event_FirstTimeout");
        awaitActivity(STACK, claim.instance(), "Gateway_WaitAfterReminder");
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() ->
            assertThat(mails(STACK, claim.email(), claim.number())).hasSize(2));
        List<Mail> reminders = mails(STACK, claim.email(), "Erinnerung zu Ihrer Schadenmeldung " + claim.number());
        assertThat(reminders).hasSize(1);
        assertThat(mailText(STACK, reminders.get(0))).contains("Sehr geehrte/r Petra Wagner")
            .contains(CapitolStack.PORTAL_BASE_URL + "/claims/" + claim.number()).doesNotContain("null");
        assertThat(claim.status()).contains("Wir warten auf Ihre Unterlagen").contains("Hochladen");

        // Second timeout: no second reminder, the case handler decides without the documents.
        executeTimer(claim, "Event_SecondTimeout");
        String review = awaitReview(claim, "bheisterkamp");
        assertThat(visited(STACK, claim.instance())).containsOnlyOnce("Task_SendReminder").containsOnlyOnce("Task_CheckPhotos")
            .doesNotContain("Event_DocumentsUploaded", "Event_DocumentsUploadedAfterReminder");
        assertThat(mails(STACK, claim.email(), claim.number())).hasSize(2);
        assertThat(incidentActivities(STACK, claim.instance())).isEmpty();

        claimAndSubmit(STACK, "bheisterkamp", review,
            Map.of("reviewDecision", "reject", "rejectionReason", "Die angeforderten Unterlagen sind nicht eingegangen."));
        awaitEnd(STACK, claim.instance(), "EndEvent_Rejected");
        assertThat(mails(STACK, claim.email(), claim.number())).hasSize(3);
    }

    /** Executes the one timer job of the instance, which must belong to {@code activityId}. */
    private static void executeTimer(Claim claim, String activityId) {
        List<Map<String, Object>> timers = demo(STACK).queryParam("processInstanceId", claim.instance())
            .queryParam("timers", true).when().get("/job").then().statusCode(200).extract().jsonPath().getList("$");
        assertThat(timers).as("timer jobs of %s", claim.instance()).hasSize(1);
        String job = (String) timers.get(0).get("id");
        assertThat(demo(STACK).when().get("/job-definition/" + timers.get(0).get("jobDefinitionId"))
            .then().statusCode(200).extract().jsonPath().getString("activityId")).isEqualTo(activityId);
        demo(STACK).when().post("/job/" + job + "/execute").then().statusCode(204);
    }

    @Test
    void inactivePolicyIsRejected() throws Exception {
        Claim claim = report("sbecker", "PHV-100003", "sbecker@example.org");

        // From the real start event: no classification, no model, no case handler.
        awaitEnd(STACK, claim.instance(), "EndEvent_Rejected");
        assertThat(visited(STACK, claim.instance())).doesNotContain("Task_ClassifyClaim", "Task_ReviewClaim");
        assertThat(incidentActivities(STACK, claim.instance())).isEmpty();
        Mail mail = singleMail(claim, "Ablehnung");
        assertThat(mailText(STACK, mail)).contains("Grund: Es besteht keine aktive Privathaftpflichtpolice.");
        assertThat(payments(STACK, claim.number())).isEqualTo("0:-1");
        assertThat(claim.status()).contains(REJECTED_TEXT);
    }

    @Test
    void settleWithoutAmountReturnsToReview() throws Exception {
        Claim claim = report("pwagner", "PHV-100001", "pwagner@example.org");
        classifyByHand(claim, "third_party_property", "guaranteed", "Sachschaden an fremdem Eigentum.");

        String first = awaitReview(claim, "bheisterkamp");
        claimAndSubmit(STACK, "bheisterkamp", first, Map.of("reviewDecision", "settle"));

        // The guard on the decision gateway sends the incomplete decision back: a new task, no incident, no payment.
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() ->
            assertThat(engine(STACK, "bheisterkamp").queryParam("processInstanceId", claim.instance())
                .queryParam("taskDefinitionKey", "Task_ReviewClaim").when().get("/task").then().statusCode(200)
                .extract().jsonPath().getList("id", String.class)).hasSize(1).doesNotContain(first));
        assertThat(visited(STACK, claim.instance())).contains("Gateway_Decision");
        assertThat(visited(STACK, claim.instance()).stream().filter("Task_ReviewClaim"::equals)).hasSize(2);
        assertThat(incidentActivities(STACK, claim.instance())).isEmpty();
        assertThat(payments(STACK, claim.number())).isEqualTo("0:-1");
        assertThat(mails(STACK, claim.email(), claim.number())).isEmpty();
    }
}
