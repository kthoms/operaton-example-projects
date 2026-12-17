package org.operaton.examples.liabilityclaimsopenshift.worker;

import org.operaton.bpm.client.task.ExternalTask;
import org.operaton.bpm.client.task.ExternalTaskHandler;
import org.operaton.bpm.client.task.ExternalTaskService;

import java.util.Map;
import java.util.Optional;

/**
 * Topic {@code policy-lookup}: asks the portal for the policy of {@code policyNumber}. An active policy completes the
 * task with {@code policyActive}, {@code policyholderName}, {@code policyholderEmail} and the policy's limits
 * {@code policyCoverageSum} and {@code policyDeductible} (whole euros, shown in the review form); an inactive or
 * unknown one ends it with the BPMN error {@code POLICY_INACTIVE} (the process sets the rejection reason itself).
 */
public class PolicyLookupHandler implements ExternalTaskHandler {

    public static final String TOPIC = "policy-lookup";
    public static final String ERROR_CODE = "POLICY_INACTIVE";

    private final PortalClient portal;

    public PolicyLookupHandler(PortalClient portal) {
        this.portal = portal;
    }

    @Override
    public void execute(ExternalTask task, ExternalTaskService service) {
        String policyNumber = task.getVariable("policyNumber");
        if (policyNumber == null || policyNumber.isBlank()) {
            throw new IllegalStateException("Variable 'policyNumber' is not set");
        }
        Optional<PortalClient.Policy> policy = portal.policy(policyNumber);
        if (policy.isEmpty()) {
            service.handleBpmnError(task, ERROR_CODE,
                "Die Police " + policyNumber + " ist nicht bekannt.", Map.of("policyActive", false));
        } else if (!policy.get().active()) {
            service.handleBpmnError(task, ERROR_CODE,
                "Die Police " + policyNumber + " ist nicht mehr aktiv.", variables(policy.get()));
        } else {
            service.complete(task, variables(policy.get()));
        }
    }

    private static Map<String, Object> variables(PortalClient.Policy policy) {
        return Map.of("policyActive", policy.active(), "policyholderName", policy.holderName(),
            "policyholderEmail", policy.holderEmail(), "policyCoverageSum", policy.coverageSum(),
            "policyDeductible", policy.deductible());
    }
}
