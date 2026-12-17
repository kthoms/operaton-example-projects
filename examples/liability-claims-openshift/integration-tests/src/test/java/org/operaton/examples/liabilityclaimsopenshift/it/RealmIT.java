package org.operaton.examples.liabilityclaimsopenshift.it;

import io.restassured.path.json.JsonPath;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the contract of {@code keycloak/capitol-realm.json}: the users and groups of the shared names table,
 * the groups claim, the engine identity-service account and the admission of Flowset Control (administrators only:
 * it calls the engine as {@code demo}; case handlers and the department head work in Flowset Tasklist with their own
 * credentials).
 */
class RealmIT {

    static final String REALM = CapitolStack.REALM;

    static final CapitolStack STACK = new CapitolStack().withEngineReplicas(0);

    @BeforeAll
    static void startStack() {
        STACK.start();
    }

    @AfterAll
    static void stopStack() {
        STACK.close();
    }

    static String base() {
        return STACK.keycloakUrl() + "/realms/" + REALM;
    }

    /** Password grant with scope openid; returns the token response. */
    static JsonPath passwordGrant(String clientId, String clientSecret, String user, String password) {
        return ClaimSupport.passwordGrant(STACK, clientId, clientSecret, user, password);
    }

    static List<String> groupsClaim(String user, String password) {
        String accessToken = passwordGrant("capitol-portal", "capitol-portal-secret", user, password).getString("access_token");
        return given().auth().oauth2(accessToken)
            .when().get(base() + "/protocol/openid-connect/userinfo")
            .then().statusCode(200).extract().jsonPath().getList("groups", String.class);
    }

    @Test
    void staffAndPolicyholdersCanLogIn() {
        assertThat(passwordGrant("capitol-portal", "capitol-portal-secret", "bheisterkamp", "capitol")
            .getString("access_token")).isNotBlank();
        assertThat(passwordGrant("capitol-portal", "capitol-portal-secret", "pwagner", "capitol")
            .getString("access_token")).isNotBlank();
        assertThat(passwordGrant("capitol-portal", "capitol-portal-secret", "demo", "demo")
            .getString("access_token")).isNotBlank();
    }

    @Test
    void policyholderGroupsClaimHasNoCaseHandlerGroup() {
        List<String> groups = groupsClaim("pwagner", "capitol");
        assertThat(groups).containsExactly("versicherungsnehmer");
        assertThat(groups).noneMatch(g -> g.startsWith("sb-"));
    }

    @Test
    void caseHandlerGroupsClaimIsNotAFullPath() {
        assertThat(groupsClaim("bheisterkamp", "capitol")).containsExactly("sb-sachschaden");
        assertThat(groupsClaim("bstromberg", "capitol")).containsExactly("abteilungsleitung");
        assertThat(groupsClaim("demo", "demo")).containsExactly("operaton-admin");
    }

    @Test
    void identityServiceAccountCanReadUsersAndGroups() {
        String token = given().formParam("grant_type", "client_credentials")
            .formParam("client_id", "operaton-identity-service").formParam("client_secret", "operaton-identity-secret")
            .when().post(base() + "/protocol/openid-connect/token")
            .then().statusCode(200).extract().path("access_token");
        String adminBase = base().replace("/realms/", "/admin/realms/");
        given().auth().oauth2(token).queryParam("username", "pwagner").queryParam("exact", "true")
            .when().get(adminBase + "/users")
            .then().statusCode(200).body("[0].email", org.hamcrest.Matchers.equalTo("pwagner@example.org"));
        given().auth().oauth2(token).when().get(adminBase + "/groups")
            .then().statusCode(200).body("name", org.hamcrest.Matchers.hasItems(
                "versicherungsnehmer", "abteilungsleitung", "operaton-admin", "sb-sachschaden", "sb-mietsache",
                "sb-personenschaden", "sb-schluessel-vermoegen", "sb-sonstiges", "service"));
    }

    @Test
    void identityPluginPasswordGrantWorksForTechnicalUsers() {
        // The Operaton Keycloak plugin validates engine BASIC credentials with a password grant via the identity-service client.
        assertThat(passwordGrant("operaton-identity-service", "operaton-identity-secret", "worker-service", "capitol")
            .getString("access_token")).isNotBlank();
        assertThat(passwordGrant("operaton-identity-service", "operaton-identity-secret", "portal-service", "capitol")
            .getString("access_token")).isNotBlank();
    }

    @Test
    void identityPluginPasswordGrantAdmitsStaffButNotPolicyholders() {
        // The engine checks HTTP Basic credentials with this grant, so a policyholder is refused by /engine-rest.
        assertThat(passwordGrant("operaton-identity-service", "operaton-identity-secret", "bheisterkamp", "capitol")
            .getString("access_token")).isNotBlank();
        assertThat(passwordGrant("operaton-identity-service", "operaton-identity-secret", "demo", "demo")
            .getString("access_token")).isNotBlank();
        given().formParam("grant_type", "password").formParam("scope", "openid")
            .formParam("client_id", "operaton-identity-service").formParam("client_secret", "operaton-identity-secret")
            .formParam("username", "pwagner").formParam("password", "capitol")
            .when().post(base() + "/protocol/openid-connect/token")
            .then().statusCode(org.hamcrest.Matchers.not(200))
            .body(org.hamcrest.Matchers.containsString("Kein Zugang zur Prozess-Engine."));
    }

    static final String DENY_MESSAGE = "nur den Administratoren der Capitol Versicherung AG";

    @Test
    void identityPluginEndpointsWorkWithServiceAccountToken() {
        String token = given().formParam("grant_type", "client_credentials")
            .formParam("client_id", "operaton-identity-service").formParam("client_secret", "operaton-identity-secret")
            .when().post(base() + "/protocol/openid-connect/token")
            .then().statusCode(200).extract().path("access_token");
        String adminBase = base().replace("/realms/", "/admin/realms/");
        String userId = given().auth().oauth2(token).queryParam("username", "bheisterkamp").queryParam("exact", "true")
            .when().get(adminBase + "/users").then().statusCode(200).extract().path("[0].id");
        given().auth().oauth2(token).when().get(adminBase + "/users/" + userId + "/groups")
            .then().statusCode(200).body("name", org.hamcrest.Matchers.contains("sb-sachschaden"));
        String groupId = given().auth().oauth2(token).queryParam("search", "sb-sachschaden")
            .when().get(adminBase + "/groups").then().statusCode(200).extract().path("[0].id");
        given().auth().oauth2(token).when().get(adminBase + "/groups/" + groupId + "/members")
            .then().statusCode(200).body("username", org.hamcrest.Matchers.contains("bheisterkamp"));
    }

    @Test
    void flowsetControlAdmitsOnlyAdministrators() throws Exception {
        Login admin = browserLogin("flowset-control", "demo", "demo");
        assertThat(admin.location()).as("administrator login at flowset-control").contains("code=");
        for (String user : List.of("bheisterkamp", "bstromberg", "pwagner")) {
            Login refused = browserLogin("flowset-control", user, "capitol");
            assertThat(refused.status()).as("%s at flowset-control", user).isEqualTo(401);
            assertThat(refused.location()).isNull();
            assertThat(refused.body()).contains(DENY_MESSAGE);
        }
        // Positive controls: the same staff credentials are valid (engine identity check), the portal admits policyholders.
        assertThat(passwordGrant("operaton-identity-service", "operaton-identity-secret", "bheisterkamp", "capitol")
            .getString("access_token")).isNotBlank();
        assertThat(browserLogin("capitol-portal", "pwagner", "capitol").location()).contains("code=");
    }

    @Test
    void flowsetTasklistHasNoClient() {
        // Tasklist sends the user's HTTP Basic credentials to the engine; the realm has no client for it.
        given().formParam("grant_type", "client_credentials").formParam("client_id", "flowset-tasklist")
            .formParam("client_secret", "flowset-tasklist-secret")
            .when().post(base() + "/protocol/openid-connect/token")
            .then().statusCode(401).body("error", org.hamcrest.Matchers.equalTo("invalid_client"));
    }

    @Test
    void portalSsoSessionDoesNotAdmitToFlowsetControl() throws Exception {
        for (String user : List.of("pwagner", "bheisterkamp")) {
            Login portal = browserLogin("capitol-portal", user, "capitol");
            assertThat(portal.location()).contains("code=");
            assertThat(portal.sessionCookies()).contains("KEYCLOAK_IDENTITY");
            HttpResponse<String> replay = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
                .send(HttpRequest.newBuilder(URI.create(authUrl("flowset-control"))).header("Cookie", portal.sessionCookies())
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(replay.headers().firstValue("Location").orElse("")).as("SSO replay of %s", user).doesNotContain("code=");
            assertThat(replay.body()).as("SSO replay of %s", user).contains(DENY_MESSAGE);
        }
    }

    @Test
    void flowsetControlRefusesPasswordGrant() {
        given().formParam("grant_type", "password").formParam("client_id", "flowset-control")
            .formParam("client_secret", "flowset-control-secret").formParam("username", "demo").formParam("password", "demo")
            .when().post(base() + "/protocol/openid-connect/token")
            .then().statusCode(400).body("error", org.hamcrest.Matchers.equalTo("unauthorized_client"));
    }

    record Login(int status, String location, String body, String sessionCookies) { }

    static String redirectFor(String clientId) {
        return clientId.startsWith("flowset-")
            ? "https://" + clientId.substring("flowset-".length()) + ".apps-crc.testing/callback"
            : "https://portal.apps-crc.testing/callback";
    }

    static String authUrl(String clientId) {
        return base() + "/protocol/openid-connect/auth?client_id=" + clientId + "&response_type=code&scope=openid&redirect_uri="
            + URLEncoder.encode(redirectFor(clientId), StandardCharsets.UTF_8);
    }

    static String cookieHeader(HttpResponse<?> response) {
        return response.headers().allValues("Set-Cookie").stream()
            .map(c -> c.substring(0, c.indexOf(';'))).collect(java.util.stream.Collectors.joining("; "));
    }

    /** Runs the browser login form; Keycloak's cookies are forwarded by hand because the JDK CookieManager drops them. */
    static Login browserLogin(String clientId, String user, String password) throws Exception {
        HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        HttpResponse<String> form = http.send(HttpRequest.newBuilder(URI.create(authUrl(clientId))).GET().build(),
            HttpResponse.BodyHandlers.ofString());
        assertThat(form.statusCode()).as("login form for %s", clientId).isEqualTo(200);
        String cookies = cookieHeader(form);
        Matcher m = Pattern.compile("action=\"([^\"]+)\"").matcher(form.body());
        assertThat(m.find()).isTrue();
        String action = m.group(1).replace("&amp;", "&");
        String body = "username=" + URLEncoder.encode(user, StandardCharsets.UTF_8)
            + "&password=" + URLEncoder.encode(password, StandardCharsets.UTF_8) + "&credentialId=";
        HttpResponse<String> result = http.send(HttpRequest.newBuilder(URI.create(action))
            .header("Content-Type", "application/x-www-form-urlencoded").header("Cookie", cookies)
            .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        return new Login(result.statusCode(), result.headers().firstValue("Location").orElse(null), result.body(),
            cookieHeader(result));
    }
}
