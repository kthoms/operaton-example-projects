package org.operaton.examples.liabilityclaimsopenshift.worker;

import org.operaton.bpm.client.task.ExternalTask;
import org.operaton.bpm.client.task.ExternalTaskHandler;
import org.operaton.bpm.client.task.ExternalTaskService;

/**
 * Topic {@code payment-instruct}: records the payment of {@code settledAmount} (whole euros) for the claim at the
 * portal. The portal call is idempotent per claim: when the completion is lost and the task is retried, the
 * second call finds the payment and the task completes without a second payment.
 */
public class PaymentInstructHandler implements ExternalTaskHandler {

    public static final String TOPIC = "payment-instruct";

    private final PortalClient portal;

    public PaymentInstructHandler(PortalClient portal) {
        this.portal = portal;
    }

    @Override
    public void execute(ExternalTask task, ExternalTaskService service) {
        instruct(task.getBusinessKey(), task.getVariable("claimNumber"), task.getVariable("settledAmount"));
        service.complete(task);
    }

    /** The payment step itself; calling it again for the same claim changes nothing. */
    public void instruct(String businessKey, Object claimNumber, Object settledAmount) {
        String claim = claimNumber != null ? claimNumber.toString() : businessKey;
        if (claim == null || claim.isBlank()) {
            throw new IllegalStateException("Variable 'claimNumber' is not set");
        }
        if (!(settledAmount instanceof Number amount)) {
            throw new IllegalStateException("Variable 'settledAmount' is not set to a number for " + claim);
        }
        portal.pay(claim, amount.longValue());
    }
}
