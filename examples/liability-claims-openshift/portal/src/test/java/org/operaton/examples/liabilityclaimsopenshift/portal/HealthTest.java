package org.operaton.examples.liabilityclaimsopenshift.portal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The probes of the OpenShift Deployment: health groups open without login, nothing else of the actuator. */
class HealthTest extends PortalTestBase {

    @Autowired
    MockMvc mvc;

    @Test
    void healthGroupsAnswerWithoutLogin() throws Exception {
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk()).andExpect(jsonPath("$.status", is("UP")));
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk()).andExpect(jsonPath("$.status", is("UP")));
        // Status only: no components (database etc.) for anonymous callers.
        mvc.perform(get("/actuator/health")).andExpect(status().isOk())
            .andExpect(jsonPath("$.status", is("UP"))).andExpect(jsonPath("$.components").doesNotExist());
    }

    @Test
    void otherActuatorEndpointsAreNotOpen() throws Exception {
        // Not exposed, and outside the health paths the login applies: an anonymous caller is sent to Keycloak.
        mvc.perform(get("/actuator/env")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/actuator")).andExpect(status().is3xxRedirection());
    }
}
