package org.operaton.examples.liabilityclaimsopenshift.portal;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The engine REST API as the technical user {@code portal-service} (HTTP Basic): starts the claim process,
 * correlates {@code documents-uploaded} and reads the status from the history by business key. The user's
 * authorizations are exactly these: create instances and correlate on {@code liability-claim}, read its history.
 */
@Component
class EngineClient {

    static final String PROCESS_KEY = "liability-claim";
    static final String DOCUMENTS_UPLOADED = "documents-uploaded";

    /** The engine could not be reached or refused the request. */
    static class EngineException extends RuntimeException {
        EngineException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The variables the claim process starts with; {@code claimNumber} is also the business key. */
    record ClaimStart(String claimNumber, String policyNumber, String policyholderName, String policyholderEmail,
                      LocalDate incidentDate, String claimDescription, long statedAmount, String portalClaimUrl) {
    }

    /** What the policyholder is told; {@code waitingForDocuments} when the case handler requested documents. */
    record ClaimStatus(String text, boolean waitingForDocuments) {
    }

    private static final ParameterizedTypeReference<List<Map<String, Object>>> LIST_OF_MAPS =
        new ParameterizedTypeReference<>() {
        };

    private final RestClient rest;

    EngineClient(RestClient.Builder builder, PortalProperties properties) {
        PortalProperties.Engine engine = properties.engine();
        this.rest = builder.baseUrl(engine.restUrl())
            .defaultHeaders(headers -> headers.setBasicAuth(engine.user(), engine.password()))
            .build();
    }

    void startClaim(ClaimStart claim) {
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("claimNumber", variable(claim.claimNumber(), "String"));
        variables.put("policyNumber", variable(claim.policyNumber(), "String"));
        variables.put("policyholderName", variable(claim.policyholderName(), "String"));
        variables.put("policyholderEmail", variable(claim.policyholderEmail(), "String"));
        variables.put("incidentDate", variable(claim.incidentDate().toString(), "String"));
        variables.put("claimDescription", variable(claim.claimDescription(), "String"));
        variables.put("statedAmount", variable(claim.statedAmount(), "Long"));
        variables.put("portalClaimUrl", variable(claim.portalClaimUrl(), "String"));
        try {
            rest.post().uri("/process-definition/key/{key}/start", PROCESS_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("businessKey", claim.claimNumber(), "variables", variables))
                .retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            throw new EngineException("Starting " + PROCESS_KEY + " for " + claim.claimNumber() + " failed", e);
        }
    }

    void correlateDocumentsUploaded(String claimNumber) {
        try {
            rest.post().uri("/message").contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("messageName", DOCUMENTS_UPLOADED, "businessKey", claimNumber))
                .retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            throw new EngineException("Correlating " + DOCUMENTS_UPLOADED + " for " + claimNumber + " failed", e);
        }
    }

    /** The state of the claim's process instance, derived from the history by business key. */
    ClaimStatus status(String claimNumber) {
        try {
            List<Map<String, Object>> instances = rest.get().uri(uri -> uri.path("/history/process-instance")
                    .queryParam("processInstanceBusinessKey", claimNumber)
                    .queryParam("processDefinitionKey", PROCESS_KEY).build())
                .retrieve().body(LIST_OF_MAPS);
            if (instances == null || instances.isEmpty()) {
                return new ClaimStatus("Ihre Schadenmeldung ist eingegangen.", false);
            }
            Map<String, Object> instance = instances.get(0);
            return switch (String.valueOf(instance.get("state"))) {
                case "ACTIVE" -> activeStatus(String.valueOf(instance.get("id")));
                case "COMPLETED" -> switch (endEvent(String.valueOf(instance.get("id")))) {
                    case "EndEvent_Settled" -> new ClaimStatus("Ihr Schaden wurde reguliert.", false);
                    case "EndEvent_Rejected" -> new ClaimStatus("Ihre Schadenmeldung wurde abgelehnt.", false);
                    default -> new ClaimStatus("Die Bearbeitung ist abgeschlossen.", false);
                };
                default -> new ClaimStatus("Die Bearbeitung wurde beendet.", false);
            };
        } catch (RestClientException e) {
            throw new EngineException("Reading the status of " + claimNumber + " failed", e);
        }
    }

    /**
     * The id of the end event a completed instance reached. The history of a process instance does not carry it
     * (there is no {@code endActivityId} in the REST resource), the finished end event in the activity history does.
     */
    private String endEvent(String processInstanceId) {
        List<Map<String, Object>> ends = rest.get().uri(uri -> uri.path("/history/activity-instance")
                .queryParam("processInstanceId", processInstanceId).queryParam("activityType", "noneEndEvent")
                .queryParam("finished", true).build())
            .retrieve().body(LIST_OF_MAPS);
        return ends == null || ends.isEmpty() ? "" : String.valueOf(ends.get(0).get("activityId"));
    }

    private ClaimStatus activeStatus(String processInstanceId) {
        List<Map<String, Object>> activities = rest.get().uri(uri -> uri.path("/history/activity-instance")
                .queryParam("processInstanceId", processInstanceId).queryParam("unfinished", true).build())
            .retrieve().body(LIST_OF_MAPS);
        ClaimStatus status = new ClaimStatus("Ihre Schadenmeldung wird bearbeitet.", false);
        for (Map<String, Object> activity : activities == null ? List.<Map<String, Object>>of() : activities) {
            ClaimStatus described = describe(String.valueOf(activity.get("activityId")));
            if (described != null) {
                status = described;
                if (described.waitingForDocuments()) {
                    break;
                }
            }
        }
        return status;
    }

    /** The German status of an unfinished activity of {@code liability-claim}; null for activities without one. */
    private static ClaimStatus describe(String activityId) {
        return switch (activityId) {
            case "Task_LookupPolicy" -> new ClaimStatus("Wir prüfen Ihre Police.", false);
            case "Task_ClassifyClaim", "Task_DetermineResponsibility" ->
                new ClaimStatus("Wir ordnen Ihren Schaden ein.", false);
            case "Task_CheckPhotos", "Task_ReviewClaim", "Task_AnswerQuestion", "Task_ApproveLargeClaim" ->
                new ClaimStatus("Ein Sachbearbeiter prüft Ihren Schaden.", false);
            case "Task_SendDocumentRequest" -> new ClaimStatus("Wir fordern Unterlagen bei Ihnen an.", false);
            case "Gateway_WaitDocuments", "Gateway_WaitAfterReminder", "Event_DocumentsUploaded",
                 "Event_DocumentsUploadedAfterReminder" ->
                new ClaimStatus("Wir warten auf Ihre Unterlagen. Bitte laden Sie diese hier hoch.", true);
            case "Task_SendReminder" -> new ClaimStatus("Wir erinnern Sie an die angeforderten Unterlagen.", false);
            case "Task_InstructPayment", "Task_SendSettlementMail" ->
                new ClaimStatus("Wir veranlassen die Regulierung.", false);
            case "Task_SendRejectionMail" -> new ClaimStatus("Wir informieren Sie über unsere Entscheidung.", false);
            default -> null;
        };
    }

    private static Map<String, Object> variable(Object value, String type) {
        return Map.of("value", value, "type", type);
    }
}
