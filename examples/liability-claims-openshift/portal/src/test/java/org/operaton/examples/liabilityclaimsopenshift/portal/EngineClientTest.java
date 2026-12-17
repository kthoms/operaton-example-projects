package org.operaton.examples.liabilityclaimsopenshift.portal;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** The REST contract with the engine: what is sent as {@code portal-service}, and how history is read. */
class EngineClientTest {

    static final String BASIC = "Basic " + java.util.Base64.getEncoder().encodeToString("portal-service:secret".getBytes());

    MockRestServiceServer engine;
    EngineClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        engine = MockRestServiceServer.bindTo(builder).build();
        client = new EngineClient(builder, new PortalProperties("http://portal", "token",
            new PortalProperties.Engine("http://engine/engine-rest", "portal-service", "secret"), null));
    }

    @Test
    void startsTheClaimProcessWithBusinessKeyAndTypedVariables() {
        engine.expect(requestTo("http://engine/engine-rest/process-definition/key/liability-claim/start"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", BASIC))
            .andExpect(jsonPath("$.businessKey").value("CLM-2026-000007"))
            .andExpect(jsonPath("$.variables.claimNumber.value").value("CLM-2026-000007"))
            .andExpect(jsonPath("$.variables.claimNumber.type").value("String"))
            .andExpect(jsonPath("$.variables.policyNumber.value").value("PHV-100001"))
            .andExpect(jsonPath("$.variables.policyholderName.value").value("Petra Wagner"))
            .andExpect(jsonPath("$.variables.policyholderEmail.value").value("pwagner@example.org"))
            .andExpect(jsonPath("$.variables.incidentDate.value").value("2026-12-01"))
            .andExpect(jsonPath("$.variables.incidentDate.type").value("String"))
            .andExpect(jsonPath("$.variables.claimDescription.value").value("Fahrrad beschädigt"))
            .andExpect(jsonPath("$.variables.statedAmount.value").value(1500))
            .andExpect(jsonPath("$.variables.statedAmount.type").value("Long"))
            .andExpect(jsonPath("$.variables.portalClaimUrl.value").value("http://portal/claims/CLM-2026-000007"))
            .andRespond(withSuccess("{\"id\":\"abc\"}", MediaType.APPLICATION_JSON));

        client.startClaim(new EngineClient.ClaimStart("CLM-2026-000007", "PHV-100001", "Petra Wagner",
            "pwagner@example.org", LocalDate.of(2026, 12, 1), "Fahrrad beschädigt", 1500L,
            "http://portal/claims/CLM-2026-000007"));
        engine.verify();
    }

    @Test
    void correlatesDocumentsUploadedByBusinessKey() {
        engine.expect(requestTo("http://engine/engine-rest/message")).andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", BASIC))
            .andExpect(jsonPath("$.messageName").value("documents-uploaded"))
            .andExpect(jsonPath("$.businessKey").value("CLM-2026-000007"))
            .andRespond(withNoContent());

        client.correlateDocumentsUploaded("CLM-2026-000007");
        engine.verify();
    }

    @Test
    void engineErrorsBecomeEngineExceptions() {
        engine.expect(requestTo("http://engine/engine-rest/message")).andRespond(withBadRequest());
        assertThatThrownBy(() -> client.correlateDocumentsUploaded("CLM-2026-000007"))
            .isInstanceOf(EngineClient.EngineException.class);
    }

    /**
     * The history REST resource of a process instance has no end activity: a COMPLETED instance is asked for its
     * finished end event in the activity history instead.
     */
    private void history(String state, String endActivityId, String unfinishedActivityId) {
        engine.reset();
        engine.expect(requestTo(org.hamcrest.Matchers.startsWith("http://engine/engine-rest/history/process-instance")))
            .andExpect(queryParam("processInstanceBusinessKey", "CLM-2026-000007"))
            .andExpect(queryParam("processDefinitionKey", "liability-claim"))
            .andExpect(header("Authorization", BASIC))
            .andRespond(withSuccess("[{\"id\":\"pi-1\",\"state\":\"" + state + "\"}]", MediaType.APPLICATION_JSON));
        if (endActivityId != null) {
            engine.expect(requestTo(org.hamcrest.Matchers.startsWith("http://engine/engine-rest/history/activity-instance")))
                .andExpect(queryParam("processInstanceId", "pi-1"))
                .andExpect(queryParam("activityType", "noneEndEvent"))
                .andExpect(queryParam("finished", "true"))
                .andRespond(withSuccess("[{\"activityId\":\"" + endActivityId + "\"}]", MediaType.APPLICATION_JSON));
        }
        if (unfinishedActivityId != null) {
            engine.expect(requestTo(org.hamcrest.Matchers.startsWith("http://engine/engine-rest/history/activity-instance")))
                .andExpect(queryParam("processInstanceId", "pi-1"))
                .andExpect(queryParam("unfinished", "true"))
                .andRespond(withSuccess("[{\"activityId\":\"" + unfinishedActivityId + "\"}]", MediaType.APPLICATION_JSON));
        }
    }

    @Test
    void statusIsDerivedFromHistoryByBusinessKey() {
        history("COMPLETED", "EndEvent_Settled", null);
        assertThat(client.status("CLM-2026-000007").text()).isEqualTo("Ihr Schaden wurde reguliert.");
        history("COMPLETED", "EndEvent_Rejected", null);
        assertThat(client.status("CLM-2026-000007").text()).isEqualTo("Ihre Schadenmeldung wurde abgelehnt.");
        history("ACTIVE", null, "Task_ReviewClaim");
        EngineClient.ClaimStatus inReview = client.status("CLM-2026-000007");
        assertThat(inReview.text()).contains("Sachbearbeiter");
        assertThat(inReview.waitingForDocuments()).isFalse();
        history("ACTIVE", null, "Gateway_WaitDocuments");
        assertThat(client.status("CLM-2026-000007").waitingForDocuments()).isTrue();
        history("ACTIVE", null, "Gateway_WaitAfterReminder");
        assertThat(client.status("CLM-2026-000007").waitingForDocuments()).isTrue();
        engine.verify();
    }

    @Test
    void unknownBusinessKeyIsReceivedButNotYetVisible() {
        engine.expect(requestTo(org.hamcrest.Matchers.startsWith("http://engine/engine-rest/history/process-instance")))
            .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        EngineClient.ClaimStatus status = client.status("CLM-2026-000007");
        assertThat(status.text()).contains("eingegangen");
        assertThat(status.waitingForDocuments()).isFalse();
    }
}
