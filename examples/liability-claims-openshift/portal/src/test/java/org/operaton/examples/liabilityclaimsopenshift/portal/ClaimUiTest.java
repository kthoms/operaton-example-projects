package org.operaton.examples.liabilityclaimsopenshift.portal;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.authority.mapping.GrantedAuthoritiesMapper;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The policyholder UI on the real database; only the engine client is a mock (the engine is exercised by
 * {@code PortalIT} in the integration-tests module).
 */
class ClaimUiTest extends PortalTestBase {

    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10, 'J', 'F', 'I', 'F'};
    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0};
    static final byte[] EXE = {'M', 'Z', (byte) 0x90, 0, 3, 0, 0, 0};

    @Autowired
    MockMvc mvc;

    @MockitoBean
    EngineClient engine;

    @Autowired
    GrantedAuthoritiesMapper authorities;

    private static org.springframework.test.web.servlet.request.RequestPostProcessor policyholder(String username) {
        return oidcLogin().idToken(t -> t.claim("preferred_username", username))
            .authorities(new SimpleGrantedAuthority("ROLE_versicherungsnehmer"));
    }

    /** A case handler as the groups mapping makes them: their group and the staff role. */
    private static org.springframework.test.web.servlet.request.RequestPostProcessor staff() {
        return oidcLogin().idToken(t -> t.claim("preferred_username", "bheisterkamp"))
            .authorities(new SimpleGrantedAuthority("ROLE_sb-sachschaden"), new SimpleGrantedAuthority("ROLE_staff"));
    }

    private static MockMultipartHttpServletRequestBuilder report(String username, String policy, MockMultipartFile... files) {
        MockMultipartHttpServletRequestBuilder request = multipart("/claims");
        for (MockMultipartFile file : files) {
            request.file(file);
        }
        request.param("policyNumber", policy).param("incidentDate", "2026-12-01")
            .param("claimDescription", "Mein Hund hat beim Spaziergang ein Fahrrad beschädigt.")
            .param("statedAmount", "1500");
        request.with(policyholder(username)).with(csrf());
        return request;
    }

    private static MockMultipartFile file(String name, String contentType, byte[] content) {
        return new MockMultipartFile("documents", name, contentType, content);
    }

    private String submit(String username, String policy, MockMultipartFile... files) throws Exception {
        String location = mvc.perform(report(username, policy, files)).andExpect(status().is3xxRedirection())
            .andReturn().getResponse().getHeader("Location");
        Matcher matcher = Pattern.compile("/claims/(CLM-\\d{4}-\\d{6})").matcher(location);
        assertThat(matcher.find()).as(location).isTrue();
        return matcher.group(1);
    }

    private MockMultipartHttpServletRequestBuilder upload(String username, String claimNumber, MockMultipartFile... files) {
        MockMultipartHttpServletRequestBuilder request = multipart("/claims/" + claimNumber + "/documents");
        for (MockMultipartFile file : files) {
            request.file(file);
        }
        return request.with(policyholder(username)).with(csrf());
    }

    @Test
    void rejectsUnsupportedOrOversizedUpload() throws Exception {
        byte[] oversized = new byte[11 * 1024 * 1024];
        System.arraycopy(JPEG, 0, oversized, 0, JPEG.length);

        // At reporting time: a program, an executable disguised as a photo, an 11 MB photo.
        mvc.perform(report("pwagner", "PHV-100001", file("setup.exe", "application/x-msdownload", EXE)))
            .andExpect(status().isBadRequest())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Dateityp nicht erlaubt")));
        mvc.perform(report("pwagner", "PHV-100001", file("foto.jpg", "image/jpeg", EXE)))
            .andExpect(status().isBadRequest())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Dateityp nicht erlaubt")));
        mvc.perform(report("pwagner", "PHV-100001", file("gross.jpg", "image/jpeg", oversized)))
            .andExpect(status().isBadRequest())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("größer als 10 MB")));
        // One bad file refuses the whole report, even next to a good photo.
        mvc.perform(report("pwagner", "PHV-100001", file("foto.jpg", "image/jpeg", JPEG),
                file("setup.exe", "application/x-msdownload", EXE)))
            .andExpect(status().isBadRequest());

        assertThat(count("claim")).isZero();
        assertThat(count("claim_document")).isZero();
        verifyNoInteractions(engine);

        // Afterwards, while the claim waits for documents: the same refusals, nothing stored, nothing correlated.
        String claim = submit("pwagner", "PHV-100001", file("foto.jpg", "image/jpeg", JPEG));
        when(engine.status(claim)).thenReturn(new EngineClient.ClaimStatus("Wir warten auf Ihre Unterlagen.", true));
        mvc.perform(upload("pwagner", claim, file("setup.exe", "application/octet-stream", EXE)))
            .andExpect(status().isBadRequest())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Dateityp nicht erlaubt")));
        mvc.perform(upload("pwagner", claim, file("gross.jpg", "image/jpeg", oversized)))
            .andExpect(status().isBadRequest())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("größer als 10 MB")));

        assertThat(count("claim_document")).isEqualTo(1);
        verify(engine, never()).correlateDocumentsUploaded(anyString());
    }

    @Test
    void policyholderCannotSeeForeignClaim() throws Exception {
        when(engine.status(anyString())).thenReturn(new EngineClient.ClaimStatus("In Bearbeitung", false));
        String claim = submit("pwagner", "PHV-100001", file("foto.png", "image/png", PNG));

        mvc.perform(get("/claims/" + claim).with(policyholder("pwagner")))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString(claim)));
        mvc.perform(get("/claims/" + claim).with(policyholder("mkoenig"))).andExpect(status().isNotFound());
        mvc.perform(upload("mkoenig", claim, file("foto.png", "image/png", PNG))).andExpect(status().isNotFound());
        mvc.perform(get("/claims/CLM-2026-999999").with(policyholder("pwagner"))).andExpect(status().isNotFound());
        // The list shows the own claims only.
        mvc.perform(get("/claims").with(policyholder("mkoenig")))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(claim))));
    }

    @Test
    void claimIsStoredWithItsDocumentsBeforeTheProcessStarts() throws Exception {
        doAnswer(invocation -> {
            // The engine call happens after the commit: the claim and its documents are visible by now.
            assertThat(count("claim")).isEqualTo(1);
            assertThat(count("claim_document")).isEqualTo(2);
            return null;
        }).when(engine).startClaim(any());

        String claim = submit("pwagner", "PHV-100001", file("foto.jpg", "image/jpeg", JPEG),
            file("police.pdf", "application/pdf", "%PDF-1.7 ...".getBytes()));

        ArgumentCaptor<EngineClient.ClaimStart> start = ArgumentCaptor.forClass(EngineClient.ClaimStart.class);
        verify(engine).startClaim(start.capture());
        EngineClient.ClaimStart value = start.getValue();
        assertThat(value.claimNumber()).isEqualTo(claim).matches("CLM-\\d{4}-\\d{6}");
        assertThat(value.policyNumber()).isEqualTo("PHV-100001");
        assertThat(value.policyholderName()).isEqualTo("Petra Wagner");
        assertThat(value.policyholderEmail()).isEqualTo("pwagner@example.org");
        assertThat(value.incidentDate()).hasToString("2026-12-01");
        assertThat(value.statedAmount()).isEqualTo(1500L);
        assertThat(value.portalClaimUrl()).isEqualTo("http://localhost:9090/claims/" + claim);
    }

    @Test
    void failedProcessStartLeavesNoClaimBehind() throws Exception {
        doAnswer(invocation -> {
            throw new EngineClient.EngineException("engine down", null);
        }).when(engine).startClaim(any());

        mvc.perform(report("pwagner", "PHV-100001", file("foto.jpg", "image/jpeg", JPEG)))
            .andExpect(status().isServiceUnavailable())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("später")));
        assertThat(count("claim")).isZero();
        assertThat(count("claim_document")).isZero();
    }

    @Test
    void policyholderCannotReportOnAForeignPolicy() throws Exception {
        mvc.perform(report("mkoenig", "PHV-100001")).andExpect(status().isBadRequest());
        assertThat(count("claim")).isZero();
        verifyNoInteractions(engine);
    }

    @Test
    void uploadIsRefusedUnlessDocumentsWereRequested() throws Exception {
        String claim = submit("pwagner", "PHV-100001");
        when(engine.status(claim)).thenReturn(new EngineClient.ClaimStatus("In Bearbeitung", false));

        mvc.perform(upload("pwagner", claim, file("foto.png", "image/png", PNG)))
            .andExpect(status().isConflict())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("keine Unterlagen angefordert")));
        assertThat(count("claim_document")).isZero();
        verify(engine, never()).correlateDocumentsUploaded(anyString());
    }

    @Test
    void uploadWhileDocumentsAreRequestedStoresAndCorrelates() throws Exception {
        String claim = submit("pwagner", "PHV-100001");
        when(engine.status(claim)).thenReturn(new EngineClient.ClaimStatus("Wir warten auf Ihre Unterlagen.", true));

        mvc.perform(upload("pwagner", claim, file("foto.png", "image/png", PNG)))
            .andExpect(status().is3xxRedirection())
            .andExpect(header().string("Location", "/claims/" + claim));
        assertThat(count("claim_document")).isEqualTo(1);
        verify(engine).correlateDocumentsUploaded(claim);
    }

    @Test
    void staffReadAnyClaimButCannotReportUploadOrList() throws Exception {
        when(engine.status(anyString())).thenReturn(new EngineClient.ClaimStatus("Wir warten auf Ihre Unterlagen.", true));
        String claim = submit("pwagner", "PHV-100001", file("foto.png", "image/png", PNG));
        long document = jdbc.sql("select id from claim_document where claim_number = ?").param(claim).query(Long.class).single();

        // Read-only: the claim page with the document link, without the upload form and the policyholder's overview.
        mvc.perform(get("/claims/" + claim).with(staff()))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString(claim)))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("/claims/" + claim + "/documents/" + document)))
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Hochladen"))))
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Zurück zur Übersicht"))));
        mvc.perform(get("/claims/" + claim + "/documents/" + document).with(staff()))
            .andExpect(status().isOk())
            .andExpect(content().bytes(PNG));

        // Everything else stays with the policyholders.
        mvc.perform(get("/claims").with(staff())).andExpect(status().isForbidden());
        mvc.perform(get("/claims/new").with(staff())).andExpect(status().isForbidden());
        MockMultipartHttpServletRequestBuilder report = multipart("/claims");
        report.param("policyNumber", "PHV-100001").with(staff()).with(csrf());
        mvc.perform(report).andExpect(status().isForbidden());
        MockMultipartHttpServletRequestBuilder upload = multipart("/claims/" + claim + "/documents");
        upload.file(file("zusatz.png", "image/png", PNG)).with(staff()).with(csrf());
        mvc.perform(upload).andExpect(status().isForbidden());
        assertThat(count("claim")).isEqualTo(1);
        assertThat(count("claim_document")).isEqualTo(1);
        verify(engine, never()).correlateDocumentsUploaded(anyString());

        // Not logged in: redirected to the Keycloak login; a user of no known group gets nothing.
        mvc.perform(get("/claims/" + claim)).andExpect(status().is3xxRedirection());
        mvc.perform(get("/claims/" + claim).with(oidcLogin())).andExpect(status().isForbidden());
    }

    @Test
    void documentDownloadIsAnAttachmentWithASanitizedName() throws Exception {
        when(engine.status(anyString())).thenReturn(new EngineClient.ClaimStatus("In Bearbeitung", false));
        String claim = submit("pwagner", "PHV-100001", file("Schaden \"Küche\";\r\nX-Evil: 1.png", "image/png", PNG));
        long document = jdbc.sql("select id from claim_document where claim_number = ?").param(claim).query(Long.class).single();
        String url = "/claims/" + claim + "/documents/" + document;

        String disposition = mvc.perform(get(url).with(policyholder("pwagner")))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Type", "image/png"))
            .andExpect(content().bytes(PNG))
            .andReturn().getResponse().getHeader("Content-Disposition");
        assertThat(disposition).startsWith("attachment;").doesNotContain("\r", "\n", "Evil:")
            .contains("filename*=UTF-8''Schaden%20_K%C3%BCche____X-Evil_%201.png");

        // Another policyholder's claim and a document of another claim are unknown.
        mvc.perform(get(url).with(policyholder("mkoenig"))).andExpect(status().isNotFound());
        String other = submit("pwagner", "PHV-100001");
        mvc.perform(get("/claims/" + other + "/documents/" + document).with(policyholder("pwagner")))
            .andExpect(status().isNotFound());
    }

    @Test
    void staffGroupsBecomeTheStaffRole() {
        assertThat(rolesOf("sb-sachschaden")).contains("ROLE_sb-sachschaden", "ROLE_staff");
        assertThat(rolesOf("abteilungsleitung")).contains("ROLE_staff");
        assertThat(rolesOf("operaton-admin")).contains("ROLE_staff");
        assertThat(rolesOf("versicherungsnehmer")).contains("ROLE_versicherungsnehmer").doesNotContain("ROLE_staff");
        assertThat(rolesOf("service")).doesNotContain("ROLE_staff");
    }

    private java.util.Set<String> rolesOf(String group) {
        org.springframework.security.oauth2.core.oidc.OidcIdToken token = org.springframework.security.oauth2.core.oidc.OidcIdToken
            .withTokenValue("token").subject("user").claim("groups", java.util.List.of(group)).build();
        return authorities.mapAuthorities(java.util.List.of(
                new org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority(token)))
            .stream().map(org.springframework.security.core.GrantedAuthority::getAuthority)
            .collect(java.util.stream.Collectors.toSet());
    }

    @Test
    void postsWithoutCsrfTokenAreRefused() throws Exception {
        MockMultipartHttpServletRequestBuilder request = multipart("/claims");
        request.file(file("foto.jpg", "image/jpeg", JPEG)).param("policyNumber", "PHV-100001")
            .with(policyholder("pwagner"));
        mvc.perform(request).andExpect(status().isForbidden());
        assertThat(count("claim")).isZero();
    }
}
