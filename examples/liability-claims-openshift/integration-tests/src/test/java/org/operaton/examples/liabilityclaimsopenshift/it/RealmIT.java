package org.operaton.examples.liabilityclaimsopenshift.it;

import io.restassured.RestAssured;
import io.restassured.path.json.JsonPath;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the contract of {@code keycloak/capitol-realm.json}: the users and groups of the shared names table,
 * the groups claim, the engine identity-service account and the staff-only admission of the Flowset clients.
 */
@Testcontainers
class RealmIT {

    static final String REALM = "capitol";

    static final Network NET = Network.newNetwork();

    @Container
    @SuppressWarnings({"rawtypes", "resource"})
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
        .withNetwork(NET).withNetworkAliases("postgres")
        .withDatabaseName("keycloak").withUsername("keycloak").withPassword("keycloak");

    @Container
    @SuppressWarnings({"rawtypes", "resource"})
    static GenericContainer<?> keycloak = new GenericContainer<>("quay.io/keycloak/keycloak:26.6.3")
        .withNetwork(NET).withNetworkAliases("keycloak")
        .dependsOn(postgres)
        .withCommand("start-dev", "--import-realm")
        .withEnv("KC_DB", "postgres")
        .withEnv("KC_DB_URL", "jdbc:postgresql://postgres:5432/keycloak")
        .withEnv("KC_DB_USERNAME", "keycloak").withEnv("KC_DB_PASSWORD", "keycloak")
        .withCopyFileToContainer(MountableFile.forHostPath(realmFile()), "/opt/keycloak/data/import/capitol-realm.json")
        .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", "admin")
        .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", "admin")
        .withEnv("KC_HOSTNAME_STRICT", "false")
        .withEnv("KC_HTTP_ENABLED", "true")
        .withExposedPorts(8080)
        .waitingFor(Wait.forHttp("/realms/" + REALM).forPort(8080)
            .withStartupTimeout(Duration.ofMinutes(3)));

    /** Resolves the realm file from a Maven module dir, the example root or the repository root (Gradle). */
    static Path realmFile() {
        Path cwd = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        for (Path candidate : List.of(
            cwd.resolve("../keycloak/capitol-realm.json"),
            cwd.resolve("keycloak/capitol-realm.json"),
            cwd.resolve("examples/liability-claims-openshift/keycloak/capitol-realm.json"))) {
            if (Files.exists(candidate)) {
                return candidate.normalize();
            }
        }
        throw new IllegalStateException("keycloak/capitol-realm.json not found from " + cwd);
    }

    static String base() {
        return "http://" + keycloak.getHost() + ":" + keycloak.getMappedPort(8080) + "/realms/" + REALM;
    }

    /** Password grant with scope openid; returns the token response. */
    static JsonPath passwordGrant(String clientId, String clientSecret, String user, String password) {
        return given().formParam("grant_type", "password").formParam("scope", "openid")
            .formParam("client_id", clientId).formParam("client_secret", clientSecret)
            .formParam("username", user).formParam("password", password)
            .when().post(base() + "/protocol/openid-connect/token")
            .then().statusCode(200).extract().jsonPath();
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

    static final String DENY_MESSAGE = "nur Mitarbeitenden der Capitol Versicherung AG";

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
    void flowsetClientsAdmitStaffButNotPolicyholders() throws Exception {
        for (String client : List.of("flowset-control", "flowset-tasklist")) {
            Login staff = browserLogin(client, "bheisterkamp", "capitol");
            assertThat(staff.location()).as("staff login at %s", client).contains("code=");
            Login holder = browserLogin(client, "pwagner", "capitol");
            assertThat(holder.status()).as("policyholder login at %s", client).isEqualTo(401);
            assertThat(holder.location()).isNull();
            assertThat(holder.body()).contains(DENY_MESSAGE);
        }
        // The portal admits policyholders.
        assertThat(browserLogin("capitol-portal", "pwagner", "capitol").location()).contains("code=");
    }

    @Test
    void portalSsoSessionDoesNotAdmitPolicyholderToFlowset() throws Exception {
        Login portal = browserLogin("capitol-portal", "pwagner", "capitol");
        assertThat(portal.location()).contains("code=");
        assertThat(portal.sessionCookies()).contains("KEYCLOAK_IDENTITY");
        for (String client : List.of("flowset-control", "flowset-tasklist")) {
            HttpResponse<String> replay = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
                .send(HttpRequest.newBuilder(URI.create(authUrl(client))).header("Cookie", portal.sessionCookies()).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(replay.headers().firstValue("Location").orElse("")).as("SSO replay at %s", client).doesNotContain("code=");
            assertThat(replay.body()).as("SSO replay at %s", client).contains(DENY_MESSAGE);
        }
    }

    @Test
    void flowsetClientsRefusePasswordGrant() {
        for (String client : List.of("flowset-control", "flowset-tasklist")) {
            given().formParam("grant_type", "password").formParam("client_id", client)
                .formParam("client_secret", client + "-secret").formParam("username", "bheisterkamp").formParam("password", "capitol")
                .when().post(base() + "/protocol/openid-connect/token")
                .then().statusCode(400).body("error", org.hamcrest.Matchers.equalTo("unauthorized_client"));
        }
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
