package org.operaton.examples.liabilityclaimsopenshift.it;

import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.operaton.examples.liabilityclaimsopenshift.it.ClaimSupport.Mail;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.operaton.examples.liabilityclaimsopenshift.it.ClaimSupport.*;

/**
 * The classification by the real model: Ollama with {@code qwen2.5:3b} runs in the stack, the engine's {@code default}
 * model points at it, and claims reported through the portal run from the real start event, without any process
 * instance modification. The tests assert the route and schema-valid variables, not the wording of the model.
 *
 * <p>Run with {@code ./mvnw verify -Pllm} or {@code ./gradlew test -Pllm}; the first run downloads the model into the
 * Docker volume {@code capitol-ollama-models}.
 */
@Tag("llm")
class LlmClassificationIT {

    static final CapitolStack STACK = new CapitolStack()
        .withEngineReplicas(1)
        .withOllamaForEngine()
        .withJavaWorker()
        .withBashWorker();

    /** A CPU-bound 3B model takes minutes for the first request (model load). */
    static final Duration LLM_TIMEOUT = Duration.ofMinutes(10);

    static final List<String> CLAIM_TYPES =
        List.of("third_party_property", "rented_property", "personal_injury", "keys_financial_loss", "other");
    static final List<String> COVERAGES = List.of("guaranteed", "maybe", "not_covered");

    @BeforeAll
    static void startStack() {
        STACK.start();
    }

    @AfterAll
    static void stopStack() {
        STACK.close();
    }

    @Test
    void intentionalDamageIsNotCovered() throws Exception {
        PortalBrowser browser = new PortalBrowser(STACK);
        assertThat(browser.login(STACK.portalUrl(), "mkoenig", PASSWORD).status()).isEqualTo(200);
        String claim = ClaimSupport.report(STACK, browser, "PHV-100002",
            "Ich war wütend auf meinen Nachbarn und habe absichtlich mit einem Stein seine Fensterscheibe eingeworfen.",
            Map.of(), Map.of());
        String instance = instanceId(STACK, claim);

        awaitEnd(instance, "EndEvent_Rejected");

        Map<String, Object> variables = variables(instance);
        verdict(claim, variables);
        assertThat(variableValue(variables, "claimType")).isIn(CLAIM_TYPES);
        assertThat(variableValue(variables, "coverage")).isEqualTo("not_covered");
        String reasoning = (String) variableValue(variables, "coverageReasoning");
        assertThat(reasoning).isNotBlank();
        assertThat(visited(STACK, instance)).doesNotContain("Task_ReviewClaim", "Task_CheckPhotos");
        List<Mail> mails = mails(STACK, "mkoenig@example.org", claim);
        assertThat(mails).hasSize(1);
        assertThat(mails.get(0).subject()).contains("Ablehnung");
        assertThat(mailText(STACK, mails.get(0))).contains("Grund: " + reasoning);
    }

    @Test
    void brokenBorrowedLaptopIsCovered() throws Exception {
        PortalBrowser browser = new PortalBrowser(STACK);
        assertThat(browser.login(STACK.portalUrl(), "pwagner", PASSWORD).status()).isEqualTo(200);
        String claim = ClaimSupport.report(STACK, browser, "PHV-100001",
            "Ich habe mir den Laptop eines Freundes geliehen. Er ist mir aus Versehen vom Tisch gefallen "
                + "und das Display ist kaputt.",
            Map.of(), Map.of());
        String instance = instanceId(STACK, claim);

        // Covered or unclear: the claim goes on to the case handlers of property damage.
        awaitReview(instance);

        Map<String, Object> variables = variables(instance);
        verdict(claim, variables);
        assertThat(variableValue(variables, "coverage")).isIn("guaranteed", "maybe");
        assertThat(variableValue(variables, "claimType")).isEqualTo("third_party_property");
        assertThat((String) variableValue(variables, "coverageReasoning")).isNotBlank();
        assertThat(variableValue(variables, "responsibleGroup")).isEqualTo("sb-sachschaden");
        assertThat(engine(STACK, "bheisterkamp").queryParam("processInstanceId", instance)
            .queryParam("taskDefinitionKey", "Task_ReviewClaim").when().get("/task")
            .then().statusCode(200).extract().jsonPath().getList("id")).hasSize(1);
        assertThat(incidentActivities(STACK, instance)).isEmpty();
    }

    /** The model's verdict goes into the test output, to judge the stability of runs. */
    private static void verdict(String claim, Map<String, Object> variables) {
        System.out.printf("LLM verdict %s: claimType=%s coverage=%s reasoning=%s%n", claim,
            variableValue(variables, "claimType"), variableValue(variables, "coverage"),
            variableValue(variables, "coverageReasoning"));
    }

    /** The instance's variables from the history, which also exists once the instance has ended. */
    private static Map<String, Object> variables(String instance) {
        List<Map<String, Object>> found = demo(STACK).queryParam("processInstanceId", instance)
            .when().get("/history/variable-instance")
            .then().statusCode(200).extract().jsonPath().getList("$");
        Map<String, Object> variables = new java.util.LinkedHashMap<>();
        found.forEach(v -> variables.put((String) v.get("name"), Map.of("value", String.valueOf(v.get("value")))));
        return variables;
    }

    @SuppressWarnings("unchecked")
    private static Object variableValue(Map<String, Object> variables, String name) {
        assertThat(variables).containsKey(name);
        return ((Map<String, Object>) variables.get(name)).get("value");
    }

    private static void awaitEnd(String instance, String endEvent) {
        try {
            await().atMost(LLM_TIMEOUT).pollInterval(Duration.ofSeconds(2)).untilAsserted(() -> {
                assertThat(incidentActivities(STACK, instance)).as("incidents").isEmpty();
                assertThat(endEvents(STACK, instance)).containsExactly(endEvent);
            });
        } catch (ConditionTimeoutException e) {
            throw failure(instance, "end in " + endEvent, e);
        }
    }

    private static void awaitReview(String instance) {
        try {
            await().atMost(LLM_TIMEOUT).pollInterval(Duration.ofSeconds(2)).untilAsserted(() -> {
                assertThat(incidentActivities(STACK, instance)).as("incidents").isEmpty();
                assertThat(activities(STACK, instance)).containsExactly("Task_ReviewClaim");
            });
        } catch (ConditionTimeoutException e) {
            throw failure(instance, "wait in Task_ReviewClaim", e);
        }
    }

    private static AssertionError failure(String instance, String expected, Throwable cause) {
        return new AssertionError("Instance " + instance + " did not " + expected + "; it waits in "
            + activities(STACK, instance) + ", incidents in " + incidentActivities(STACK, instance)
            + ", variables " + variables(instance) + "\nengine log tail:\n" + tail(STACK.engineLogs(0)), cause);
    }

    private static String tail(String log) {
        return log.substring(Math.max(0, log.length() - 6000));
    }
}
