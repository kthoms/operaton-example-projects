package org.operaton.examples.liabilityclaimsopenshift.portal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param baseUrl       absolute URL of the portal as policyholders reach it, without trailing slash
 * @param internalToken shared secret of the internal API (header {@code X-Internal-Token})
 * @param engine        the engine REST API and the technical user the portal acts as
 */
@ConfigurationProperties("portal")
record PortalProperties(String baseUrl, String internalToken, Engine engine) {

    PortalProperties {
        if (internalToken == null || internalToken.isBlank()) {
            throw new IllegalStateException("portal.internal-token (PORTAL_INTERNAL_TOKEN) must be set");
        }
        baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    record Engine(String restUrl, String user, String password) {
    }
}
