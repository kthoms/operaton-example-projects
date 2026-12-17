package org.operaton.examples.liabilityclaimsopenshift.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import org.junit.jupiter.api.Test;
import org.operaton.bpm.model.bpmn.Bpmn;
import org.operaton.bpm.model.bpmn.BpmnModelInstance;
import org.operaton.bpm.model.bpmn.instance.BaseElement;
import org.operaton.bpm.model.bpmn.instance.FlowNode;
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
}
