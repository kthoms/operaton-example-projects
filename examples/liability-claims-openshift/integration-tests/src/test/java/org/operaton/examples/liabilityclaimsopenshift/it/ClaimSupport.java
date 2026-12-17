package org.operaton.examples.liabilityclaimsopenshift.it;

import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import org.awaitility.core.ConditionTimeoutException;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * What the ITs share: engine REST as a given user, claims reported through the portal, the claim's instance and
 * where it waits, the mails in Mailpit and the payment rows of the portal database.
 */
final class ClaimSupport {

    static final String PASSWORD = "capitol";

    /** A message in Mailpit. */
    record Mail(String id, String subject) {
    }

    private ClaimSupport() {
    }

    /** The engine REST API as {@code user}; the staff and technical users of the realm all have the password {@code capitol}. */
    static RequestSpecification engine(CapitolStack stack, String user, String password) {
        return given().baseUri(stack.engineRestUrl()).auth().preemptive().basic(user, password);
    }

    /** The engine container {@code index} (several replicas share one database). */
    static RequestSpecification engine(CapitolStack stack, int index, String user, String password) {
        return given().baseUri(stack.engineRestUrl(index)).auth().preemptive().basic(user, password);
    }

    static RequestSpecification engine(CapitolStack stack, String user) {
        return engine(stack, user, PASSWORD);
    }

    /** The administrator, who may do everything (process instance modification, reading any history). */
    static RequestSpecification demo(CapitolStack stack) {
        return engine(stack, "demo", "demo");
    }

    /** The portal as an anonymous client (its internal API checks the token header). */
    static RequestSpecification portal(CapitolStack stack) {
        return given().baseUri(stack.portalUrl());
    }

    /** Password grant with scope openid at the realm; returns the token response (the grant must succeed). */
    static JsonPath passwordGrant(CapitolStack stack, String clientId, String clientSecret, String user, String password) {
        return given().formParam("grant_type", "password").formParam("scope", "openid")
            .formParam("client_id", clientId).formParam("client_secret", clientSecret)
            .formParam("username", user).formParam("password", password)
            .when().post(stack.keycloakUrl() + "/realms/" + CapitolStack.REALM + "/protocol/openid-connect/token")
            .then().statusCode(200).extract().jsonPath();
    }

    static RequestSpecification demo(CapitolStack stack, int index) {
        return engine(stack, index, "demo", "demo");
    }

    static RequestSpecification mailpit(CapitolStack stack) {
        return given().baseUri(stack.mailpitUrl());
    }

    /**
     * Reports a claim on {@code policyNumber} through the portal as the logged-in {@code browser}, with the given
     * uploads ({@code file name -> content}, {@code file name -> content type}); returns the claim number.
     */
    static String report(CapitolStack stack, PortalBrowser browser, String policyNumber, Map<String, byte[]> files,
                         Map<String, String> types) throws Exception {
        return report(stack, browser, policyNumber, "Mein Hund hat beim Spaziergang ein Fahrrad beschädigt.", files, types);
    }

    static String report(CapitolStack stack, PortalBrowser browser, String policyNumber, String description,
                         Map<String, byte[]> files, Map<String, String> types) throws Exception {
        PortalBrowser.Page form = browser.get(stack.portalUrl() + "/claims/new");
        assertThat(form.status()).isEqualTo(200);
        PortalBrowser.Page claim = browser.postMultipart(stack.portalUrl() + "/claims",
            Map.of("_csrf", PortalBrowser.csrf(form), "policyNumber", policyNumber, "incidentDate", "2026-12-01",
                "claimDescription", description, "statedAmount", "1500"),
            files, types);
        assertThat(claim.status()).isEqualTo(200);
        Matcher number = Pattern.compile("/claims/(CLM-\\d{4}-\\d{6})").matcher(claim.url());
        assertThat(number.find()).as(claim.url()).isTrue();
        assertThat(claim.body()).contains("Ihre Schadenmeldung wurde übermittelt");
        return number.group(1);
    }

    static String instanceId(CapitolStack stack, String claim) {
        List<String> ids = demo(stack).queryParam("processInstanceBusinessKey", claim)
            .when().get("/history/process-instance").then().statusCode(200).extract().jsonPath().getList("id");
        assertThat(ids).hasSize(1);
        return ids.get(0);
    }

    /** The ids of the activities the instance currently waits in (not those of its transition instances). */
    static List<String> activities(CapitolStack stack, String instance) {
        return demo(stack).when().get("/process-instance/" + instance + "/activity-instances")
            .then().statusCode(200).extract().jsonPath().getList("childActivityInstances.activityId");
    }

    /** The activities the instance started (finished or still running), in the order they started. */
    static List<String> visited(CapitolStack stack, String instance) {
        return demo(stack).queryParam("processInstanceId", instance).queryParam("sortBy", "startTime")
            .queryParam("sortOrder", "asc")
            .when().get("/history/activity-instance").then().statusCode(200).extract().jsonPath()
            .getList("activityId", String.class);
    }

    static List<String> incidentActivities(CapitolStack stack, String instance) {
        return demo(stack).queryParam("processInstanceId", instance).when().get("/incident")
            .then().statusCode(200).extract().jsonPath().getList("activityId", String.class);
    }

    /** The finished end events of the instance (the history resource of the instance itself does not name one). */
    static List<String> endEvents(CapitolStack stack, String instance) {
        return demo(stack).queryParam("processInstanceId", instance).queryParam("finished", true)
            .queryParam("activityType", "noneEndEvent")
            .when().get("/history/activity-instance").then().statusCode(200).extract().jsonPath()
            .getList("activityId", String.class);
    }

    /** Waits until the instance completed in {@code endEvent}, the only end event it reached. */
    static void awaitEnd(CapitolStack stack, String instance, String endEvent) {
        try {
            await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> {
                assertThat(demo(stack).when().get("/history/process-instance/" + instance).then().statusCode(200)
                    .extract().jsonPath().getString("state")).isEqualTo("COMPLETED");
                assertThat(endEvents(stack, instance)).containsExactly(endEvent);
            });
        } catch (ConditionTimeoutException e) {
            throw new AssertionError("Instance " + instance + " did not end in " + endEvent + "; it waits in "
                + activities(stack, instance) + ", incidents in " + incidentActivities(stack, instance)
                + "; worker logs:\n" + workerLogs(stack), e);
        }
    }

    /** Waits until the instance waits in exactly {@code activityId} (a user task, a wait state). */
    static void awaitActivity(CapitolStack stack, String instance, String activityId) {
        try {
            await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() ->
                assertThat(activities(stack, instance)).containsExactly(activityId));
        } catch (ConditionTimeoutException e) {
            throw new AssertionError("Instance " + instance + " does not wait in " + activityId + " but in "
                + activities(stack, instance) + ", incidents in " + incidentActivities(stack, instance)
                + "; worker logs:\n" + workerLogs(stack), e);
        }
    }

    private static String workerLogs(CapitolStack stack) {
        return (stack.javaWorker == null ? "" : "Java worker:\n" + stack.javaWorker.getLogs())
            + (stack.bashWorker == null ? "" : "\nBash worker:\n" + stack.bashWorker.getLogs());
    }

    /** The task of the instance in {@code taskKey} as {@code user} sees it (so also proves {@code user} may see it). */
    static String awaitTask(CapitolStack stack, String user, String instance, String taskKey) {
        awaitActivity(stack, instance, taskKey);
        List<String> ids = engine(stack, user).queryParam("processInstanceId", instance)
            .queryParam("taskDefinitionKey", taskKey)
            .when().get("/task").then().statusCode(200).extract().jsonPath().getList("id");
        assertThat(ids).as("%s's %s tasks of %s", user, taskKey, instance).hasSize(1);
        return ids.get(0);
    }

    /** Claims the task and submits its form, both as {@code user}; {@code variables} are the form fields' values. */
    static void claimAndSubmit(CapitolStack stack, String user, String taskId, Map<String, Object> variables) {
        engine(stack, user).contentType(ContentType.JSON).body(Map.of("userId", user))
            .when().post("/task/" + taskId + "/claim").then().statusCode(204);
        Map<String, Object> typed = new java.util.LinkedHashMap<>();
        variables.forEach((name, value) -> typed.put(name, Map.of("value", value)));
        engine(stack, user).contentType(ContentType.JSON).body(Map.of("variables", typed))
            .when().post("/task/" + taskId + "/submit-form").then().statusCode(204);
    }

    /** The mails to {@code address} whose subject contains {@code subjectPart} (a claim number; "" for any). */
    static List<Mail> mails(CapitolStack stack, String address, String subjectPart) {
        List<Map<String, String>> found = mailpit(stack).queryParam("limit", 500).when().get("/api/v1/messages")
            .then().statusCode(200).extract().jsonPath()
            .getList("messages.findAll { it.To.Address.contains('" + address + "') && it.Subject.contains('"
                + subjectPart + "') }");
        return found.stream().map(m -> new Mail(m.get("ID"), m.get("Subject"))).toList();
    }

    static String mailText(CapitolStack stack, Mail mail) {
        return mailpit(stack).when().get("/api/v1/message/" + mail.id()).then().statusCode(200)
            .extract().jsonPath().getString("Text");
    }

    /** {@code count:amount} of the claim's payments in the portal database; amount {@code -1} without a payment. */
    static String payments(CapitolStack stack, String claim) throws Exception {
        var result = stack.postgres.execInContainer("psql", "-U", "postgres", "-d", CapitolStack.DATABASE, "-tAc",
            "select count(*) || ':' || coalesce(max(amount), -1) from portal.payment where claim_number = '" + claim + "'");
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        return result.getStdout().strip();
    }
}
