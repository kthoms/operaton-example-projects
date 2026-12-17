package org.operaton.examples.liabilityclaimsopenshift.portal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The internal API of the shared names table, on the real database. */
class InternalApiTest extends PortalTestBase {

    static final String HEADER = "X-Internal-Token";

    @Autowired
    MockMvc mvc;

    private void insertClaim(String claimNumber) {
        jdbc.sql("""
            insert into claim (claim_number, policy_number, holder_username, incident_date, description, stated_amount)
            values (?, 'PHV-100001', 'pwagner', date '2026-12-01', 'Wasserschaden', 1500)""")
            .param(claimNumber).update();
    }

    @Test
    void internalApiRequiresToken() throws Exception {
        mvc.perform(get("/internal/policies/PHV-100001")).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/policies/PHV-100001").header(HEADER, "wrong")).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/policies/PHV-100001").header(HEADER, "")).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/claims/CLM-2026-000001/documents")).andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/claims/CLM-2026-000001/payments")
            .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":100}")).andExpect(status().isUnauthorized());
        // A policyholder's session is no substitute for the token.
        mvc.perform(get("/internal/policies/PHV-100001").with(oidcLogin())).andExpect(status().isUnauthorized());

        mvc.perform(get("/internal/policies/PHV-100001").header(HEADER, TOKEN)).andExpect(status().isOk());
    }

    @Test
    void policyLookupReturnsSeededPolicy() throws Exception {
        mvc.perform(get("/internal/policies/PHV-100003").header(HEADER, TOKEN))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.policyNumber", is("PHV-100003")))
            .andExpect(jsonPath("$.holderName", is("Sabine Becker")))
            .andExpect(jsonPath("$.holderEmail", is("sbecker@example.org")))
            .andExpect(jsonPath("$.active", is(false)))
            .andExpect(jsonPath("$.coverageSum").isNumber())
            .andExpect(jsonPath("$.deductible").isNumber());
        mvc.perform(get("/internal/policies/PHV-100001").header(HEADER, TOKEN))
            .andExpect(status().isOk()).andExpect(jsonPath("$.active", is(true)));
        mvc.perform(get("/internal/policies/PHV-100002").header(HEADER, TOKEN))
            .andExpect(status().isOk()).andExpect(jsonPath("$.active", is(true)));
        mvc.perform(get("/internal/policies/PHV-999999").header(HEADER, TOKEN)).andExpect(status().isNotFound());
    }

    @Test
    void paymentIsIdempotent() throws Exception {
        insertClaim("CLM-2026-000001");
        String url = "/internal/claims/CLM-2026-000001/payments";

        mvc.perform(post(url).header(HEADER, TOKEN).contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1250}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.amount", is(1250)));
        mvc.perform(post(url).header(HEADER, TOKEN).contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1250}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.amount", is(1250)));

        assertThat(count("payment")).isEqualTo(1);
        mvc.perform(post("/internal/claims/CLM-2026-999999/payments").header(HEADER, TOKEN)
            .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1}")).andExpect(status().isNotFound());
        assertThat(count("payment")).isEqualTo(1);
    }

    @Test
    void documentsOfAClaimAreListedAndServed() throws Exception {
        insertClaim("CLM-2026-000002");
        Long id = jdbc.sql("""
            insert into claim_document (claim_number, file_name, content_type, size, content)
            values ('CLM-2026-000002', 'schaden.png', 'image/png', 3, ?) returning id""")
            .param(new byte[] {1, 2, 3}).query(Long.class).single();

        mvc.perform(get("/internal/claims/CLM-2026-000002/documents").header(HEADER, TOKEN))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].id", is(id.intValue())))
            .andExpect(jsonPath("$[0].fileName", is("schaden.png")))
            .andExpect(jsonPath("$[0].contentType", is("image/png")))
            .andExpect(jsonPath("$[0].size", is(3)));
        byte[] body = mvc.perform(get("/internal/claims/CLM-2026-000002/documents/" + id).header(HEADER, TOKEN))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(body).containsExactly(1, 2, 3);
        mvc.perform(get("/internal/claims/CLM-2026-000002/documents/" + (id + 1)).header(HEADER, TOKEN))
            .andExpect(status().isNotFound());
        mvc.perform(get("/internal/claims/CLM-2026-999999/documents").header(HEADER, TOKEN))
            .andExpect(status().isNotFound());
    }
}
