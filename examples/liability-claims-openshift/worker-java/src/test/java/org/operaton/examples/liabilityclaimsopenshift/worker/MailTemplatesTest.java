package org.operaton.examples.liabilityclaimsopenshift.worker;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MailTemplatesTest {

    static final List<String> TEMPLATES = List.of("rejection", "document-request", "reminder", "settlement");

    static Map<String, Object> allVariables() {
        Map<String, Object> variables = new HashMap<>();
        variables.put("claimNumber", "CLM-2026-000042");
        variables.put("policyholderName", "Sabine Becker");
        variables.put("rejectionReason", "Es besteht keine aktive Privathaftpflichtpolice.");
        variables.put("documentRequestText", "Bitte senden Sie uns die Reparaturrechnung.");
        variables.put("portalClaimUrl", "http://localhost:8080/claims/CLM-2026-000042");
        variables.put("settledAmount", 1500L);
        return variables;
    }

    @Test
    void rendersEveryTemplate() {
        for (String template : TEMPLATES) {
            MailTemplates.Mail mail = MailTemplates.render(template, allVariables());
            assertThat(mail.subject()).as(template + " subject").isNotBlank().doesNotContain("${");
            assertThat(mail.body()).as(template + " body")
                .contains("CLM-2026-000042").contains("Sabine Becker")
                .contains("Capitol Versicherung AG").contains("Schadenabteilung")
                .doesNotContain("${").doesNotContain("null");
        }
    }

    @Test
    void rendersTheVariablesOfTheTemplate() {
        assertThat(MailTemplates.render("rejection", allVariables()).body())
            .contains("Es besteht keine aktive Privathaftpflichtpolice.");
        assertThat(MailTemplates.render("document-request", allVariables()).body())
            .contains("Bitte senden Sie uns die Reparaturrechnung.").contains("http://localhost:8080/claims/CLM-2026-000042");
        assertThat(MailTemplates.render("settlement", allVariables()).body()).contains("1.500 EUR");
    }

    @Test
    void aMissingVariableFailsInsteadOfRenderingNull() {
        Map<String, Object> variables = allVariables();
        variables.remove("rejectionReason");
        assertThatThrownBy(() -> MailTemplates.render("rejection", variables))
            .isInstanceOf(MailTemplates.MissingVariableException.class).hasMessageContaining("rejectionReason");

        variables.put("rejectionReason", " ");
        assertThatThrownBy(() -> MailTemplates.render("rejection", variables))
            .isInstanceOf(MailTemplates.MissingVariableException.class);

        variables.put("rejectionReason", null);
        assertThatThrownBy(() -> MailTemplates.render("rejection", variables))
            .isInstanceOf(MailTemplates.MissingVariableException.class);
    }

    @Test
    void anUnknownTemplateFails() {
        assertThatThrownBy(() -> MailTemplates.render("newsletter", allVariables()))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("newsletter");
    }
}
