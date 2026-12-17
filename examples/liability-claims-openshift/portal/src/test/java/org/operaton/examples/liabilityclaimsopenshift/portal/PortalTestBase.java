package org.operaton.examples.liabilityclaimsopenshift.portal;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * The portal on a real PostgreSQL 16 (Testcontainers, schema {@code portal} created and migrated by Flyway at
 * startup). Keycloak and the engine are not part of these tests: they run in the integration-tests module
 * ({@code PortalIT}); here the OIDC login is replaced by Spring Security's {@code oidcLogin()} test support and
 * the engine client by a mock.
 */
@SpringBootTest(properties = "portal.internal-token=" + PortalTestBase.TOKEN)
@AutoConfigureMockMvc
@Import(PortalTestBase.OidcClient.class)
abstract class PortalTestBase {

    static final String TOKEN = "test-internal-token";

    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16.16-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=portal");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void cleanClaims() {
        jdbc.sql("delete from payment").update();
        jdbc.sql("delete from claim_document").update();
        jdbc.sql("delete from claim").update();
    }

    int count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Integer.class).single();
    }

    /** A static registration in place of the real one, which Keycloak's discovery document provides at the first login. */
    @TestConfiguration
    static class OidcClient {

        @Bean
        @Primary
        ClientRegistrationRepository clientRegistrationRepository() {
            return new InMemoryClientRegistrationRepository(ClientRegistration.withRegistrationId("keycloak")
                .clientId("capitol-portal").clientSecret("capitol-portal-secret")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("openid")
                .authorizationUri("http://keycloak.test/auth").tokenUri("http://keycloak.test/token")
                .jwkSetUri("http://keycloak.test/certs").issuerUri("http://keycloak.test/realms/capitol")
                .userNameAttributeName("preferred_username")
                .build());
        }
    }
}
