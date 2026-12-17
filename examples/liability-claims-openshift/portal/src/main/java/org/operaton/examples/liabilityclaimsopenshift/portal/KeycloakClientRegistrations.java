package org.operaton.examples.liabilityclaimsopenshift.portal;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;

/**
 * The portal's one OIDC client registration ({@code keycloak}), read from Keycloak's discovery document on first use.
 *
 * <p>The document is fetched from {@code portal.keycloak.realm-url}, the address the portal reaches Keycloak at, and
 * the issuer it names is taken as it is, even when it is another address. That is the OpenShift setup: browsers reach
 * Keycloak through its Route ({@code https://keycloak.apps-crc.testing}, Keycloak's fixed frontend hostname), the
 * portal through the internal Service ({@code http://keycloak:8080}), and Keycloak's dynamic back channel answers there
 * with the external issuer and login/logout endpoints next to token, key and user-info endpoints on the internal
 * address. Spring Boot's {@code issuer-uri} would refuse such a document (issuer and location differ), and fetching it
 * from the Route would make the pod resolve the Route's hostname and trust the router's certificate. ID tokens are
 * still checked against the issuer the document names.
 *
 * <p>Resolved lazily: the portal starts while Keycloak is still starting, and a failed attempt is retried at the next
 * login.
 */
@Component
class KeycloakClientRegistrations implements ClientRegistrationRepository {

    static final String REGISTRATION_ID = "keycloak";

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private static final ParameterizedTypeReference<Map<String, Object>> JSON_OBJECT = new ParameterizedTypeReference<>() {
    };

    private final PortalProperties properties;
    private final RestClient http;
    private volatile ClientRegistration registration;

    KeycloakClientRegistrations(PortalProperties properties, RestClient.Builder builder) {
        this.properties = properties;
        // A login waits for this request: an unreachable or hanging Keycloak fails it in seconds, not minutes.
        SimpleClientHttpRequestFactory requests = new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(TIMEOUT);
        requests.setReadTimeout(TIMEOUT);
        this.http = builder.requestFactory(requests).build();
    }

    @Override
    public ClientRegistration findByRegistrationId(String registrationId) {
        return REGISTRATION_ID.equals(registrationId) ? registration() : null;
    }

    private ClientRegistration registration() {
        ClientRegistration resolved = registration;
        if (resolved == null) {
            synchronized (this) {
                resolved = registration;
                if (resolved == null) {
                    resolved = discover();
                    registration = resolved;
                }
            }
        }
        return resolved;
    }

    private ClientRegistration discover() {
        PortalProperties.Keycloak keycloak = properties.keycloak();
        Map<String, Object> configuration = http.get().uri(keycloak.realmUrl() + "/.well-known/openid-configuration")
            .retrieve().body(JSON_OBJECT);
        return ClientRegistrations.fromOidcConfiguration(configuration)
            .registrationId(REGISTRATION_ID)
            .clientId(keycloak.clientId())
            .clientSecret(keycloak.clientSecret())
            .scope("openid")
            .redirectUri(properties.baseUrl() + "/login/oauth2/code/{registrationId}")
            .userNameAttributeName("preferred_username")
            .build();
    }
}
