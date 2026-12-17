package org.operaton.examples.liabilityclaimsopenshift.it;

import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.operaton.examples.liabilityclaimsopenshift.it.ClaimSupport.*;

/**
 * The WildFly engine image against PostgreSQL and Keycloak: the process application deployed, HTTP Basic against
 * Keycloak with the realm's user and group ids, the seeded authorizations, two replicas booting concurrently on
 * one empty database, the seeder losing a create race or failing, and a failing classification ending in an
 * incident (Review Focus).
 */
class EngineIT {

    /** The classification model is unreachable: every call of the ai-llm connector fails. */
    static final String UNREACHABLE_OLLAMA = "http://unreachable.invalid:11434/v1";

    static final int PROCESS_DEFINITION = 6;
    static final int PROCESS_INSTANCE = 8;

    static final CapitolStack STACK = new CapitolStack()
        .withEngineReplicas(2)
        .withEngineEnv("OLLAMA_BASE_URL", UNREACHABLE_OLLAMA);

    @BeforeAll
    static void startStack() {
        STACK.start();
    }

    @AfterAll
    static void stopStack() {
        STACK.close();
    }

    @Test
    void processApplicationIsDeployed() {
        demo(STACK).queryParam("key", "liability-claim")
            .when().get("/process-definition")
            .then().statusCode(200).body("size()", org.hamcrest.Matchers.equalTo(1));
        demo(STACK).queryParam("key", "claim-responsibility")
            .when().get("/decision-definition")
            .then().statusCode(200).body("size()", org.hamcrest.Matchers.equalTo(1));
    }

    @Test
    void technicalUsersSeeTheClaimProcess() {
        for (String user : List.of("portal-service", "worker-service")) {
            engine(STACK, user).queryParam("key", "liability-claim")
                .when().get("/process-definition")
                .then().statusCode(200).body("size()", org.hamcrest.Matchers.equalTo(1));
        }
    }

    @Test
    void policyholderIsRefused() {
        int status = engine(STACK, "pwagner").queryParam("key", "liability-claim")
            .when().get("/process-definition").then().extract().statusCode();
        assertThat(status).isIn(401, 403);
    }

    @Test
    void wrongOrMissingCredentialsAreRefused() {
        engine(STACK, "demo", "wrong").when().get("/process-definition").then().statusCode(401);
        given().baseUri(STACK.engineRestUrl()).when().get("/process-definition").then().statusCode(401);
    }

    @Test
    void userAndGroupIdsAreTheRealmNames() {
        Map<String, String> groupOf = Map.of(
            "demo", "operaton-admin",
            "bstromberg", "abteilungsleitung",
            "bheisterkamp", "sb-sachschaden",
            "usteinke", "sb-mietsache",
            "tsteinke", "sb-personenschaden",
            "eburstedt", "sb-schluessel-vermoegen",
            "jschirrmann", "sb-sonstiges",
            "pwagner", "versicherungsnehmer",
            "portal-service", "service",
            "worker-service", "service");
        groupOf.forEach((user, group) -> {
            List<String> groups = demo(STACK).queryParam("member", user)
                .when().get("/group").then().statusCode(200).extract().jsonPath().getList("id", String.class);
            assertThat(groups).as("groups of %s", user).containsExactly(group);
            demo(STACK).when().get("/user/" + user + "/profile")
                .then().statusCode(200).body("id", org.hamcrest.Matchers.equalTo(user));
        });
    }

    @Test
    void seededGrantsExist() {
        assertGrant("userIdIn", "portal-service", PROCESS_DEFINITION, "liability-claim",
            "READ", "CREATE_INSTANCE", "UPDATE_INSTANCE", "READ_HISTORY");
        assertGrant("userIdIn", "portal-service", PROCESS_INSTANCE, "*", "CREATE");
        assertGrant("userIdIn", "worker-service", PROCESS_DEFINITION, "liability-claim",
            "READ", "READ_INSTANCE", "UPDATE_INSTANCE");
        // The technical users hold their instance permissions on the definition only (confined to liability-claim).
        // (The race test below may have merged a replica's READ into the grant; UPDATE never comes back.)
        assertThat(grantPermissions("portal-service", PROCESS_INSTANCE)).contains("CREATE").doesNotContain("UPDATE", "ALL");
        assertNoGrant("worker-service", PROCESS_INSTANCE);
        assertGrant("groupIdIn", "sb-sachschaden", PROCESS_DEFINITION, "liability-claim", "READ", "READ_HISTORY");
        assertGrant("groupIdIn", "sb-sachschaden", PROCESS_INSTANCE, "*", "READ");
        assertGrant("groupIdIn", "abteilungsleitung", PROCESS_DEFINITION, "liability-claim", "READ", "READ_HISTORY");
        // From the Keycloak plugin (administratorGroupName), not from the seeder.
        assertGrant("groupIdIn", "operaton-admin", PROCESS_DEFINITION, "*", "ALL");
        // Policyholders get nothing.
        demo(STACK).queryParam("groupIdIn", "versicherungsnehmer").when().get("/authorization/count")
            .then().statusCode(200).body("count", org.hamcrest.Matchers.equalTo(0));
    }

    static List<String> grantPermissions(String user, int resourceType) {
        return demo(STACK).queryParam("userIdIn", user).queryParam("resourceType", resourceType)
            .when().get("/authorization").then().statusCode(200).extract().jsonPath()
            .getList("[0].permissions", String.class);
    }

    static void assertNoGrant(String user, int resourceType) {
        demo(STACK).queryParam("userIdIn", user).queryParam("resourceType", resourceType)
            .when().get("/authorization/count").then().statusCode(200).body("count", org.hamcrest.Matchers.equalTo(0));
    }

    /** Exactly one grant of the grantee on the resource, holding at least the wanted permissions. */
    static void assertGrant(String granteeParam, String grantee, int resourceType, String resourceId, String... permissions) {
        JsonPath grants = demo(STACK)
            .queryParam(granteeParam, grantee).queryParam("resourceType", resourceType).queryParam("resourceId", resourceId)
            .when().get("/authorization").then().statusCode(200).extract().jsonPath();
        assertThat(grants.getList("$")).as("grants of %s on %s/%s", grantee, resourceType, resourceId).hasSize(1);
        assertThat(grants.getInt("[0].type")).isEqualTo(1);
        assertThat(grants.getList("[0].permissions", String.class)).contains(permissions);
    }

    @Test
    void secondReplicaSharesTheDatabaseWithoutDuplicateGrants() {
        // Both replicas booted concurrently against the empty database (CapitolStack.start); both serve.
        for (int engine = 0; engine < 2; engine++) {
            demo(STACK, engine).queryParam("key", "liability-claim")
                .when().get("/process-definition")
                .then().statusCode(200).body("size()", org.hamcrest.Matchers.equalTo(1));
        }
        // No grantee holds two grants on one resource: the seeders of both replicas raced and merged.
        List<Map<String, Object>> all = demo(STACK).queryParam("maxResults", 1000)
            .when().get("/authorization").then().statusCode(200).extract().jsonPath().getList("$");
        assertThat(all).isNotEmpty();
        assertThat(all.stream().map(g -> List.of(String.valueOf(g.get("type")), String.valueOf(g.get("userId")),
            String.valueOf(g.get("groupId")), String.valueOf(g.get("resourceType")), String.valueOf(g.get("resourceId")))))
            .doesNotHaveDuplicates();
    }

    /**
     * "Another replica" commits the same grant (READ only) in its own transaction right before this engine inserts
     * it: a trigger with dblink, so the lost create race happens on every run.
     */
    static final String RACE_TRIGGER = """
        CREATE EXTENSION IF NOT EXISTS dblink;
        CREATE FUNCTION operaton.race() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = public AS $$
        BEGIN
          IF NEW.user_id_ = 'portal-service' AND NEW.resource_type_ = 8 AND NEW.id_ <> 'replica-grant' THEN
            PERFORM dblink_exec('host=127.0.0.1 dbname=capitol user=postgres password=postgres',
              'INSERT INTO operaton.act_ru_authorization (id_, rev_, type_, user_id_, resource_type_, resource_id_, perms_) '
              || 'VALUES (''replica-grant'', 1, 1, ''portal-service'', 8, ''*'', 2)');
          END IF;
          RETURN NEW;
        END $$;
        CREATE TRIGGER race BEFORE INSERT ON operaton.act_ru_authorization FOR EACH ROW EXECUTE FUNCTION operaton.race();
        """;

    @Test
    void seederMergesIntoTheGrantAnotherReplicaCreatedFirst() throws Exception {
        String grantId = demo(STACK).queryParam("userIdIn", "portal-service").queryParam("resourceType", PROCESS_INSTANCE)
            .when().get("/authorization").then().statusCode(200).extract().path("[0].id");
        demo(STACK).when().delete("/authorization/" + grantId).then().statusCode(204);
        psql(RACE_TRIGGER);
        try {
            // Its seeder's insert hits the unique constraint; it must merge into the replica's grant and deploy cleanly.
            int engine = STACK.startEngine();
            assertThat(STACK.engineLogs(engine))
                .contains("Grant for portal-service on ProcessInstance/* was created concurrently, merging");
        } finally {
            psql("DROP TRIGGER race ON operaton.act_ru_authorization; DROP FUNCTION operaton.race();");
        }
        JsonPath grants = demo(STACK).queryParam("userIdIn", "portal-service").queryParam("resourceType", PROCESS_INSTANCE)
            .when().get("/authorization").then().statusCode(200).extract().jsonPath();
        assertThat(grants.getList("id", String.class)).containsExactly("replica-grant");
        assertThat(grants.getList("[0].permissions", String.class)).contains("READ", "CREATE");
    }

    @Test
    void seederFailsTheDeploymentWhenAGrantCannotBeSaved() throws Exception {
        String grantId = demo(STACK).queryParam("userIdIn", "portal-service").queryParam("resourceType", PROCESS_INSTANCE)
            .when().get("/authorization").then().statusCode(200).extract().path("[0].id");
        demo(STACK).when().delete("/authorization/" + grantId).then().statusCode(204);
        psql("""
            CREATE FUNCTION operaton.refuse() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
              IF NEW.user_id_ = 'portal-service' AND NEW.resource_type_ = 8 THEN
                RAISE EXCEPTION 'grant refused by the test';
              END IF;
              RETURN NEW;
            END $$;
            CREATE TRIGGER refuse BEFORE INSERT ON operaton.act_ru_authorization FOR EACH ROW EXECUTE FUNCTION operaton.refuse();
            """);
        try {
            // Not a lost race (no grant exists afterwards): the seeder must not leave the engine half-authorized.
            assertThatThrownBy(STACK::startEngine)
                .hasMessageContaining("Grant for portal-service on ProcessInstance/* could not be created");
        } finally {
            STACK.engines.getLast().stop();
            psql("DROP TRIGGER refuse ON operaton.act_ru_authorization; DROP FUNCTION operaton.refuse();");
            demo(STACK).contentType(ContentType.JSON).body("""
                    {"type": 1, "permissions": ["CREATE"], "userId": "portal-service",
                     "resourceType": 8, "resourceId": "*"}""")
                .when().post("/authorization/create").then().statusCode(200);
        }
    }

    static void psql(String sql) throws Exception {
        var result = STACK.postgres.execInContainer("psql", "-U", "postgres", "-d", CapitolStack.DATABASE,
            "-v", "ON_ERROR_STOP=1", "-c", sql);
        assertThat(result.getExitCode()).as("psql: %s", result.getStderr()).isZero();
    }

    @Test
    void classificationFailureEndsInIncidentWithoutRoute() {
        String instanceId = demo(STACK).contentType(ContentType.JSON).body("""
                {
                  "businessKey": "CLM-2026-000001",
                  "variables": {
                    "claimNumber": {"value": "CLM-2026-000001", "type": "String"},
                    "claimDescription": {"value": "Beim Umzug meines Nachbarn ist mir sein Fernseher heruntergefallen.", "type": "String"},
                    "statedAmount": {"value": 800, "type": "Long"},
                    "incidentDate": {"value": "2026-12-01", "type": "String"}
                  },
                  "startInstructions": [{"type": "startBeforeActivity", "activityId": "Task_ClassifyClaim"}]
                }""")
            .when().post("/process-definition/key/liability-claim/start")
            .then().statusCode(200).extract().path("id");

        JsonPath incident = await().atMost(Duration.ofMinutes(3)).pollInterval(Duration.ofSeconds(2))
            .until(() -> demo(STACK).queryParam("processInstanceId", instanceId)
                    .when().get("/incident").then().statusCode(200).extract().jsonPath(),
                incidents -> !incidents.getList("$").isEmpty());
        assertThat(incident.getList("$")).hasSize(1);
        assertThat(incident.getString("[0].activityId")).isEqualTo("Task_ClassifyClaim");
        assertThat(incident.getString("[0].incidentType")).isEqualTo("failedJob");
        assertThat(incident.getString("[0].incidentMessage")).startsWith("Call of model 'default'");
        // The model call itself failed (the host does not resolve), not the connector setup or a template.
        String stacktrace = demo(STACK).when().get("/job/" + incident.getString("[0].configuration") + "/stacktrace")
            .then().statusCode(200).extract().asString();
        assertThat(stacktrace).contains("UnresolvedModelServerException");

        // No route taken: the token still waits before the classification, no classification variable exists.
        demo(STACK).when().get("/process-instance/" + instanceId + "/activity-instances")
            .then().statusCode(200)
            .body("childActivityInstances", org.hamcrest.Matchers.empty())
            .body("childTransitionInstances.activityId", org.hamcrest.Matchers.contains("Task_ClassifyClaim"));
        List<String> visited = demo(STACK).queryParam("processInstanceId", instanceId)
            .when().get("/history/activity-instance").then().statusCode(200)
            .extract().jsonPath().getList("activityId", String.class);
        assertThat(visited).doesNotContain("Gateway_Coverage", "Task_DetermineResponsibility", "Task_SendRejectionMail",
            "EndEvent_Rejected", "EndEvent_Settled");
        demo(STACK).when().get("/process-instance/" + instanceId + "/variables")
            .then().statusCode(200)
            .body("$", org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasKey("coverage")))
            .body("$", org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasKey("claimType")));
    }
}
