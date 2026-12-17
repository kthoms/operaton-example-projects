package org.operaton.examples.liabilityclaimsopenshift.it;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A minimal browser for the portal: follows redirects by hand, keeps cookies by hand (the JDK's cookie manager
 * drops Keycloak's), and logs in through Keycloak's login form.
 *
 * <p>The servers name origins the test JVM cannot reach: Keycloak's in-network address ({@code http://keycloak:8080}),
 * the portal's base URL ({@code http://localhost:8080}, which the client's redirect URIs in the realm allow) and, with
 * {@link CapitolStack#withKeycloakFrontend(String)}, Keycloak's external frontend ({@code https://...}). Requests to
 * these origins go to the mapped ports with the original Host header (the build allows that with
 * {@code jdk.httpclient.allowRestrictedHeaders=host}); the frontend is reached like the OpenShift router does it,
 * plain HTTP with X-Forwarded-Proto and X-Forwarded-Host.
 */
final class PortalBrowser {

    record Page(int status, String url, String body) {
    }

    /** A response read as bytes (a document download). */
    record Download(int status, String contentType, String contentDisposition, byte[] body) {
    }

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
        .followRedirects(HttpClient.Redirect.NEVER).build();
    private final Map<String, String> cookies = new LinkedHashMap<>();
    private final Map<String, Target> origins = new LinkedHashMap<>();

    /** Where requests to an origin really go, and whether they arrive as from the OpenShift router. */
    private record Target(String origin, boolean viaRouter) {
    }

    PortalBrowser(CapitolStack stack) {
        origins.put("http://keycloak:8080", new Target(stack.keycloakUrl(), false));
        origins.put(CapitolStack.PORTAL_BASE_URL, new Target(stack.portalUrl(), false));
        if (stack.keycloakFrontend != null) {
            origins.put(stack.keycloakFrontend, new Target(stack.keycloakUrl(), true));
        }
    }

    private static String origin(URI uri) {
        return uri.getScheme() + "://" + uri.getAuthority();
    }

    /** The URL the request goes to, for the one a user would see. */
    private URI real(URI uri) {
        Target target = origins.get(origin(uri));
        return target == null ? uri : URI.create(target.origin() + uri.toString().substring(origin(uri).length()));
    }

    Page get(String url) throws Exception {
        return send(HttpRequest.newBuilder().GET(), URI.create(url));
    }

    Download download(String url) throws Exception {
        HttpResponse<byte[]> response = exchange(HttpRequest.newBuilder().GET(), URI.create(url),
            HttpResponse.BodyHandlers.ofByteArray()).response();
        return new Download(response.statusCode(), response.headers().firstValue("Content-Type").orElse(null),
            response.headers().firstValue("Content-Disposition").orElse(null), response.body());
    }

    Page post(String url, String contentType, byte[] body) throws Exception {
        return send(HttpRequest.newBuilder().header("Content-Type", contentType)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body)), URI.create(url));
    }

    Page postForm(String url, Map<String, String> fields) throws Exception {
        StringBuilder body = new StringBuilder();
        fields.forEach((k, v) -> body.append(body.length() == 0 ? "" : "&").append(encode(k)).append('=').append(encode(v)));
        return post(url, "application/x-www-form-urlencoded", body.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** Sends the request and follows redirects. */
    private Page send(HttpRequest.Builder request, URI url) throws Exception {
        Exchange<String> exchange = exchange(request, url, HttpResponse.BodyHandlers.ofString());
        return new Page(exchange.response().statusCode(), exchange.url().toString(), exchange.response().body());
    }

    /** The last response and the URL that answered it. */
    private record Exchange<T>(HttpResponse<T> response, URI url) {
    }

    private <T> Exchange<T> exchange(HttpRequest.Builder request, URI url, HttpResponse.BodyHandler<T> body)
        throws Exception {
        HttpResponse<T> response;
        URI current = url;
        for (int hops = 0; hops < 15; hops++) {
            HttpRequest.Builder next = hops == 0 ? request : HttpRequest.newBuilder().GET();
            next.uri(real(current)).header("Accept", "text/html");
            Target target = origins.get(origin(current));
            if (target != null) {
                // The server sees the authority it is known by (issuer, redirect URI), not the mapped port.
                // Needs -Djdk.httpclient.allowRestrictedHeaders=host, set by the build.
                next.header("Host", current.getAuthority());
                if (target.viaRouter()) {
                    next.header("X-Forwarded-Proto", current.getScheme()).header("X-Forwarded-Host", current.getHost());
                }
            }
            if (!cookies.isEmpty()) {
                next.header("Cookie", String.join("; ", cookies.entrySet().stream().map(c -> c.getKey() + "=" + c.getValue()).toList()));
            }
            response = http.send(next.build(), body);
            response.headers().allValues("Set-Cookie").forEach(this::remember);
            if (response.statusCode() / 100 != 3) {
                return new Exchange<>(response, current);
            }
            current = current.resolve(response.headers().firstValue("Location").orElseThrow());
        }
        throw new IllegalStateException("Too many redirects at " + current);
    }

    private void remember(String setCookie) {
        String pair = setCookie.substring(0, setCookie.indexOf(';') < 0 ? setCookie.length() : setCookie.indexOf(';'));
        String name = pair.substring(0, pair.indexOf('='));
        String value = pair.substring(pair.indexOf('=') + 1);
        if (value.isEmpty() || setCookie.toLowerCase().contains("max-age=0")) {
            cookies.remove(name);
        } else {
            cookies.put(name, value);
        }
    }

    /** Opens the portal and logs in through Keycloak's form; returns the page the portal shows afterwards. */
    Page login(String portalUrl, String user, String password) throws Exception {
        return loginAt(portalUrl + "/claims", user, password);
    }

    /** Opens {@code pageUrl} (e.g. a link from a task form or a mail) and logs in; returns the page shown afterwards. */
    Page loginAt(String pageUrl, String user, String password) throws Exception {
        Page form = get(pageUrl);
        assertThat(form.status()).as("Keycloak login form").isEqualTo(200);
        Matcher action = Pattern.compile("action=\"([^\"]+)\"").matcher(form.body());
        assertThat(action.find()).as("login form in %s", form.body()).isTrue();
        return postForm(action.group(1).replace("&amp;", "&"),
            Map.of("username", user, "password", password, "credentialId", ""));
    }

    static String csrf(Page page) {
        Matcher m = Pattern.compile("name=\"_csrf\"\\s+value=\"([^\"]+)\"").matcher(page.body());
        assertThat(m.find()).as("CSRF token in %s", page.body()).isTrue();
        return m.group(1);
    }

    /** multipart/form-data: text fields, then files named {@code documents}. */
    Page postMultipart(String url, Map<String, String> fields, Map<String, byte[]> files, Map<String, String> types)
        throws Exception {
        String boundary = "----capitol" + System.nanoTime();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        fields.forEach((name, value) -> write(out, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name
            + "\"\r\n\r\n" + value + "\r\n"));
        files.forEach((fileName, content) -> {
            write(out, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"documents\"; filename=\"" + fileName
                + "\"\r\nContent-Type: " + types.get(fileName) + "\r\n\r\n");
            out.writeBytes(content);
            write(out, "\r\n");
        });
        write(out, "--" + boundary + "--\r\n");
        return post(url, "multipart/form-data; boundary=" + boundary, out.toByteArray());
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
