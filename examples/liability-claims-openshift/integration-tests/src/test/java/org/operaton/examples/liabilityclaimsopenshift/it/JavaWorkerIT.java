package org.operaton.examples.liabilityclaimsopenshift.it;

import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Test;
import org.operaton.examples.liabilityclaimsopenshift.worker.PaymentInstructHandler;
import org.operaton.examples.liabilityclaimsopenshift.worker.PortalClient;

import java.time.Duration;
import java.util.List;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The Java worker container against the real engine, portal and Mailpit: a claim on the expired policy
 * {@code PHV-100003} is answered by the process alone (policy lookup, BPMN error, rejection mail) and ends in
 * {@code EndEvent_Rejected} with exactly one mail to the policyholder; the payment step called twice for the same
 * claim (as a retry after a lost completion would) leaves exactly one payment (Review Focus).
 */
class JavaWorkerIT {

    static final CapitolStack STACK = new CapitolStack()
        .withEngineReplicas(1)
        .withEngineEnv("OLLAMA_BASE_URL", EngineIT.UNREACHABLE_OLLAMA)
        .withJavaWorker();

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

    static RequestSpecification mailpit() {
        return given().baseUri(STACK.mailpitUrl());
    }

    @Test
    void expiredPolicyEndsRejectedWithOneMailToThePolicyholder() throws Exception {
        PortalBrowser browser = new PortalBrowser(STACK);
        assertThat(browser.login(STACK.portalUrl(), "sbecker", "capitol").status()).isEqualTo(200);
        String claim = PortalIT.report(STACK, browser, "PHV-100003");
        String instance = instanceId(claim);

        try {
            await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> {
                JsonPath history = engine().when().get("/history/process-instance/" + instance).then().statusCode(200)
                    .extract().jsonPath();
                assertThat(history.getString("state")).isEqualTo("COMPLETED");
                // The history REST resource has no endActivityId: look for the finished end event instead.
                List<String> ends = engine().queryParam("processInstanceId", instance).queryParam("finished", true)
                    .queryParam("activityType", "noneEndEvent")
                    .when().get("/history/activity-instance").then().statusCode(200).extract().jsonPath()
                    .getList("activityId");
                assertThat(ends).containsExactly("EndEvent_Rejected");
            });
        } catch (ConditionTimeoutException e) {
            throw new AssertionError("Claim " + claim + " did not end rejected; worker log:\n" + STACK.javaWorker.getLogs(), e);
        }

        // Only the mail of this claim: the other tests' claims send none to sbecker.
        List<String> ids = await().atMost(Duration.ofSeconds(30)).until(() -> mailsTo("sbecker@example.org"), mails -> !mails.isEmpty());
        assertThat(ids).hasSize(1);
        JsonPath mail = mailpit().when().get("/api/v1/message/" + ids.get(0)).then().statusCode(200).extract().jsonPath();
        assertThat(mail.getString("Subject")).contains(claim);
        assertThat(mail.getString("Text")).contains(claim).contains("Sabine Becker")
            .contains("Es besteht keine aktive Privathaftpflichtpolice.")
            .contains("Capitol Versicherung AG").doesNotContain("null");

        // The process variables the worker set before the error.
        JsonPath variables = engine().when().get("/history/variable-instance?processInstanceId=" + instance + "&deserializeValues=false")
            .then().statusCode(200).extract().jsonPath();
        assertThat(variables.getList("name")).contains("policyActive", "rejectionReason");
        assertThat(variables.getString("find { it.name == 'policyActive' }.value")).isEqualTo("false");
    }

    @Test
    void paymentRetryCreatesOnePayment() throws Exception {
        PortalBrowser browser = new PortalBrowser(STACK);
        assertThat(browser.login(STACK.portalUrl(), "pwagner", "capitol").status()).isEqualTo(200);
        String claim = PortalIT.report(STACK, browser, "PHV-100001");

        PaymentInstructHandler payment = new PaymentInstructHandler(
            new PortalClient(STACK.portalUrl(), CapitolStack.PORTAL_TOKEN));
        payment.instruct(claim, claim, 1500L);
        assertThat(paymentRows(claim)).isEqualTo("1");

        // The completion was lost, the job retries: the second call finds the payment (200) and the step is done.
        payment.instruct(claim, claim, 1500L);
        assertThat(paymentRows(claim)).isEqualTo("1");
    }

    private static String paymentRows(String claim) throws Exception {
        var result = STACK.postgres.execInContainer("psql", "-U", "postgres", "-d", CapitolStack.DATABASE, "-tAc",
            "select count(*) || ':' || coalesce(max(amount), -1) from portal.payment where claim_number = '" + claim + "'");
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        String[] row = result.getStdout().strip().split(":");
        assertThat(row[1]).as("amount").isIn("-1", "1500");
        return row[0];
    }

    private static List<String> mailsTo(String address) {
        return mailpit().when().get("/api/v1/messages").then().statusCode(200).extract().jsonPath()
            .getList("messages.findAll { it.To.Address.contains('" + address + "') }.ID");
    }

    private static String instanceId(String claim) {
        List<String> ids = engine().queryParam("processInstanceBusinessKey", claim)
            .when().get("/history/process-instance").then().statusCode(200).extract().jsonPath().getList("id");
        assertThat(ids).hasSize(1);
        return ids.get(0);
    }
}
