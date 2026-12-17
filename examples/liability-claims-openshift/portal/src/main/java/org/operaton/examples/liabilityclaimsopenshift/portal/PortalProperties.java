package org.operaton.examples.liabilityclaimsopenshift.portal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param baseUrl       absolute URL of the portal as policyholders reach it, without trailing slash
 * @param internalToken shared secret of the internal API (header {@code X-Internal-Token})
 * @param engine        the engine REST API and the technical user the portal acts as
 * @param keycloak      the realm and the portal's client in it
 */
@ConfigurationProperties("portal")
record PortalProperties(String baseUrl, String internalToken, Engine engine, Keycloak keycloak) {

    PortalProperties {
        if (internalToken == null || internalToken.isBlank()) {
            throw new IllegalStateException("portal.internal-token (PORTAL_INTERNAL_TOKEN) must be set");
        }
        baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    record Engine(String restUrl, String user, String password) {
    }

    /**
     * @param realmUrl     the realm as the portal reaches it server-side (KEYCLOAK_URL/realms/capitol); browsers may
     *                     reach Keycloak elsewhere, see {@link KeycloakClientRegistrations}
     * @param clientId     the portal's OIDC client
     * @param clientSecret its secret
     */
    record Keycloak(String realmUrl, String clientId, String clientSecret) {
    }
}
