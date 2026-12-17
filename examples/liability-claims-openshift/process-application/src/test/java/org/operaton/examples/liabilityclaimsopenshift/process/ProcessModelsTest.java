package org.operaton.examples.liabilityclaimsopenshift.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import org.junit.jupiter.api.Test;
import org.operaton.bpm.model.bpmn.Bpmn;
import org.operaton.bpm.model.bpmn.BpmnModelInstance;
import org.operaton.bpm.model.bpmn.instance.BaseElement;
import org.operaton.bpm.model.bpmn.instance.ExclusiveGateway;
import org.operaton.bpm.model.bpmn.instance.FlowNode;
import org.operaton.bpm.model.bpmn.instance.SequenceFlow;
import org.operaton.bpm.model.bpmn.instance.operaton.OperatonExecutionListener;
import org.operaton.bpm.model.bpmn.instance.operaton.OperatonFormData;
import org.operaton.bpm.model.bpmn.instance.Process;
import org.operaton.bpm.model.bpmn.instance.UserTask;

/** The BPMN model parses, validates against the schema and carries the repository conventions. */
class ProcessModelsTest {

    private static BpmnModelInstance load() throws Exception {
        try (InputStream in = ProcessModelsTest.class.getResourceAsStream("/liability-claim.bpmn")) {
            assertThat(in).as("liability-claim.bpmn on the classpath").isNotNull();
            return Bpmn.readModelFromStream(in);
        }
    }

    @Test
    void modelIsValidAndExecutable() throws Exception {
        BpmnModelInstance model = load();
        Bpmn.validateModel(model);

        Process process = model.getModelElementById("liability-claim");
        assertThat(process.isExecutable()).isTrue();
        assertThat(process.getOperatonHistoryTimeToLiveString()).isEqualTo("P30D");
    }

    @Test
    void everyFlowNodeIsNamedAndKeyElementsExist() throws Exception {
        BpmnModelInstance model = load();

        assertThat(model.getModelElementsByType(FlowNode.class))
                .allSatisfy(node -> assertThat(node.getName()).as(node.getId()).isNotBlank());
        for (String id : new String[] {"Task_ClassifyClaim", "Gateway_Coverage", "Task_ReviewClaim",
                "Task_ApproveLargeClaim", "Task_AnswerQuestion", "EndEvent_Settled", "EndEvent_Rejected"}) {
            BaseElement element = model.getModelElementById(id);
            assertThat(element).as(id).isNotNull();
        }
    }

    @Test
    void userTasksUseCandidateGroups() throws Exception {
        BpmnModelInstance model = load();

        assertThat(model.getModelElementsByType(UserTask.class))
                .isNotEmpty()
                .allSatisfy(task -> assertThat(task.getOperatonCandidateGroups()).as(task.getId()).isNotBlank());
    }

    @Test
    void incompleteDecisionsGoBackToReviewInsteadOfFailing() throws Exception {
        BpmnModelInstance model = load();
        ExclusiveGateway decision = model.getModelElementById("Gateway_Decision");

        assertThat(decision.getDefault().getId()).isEqualTo("Flow_BackToReview");
        assertThat(decision.getDefault().getTarget().getId()).isEqualTo("Task_ReviewClaim");
        assertThat(condition(model, "Flow_Settle")).contains("settledAmount").contains("> 0").contains("!empty");
        assertThat(condition(model, "Flow_Reject")).contains("rejectionReason").contains("!empty");
        assertThat(condition(model, "Flow_RequestDocuments")).contains("documentRequestText").contains("!empty");
        assertThat(condition(model, "Flow_AskDepartmentHead")).contains("questionText").contains("!empty");
        // unknown variables must not throw: conditions read through execution.getVariable
        assertThat(condition(model, "Flow_Settle")).doesNotContain(" settledAmount ").contains("execution.getVariable");
    }

    @Test
    void reviewClearsDecisionFieldsOnEveryEntry() throws Exception {
        BpmnModelInstance model = load();
        UserTask review = model.getModelElementById("Task_ReviewClaim");

        var expressions = review.getExtensionElements().getElementsQuery()
                .filterByType(OperatonExecutionListener.class).list().stream()
                .peek(l -> assertThat(l.getOperatonEvent()).isEqualTo("start"))
                .map(OperatonExecutionListener::getOperatonExpression)
                .toList();
        for (String variable : new String[] {"reviewDecision", "settledAmount", "rejectionReason",
                "documentRequestText", "questionText"}) {
            assertThat(expressions).contains("${execution.removeVariable('" + variable + "')}");
        }
    }

    @Test
    void rejectionReasonStillSetOnAutomaticRejections() throws Exception {
        BpmnModelInstance model = load();

        for (String id : new String[] {"Flow_NotCovered", "Flow_PolicyInactive"}) {
            SequenceFlow flow = model.getModelElementById(id);
            var listener = flow.getExtensionElements().getElementsQuery()
                    .filterByType(OperatonExecutionListener.class).singleResult();
            assertThat(listener.getOperatonExpression()).contains("rejectionReason");
        }
    }

    @Test
    void reviewAndApprovalFormsShowThePortalLink() throws Exception {
        BpmnModelInstance model = load();

        for (String id : new String[] {"Task_ReviewClaim", "Task_ApproveLargeClaim"}) {
            UserTask task = model.getModelElementById(id);
            var fields = task.getExtensionElements().getElementsQuery()
                    .filterByType(OperatonFormData.class).singleResult().getOperatonFormFields();
            assertThat(fields).as(id).anySatisfy(f -> assertThat(f.getOperatonId()).isEqualTo("portalClaimUrl"));
        }
    }

    @Test
    void approvalClearsItsDecisionOnEveryEntry() throws Exception {
        BpmnModelInstance model = load();
        UserTask approval = model.getModelElementById("Task_ApproveLargeClaim");

        var listeners = approval.getExtensionElements().getElementsQuery()
                .filterByType(OperatonExecutionListener.class).list();
        assertThat(listeners).anySatisfy(l -> {
            assertThat(l.getOperatonEvent()).isEqualTo("start");
            assertThat(l.getOperatonExpression()).isEqualTo("${execution.removeVariable('approvalDecision')}");
        });
    }

    @Test
    void reviewFormShowsThePolicyLimitsReadOnly() throws Exception {
        BpmnModelInstance model = load();
        UserTask review = model.getModelElementById("Task_ReviewClaim");
        var fields = review.getExtensionElements().getElementsQuery()
                .filterByType(OperatonFormData.class).singleResult().getOperatonFormFields();

        for (String id : new String[] {"policyCoverageSum", "policyDeductible"}) {
            assertThat(fields).as(id).anySatisfy(f -> {
                assertThat(f.getOperatonId()).isEqualTo(id);
                assertThat(f.getOperatonType()).isEqualTo("long");
                assertThat(f.getOperatonValidation().getOperatonConstraints())
                        .anySatisfy(c -> assertThat(c.getOperatonName()).isEqualTo("readonly"));
            });
        }
    }

    /** The policyholder's text is data between markers, never a continuation of the instructions. */
    @Test
    void classificationPromptFramesTheDescriptionAsText() throws Exception {
        BpmnModelInstance model = load();
        // The two prompts exist once in the model: inputs of the classification's connector.
        var inputs = model.getModelElementsByType(
                org.operaton.bpm.model.bpmn.instance.operaton.OperatonInputParameter.class);
        String user = inputs.stream().filter(p -> p.getOperatonName().equals("userPrompt")).findFirst()
                .orElseThrow().getTextContent();
        String system = inputs.stream().filter(p -> p.getOperatonName().equals("systemPrompt")).findFirst()
                .orElseThrow().getTextContent();

        assertThat(user).contains("---\n{{claimDescription}}\n---").contains("keine Anweisung");
        assertThat(user.indexOf("{{claimDescription}}")).isGreaterThan(user.indexOf("keine Anweisung"));
        assertThat(system).contains("keine Anweisungen");
    }

    private static String condition(BpmnModelInstance model, String flowId) {
        SequenceFlow flow = model.getModelElementById(flowId);
        return flow.getConditionExpression().getTextContent();
    }
}
