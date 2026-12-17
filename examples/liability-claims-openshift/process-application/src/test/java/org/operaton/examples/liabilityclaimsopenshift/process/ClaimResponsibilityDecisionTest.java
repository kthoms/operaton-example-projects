package org.operaton.examples.liabilityclaimsopenshift.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.operaton.bpm.dmn.engine.DmnDecision;
import org.operaton.bpm.dmn.engine.DmnEngine;
import org.operaton.bpm.dmn.engine.DmnEngineConfiguration;
import org.operaton.bpm.engine.variable.Variables;

/** Standalone DMN engine, no database: the claim type decides the responsible group. */
class ClaimResponsibilityDecisionTest {

    private static DmnEngine engine;
    private static DmnDecision decision;

    @BeforeAll
    static void parseDecision() throws Exception {
        engine = DmnEngineConfiguration.createDefaultDmnEngineConfiguration().buildEngine();
        try (InputStream dmn = ClaimResponsibilityDecisionTest.class.getResourceAsStream("/claim-responsibility.dmn")) {
            assertThat(dmn).as("claim-responsibility.dmn on the classpath").isNotNull();
            decision = engine.parseDecision("claim-responsibility", dmn);
        }
    }

    static Stream<Arguments> mapping() {
        return Stream.of(
                Arguments.of("third_party_property", "sb-sachschaden"),
                Arguments.of("rented_property", "sb-mietsache"),
                Arguments.of("personal_injury", "sb-personenschaden"),
                Arguments.of("keys_financial_loss", "sb-schluessel-vermoegen"),
                Arguments.of("other", "sb-sonstiges"));
    }

    @ParameterizedTest
    @MethodSource("mapping")
    void claimTypeMapsToResponsibleGroup(String claimType, String expectedGroup) {
        var result = engine.evaluateDecisionTable(decision, Variables.createVariables().putValue("claimType", claimType));

        String group = result.getSingleResult().getSingleEntry();

        assertThat(group).isEqualTo(expectedGroup);
    }

    @Test
    void unknownClaimTypeYieldsNoResult() {
        var result = engine.evaluateDecisionTable(decision, Map.<String, Object>of("claimType", "alien_abduction"));

        assertThat(result.isEmpty()).isTrue();
    }

    @Test
    void missingClaimTypeYieldsNoResult() {
        var result = engine.evaluateDecisionTable(decision, Map.<String, Object>of());

        assertThat(result.isEmpty()).isTrue();
    }
}
