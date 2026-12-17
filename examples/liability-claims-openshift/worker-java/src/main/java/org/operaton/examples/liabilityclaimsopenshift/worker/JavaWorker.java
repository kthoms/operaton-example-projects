package org.operaton.examples.liabilityclaimsopenshift.worker;

import org.operaton.bpm.client.ExternalTaskClient;
import org.operaton.bpm.client.task.ExternalTask;
import org.operaton.bpm.client.task.ExternalTaskHandler;
import org.operaton.bpm.client.task.ExternalTaskService;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Plain-Java external task worker of the Capitol claim process: {@code policy-lookup}, {@code mail-send} and
 * {@code payment-instruct}. A failing handler reports the failure with 3 attempts and a back-off of 10 seconds;
 * the engine opens an incident when they are used up. Configuration from the environment: ENGINE_REST_URL,
 * ENGINE_USER, ENGINE_PASSWORD, PORTAL_INTERNAL_URL, PORTAL_INTERNAL_TOKEN, SMTP_HOST, SMTP_PORT, MAIL_FROM, RETRY_BACKOFF_MS (default 10000).
 */
public final class JavaWorker {

    static final int ATTEMPTS = 3;
    static final long DEFAULT_RETRY_TIMEOUT_MILLIS = 10_000;
    /** Back-off between attempts; RETRY_BACKOFF_MS overrides the default of 10 s (the ITs use a short one). */
    static final long RETRY_TIMEOUT_MILLIS = Long.parseLong(env("RETRY_BACKOFF_MS", Long.toString(DEFAULT_RETRY_TIMEOUT_MILLIS)));
    static final long LOCK_DURATION_MILLIS = 30_000;

    private JavaWorker() {
    }

    public static void main(String[] args) {
        String engineUrl = env("ENGINE_REST_URL", "http://localhost:8080/engine-rest");
        String user = env("ENGINE_USER", "worker-service");
        String password = require("ENGINE_PASSWORD");
        PortalClient portal = new PortalClient(env("PORTAL_INTERNAL_URL", "http://portal:8080"),
            require("PORTAL_INTERNAL_TOKEN"));
        SmtpMailSender mail = new SmtpMailSender(env("SMTP_HOST", "mailpit"), Integer.parseInt(env("SMTP_PORT", "1025")),
            env("MAIL_FROM", "schaden@capitol-versicherung.example"));
        start(engineUrl, user, password, portal, mail);
        System.out.println("JavaWorker started (engine " + engineUrl + ")");
    }

    /** Subscribes the three topics; returns the client (close it to stop). */
    public static ExternalTaskClient start(String engineUrl, String user, String password, PortalClient portal,
                                           SmtpMailSender mail) {
        String basic = Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        ExternalTaskClient client = ExternalTaskClient.create()
            .baseUrl(engineUrl)
            .addInterceptor(request -> request.addHeader("Authorization", "Basic " + basic))
            .asyncResponseTimeout(10_000)
            .build();
        subscribe(client, PolicyLookupHandler.TOPIC, new PolicyLookupHandler(portal));
        subscribe(client, MailSendHandler.TOPIC, new MailSendHandler(mail));
        subscribe(client, PaymentInstructHandler.TOPIC, new PaymentInstructHandler(portal));
        return client;
    }

    private static void subscribe(ExternalTaskClient client, String topic, ExternalTaskHandler handler) {
        client.subscribe(topic).lockDuration(LOCK_DURATION_MILLIS).handler((task, service) -> {
            try {
                handler.execute(task, service);
            } catch (RuntimeException e) {
                fail(task, service, e);
            }
        }).open();
    }

    private static void fail(ExternalTask task, ExternalTaskService service, RuntimeException e) {
        int retries = task.getRetries() == null ? ATTEMPTS - 1 : task.getRetries() - 1;
        System.err.println("Task " + task.getTopicName() + " of " + task.getBusinessKey() + " failed (" + retries
            + " retries left): " + e);
        service.handleFailure(task, e.getMessage() == null ? e.toString() : e.getMessage(),
            stackTrace(e), retries, RETRY_TIMEOUT_MILLIS);
    }

    private static String stackTrace(Throwable e) {
        java.io.StringWriter out = new java.io.StringWriter();
        e.printStackTrace(new java.io.PrintWriter(out));
        return out.toString();
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String require(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Environment variable " + name + " is not set");
        }
        return value;
    }
}
