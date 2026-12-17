package org.operaton.examples.liabilityclaimsopenshift.it;

import io.restassured.http.ContentType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.operaton.examples.liabilityclaimsopenshift.it.ClaimSupport.*;

/**
 * The authorization boundaries with the real realm and the seeded grants: a policyholder has no access to the
 * engine, a case handler of another department neither sees nor claims a task, and the technical portal user cannot
 * work tasks. Each denial is paired with the positive control (the right user does see the task), so that an empty
 * list means "not authorized" and not "no task".
 */
class AuthorizationIT {

    static final CapitolStack STACK = new CapitolStack()
        .withEngineReplicas(1)
        .withEngineEnv("OLLAMA_BASE_URL", EngineIT.UNREACHABLE_OLLAMA);

    @BeforeAll
    static void startStack() {
        STACK.start();
    }

    @AfterAll
    static void stopStack() {
        STACK.close();
    }

    /** A claim of property damage waiting for its case handler: no workers, no portal, started at the review. */
    private static String propertyDamageTask() {
        String instance = demo(STACK).contentType(ContentType.JSON).body(Map.of(
                "variables", Map.of(
                    "claimNumber", Map.of("value", "CLM-2026-900001", "type", "String"),
                    "statedAmount", Map.of("value", 1500, "type", "Long"),
                    "responsibleGroup", Map.of("value", "sb-sachschaden", "type", "String")),
                "startInstructions", List.of(Map.of("type", "startBeforeActivity", "activityId", "Task_ReviewClaim"))))
            .when().post("/process-definition/key/liability-claim/start").then().statusCode(200).extract().path("id");
        String task = awaitTask(STACK, "bheisterkamp", instance, "Task_ReviewClaim");
        assertUnassigned(task);
        return task;
    }

    private static void assertUnassigned(String task) {
        assertThat(demo(STACK).when().get("/task/" + task).then().statusCode(200).extract().jsonPath()
            .getString("assignee")).as("assignee of %s", task).isNull();
    }

    @Test
    void policyholderHasNoAccessToTheTaskApi() {
        // Controls: the engine and the realm work (a case handler gets the task list), and pwagner's credentials are
        // valid (the realm issues her a token), so the refusal is about her, not a broken setup or a wrong password.
        engine(STACK, "bheisterkamp").when().get("/task").then().statusCode(200);
        assertThat(passwordGrant(STACK, "capitol-portal", "capitol-portal-secret", "pwagner", PASSWORD)
            .getString("access_token")).isNotBlank();

        // The realm's engine gate refuses policyholders at the identity check: 401 (403 if the engine denied instead).
        int status = engine(STACK, "pwagner").when().get("/task").then().extract().statusCode();
        assertThat(status).isIn(401, 403);
    }

    @Test
    void caseHandlerOfAnotherDepartmentCannotSeeOrClaimTheTask() {
        String task = propertyDamageTask();

        // Positive control: the department of the task sees it; usteinke (sb-mietsache) sees nothing of it.
        assertThat(engine(STACK, "bheisterkamp").when().get("/task").then().statusCode(200).extract().jsonPath()
            .getList("id", String.class)).contains(task);
        assertThat(engine(STACK, "usteinke").when().get("/task").then().statusCode(200).extract().jsonPath()
            .getList("id", String.class)).doesNotContain(task);
        assertThat(engine(STACK, "bheisterkamp").queryParam("candidateGroup", "sb-sachschaden").when().get("/task")
            .then().statusCode(200).extract().jsonPath().getList("id", String.class)).contains(task);
        assertThat(engine(STACK, "usteinke").queryParam("candidateGroup", "sb-sachschaden").when().get("/task")
            .then().statusCode(200).extract().jsonPath().getList("$")).isEmpty();

        int read = engine(STACK, "usteinke").when().get("/task/" + task).then().extract().statusCode();
        assertThat(read).isIn(403, 404);
        int claim = engine(STACK, "usteinke").contentType(ContentType.JSON).body(Map.of("userId", "usteinke"))
            .when().post("/task/" + task + "/claim").then().extract().statusCode();
        assertThat(claim).isIn(403, 404);
        assertUnassigned(task);
    }

    @Test
    void portalServiceCannotCompleteATask() {
        String task = propertyDamageTask();

        int complete = engine(STACK, "portal-service").contentType(ContentType.JSON)
            .body(Map.of("variables", Map.of("reviewDecision", Map.of("value", "reject"))))
            .when().post("/task/" + task + "/complete").then().extract().statusCode();
        assertThat(complete).isIn(403, 404);
        int claim = engine(STACK, "portal-service").contentType(ContentType.JSON).body(Map.of("userId", "portal-service"))
            .when().post("/task/" + task + "/claim").then().extract().statusCode();
        assertThat(claim).isIn(403, 404);

        // Still open and unassigned.
        assertUnassigned(task);
    }
}
