package org.operaton.examples.liabilityclaimsopenshift.it;

import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Volume;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Capitol stack the ITs run against: one network, PostgreSQL 16 with the schemas of every service
 * ({@code postgres/init-schemas.sh}, the script the OpenShift StatefulSet runs too), Keycloak on schema {@code keycloak} importing {@code keycloak/capitol-realm.json}
 * and the WildFly engine image built from {@code engine/Dockerfile} with what the build staged; optionally the
 * portal image built from {@code portal/Dockerfile}, Mailpit, the Java worker built from
 * {@code worker-java/Dockerfile}, the Bash worker built from {@code worker-bash/Dockerfile} and, started on demand by
 * the {@code llm} tests only, Ollama.
 *
 * <p>The build passes {@code example.root} (the example's directory), {@code engine.artifacts} and
 * {@code portal.artifacts} and {@code worker.artifacts} (the staged artifacts, relative to it: {@code engine/target/docker} for Maven,
 * {@code engine/build/docker} for Gradle, the same for the portal and the worker) as system properties.
 */
final class CapitolStack implements AutoCloseable {

    static final String REALM = "capitol";
    static final String DATABASE = "capitol";

    /** The value of PORTAL_INTERNAL_TOKEN of the portal container. */
    static final String PORTAL_TOKEN = "capitol-internal-token";

    /** The portal's own base URL: the realm registers {@code http://localhost:8080/*} as a redirect URI of the client. */
    static final String PORTAL_BASE_URL = "http://localhost:8080";

    static final Path EXAMPLE_ROOT = Paths.get(requiredProperty("example.root")).toAbsolutePath().normalize();

    /** Built once per test JVM; every engine container of every stack runs this image. */
    private static ImageFromDockerfile engineImage;
    private static ImageFromDockerfile portalImage;
    private static ImageFromDockerfile workerImage;
    private static ImageFromDockerfile bashWorkerImage;

    /** The vision model of the photo check, as pulled into the Ollama container and named in LLM_VISION_MODEL. */
    static final String VISION_MODEL = "qwen2.5vl:3b";

    /** The text model of the classification, as pulled into the Ollama container and named in LLM_TEXT_MODEL. */
    static final String TEXT_MODEL = "qwen2.5:3b";

    /** Pinned Ollama release; the models live in a named volume so that they are downloaded once, not per run. */
    static final String OLLAMA_IMAGE = "ollama/ollama:0.40.23";
    static final String OLLAMA_MODELS_VOLUME = "capitol-ollama-models";

    final Network network = Network.newNetwork();

    @SuppressWarnings("resource")
    final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16.16-alpine")
        .withNetwork(network).withNetworkAliases("postgres")
        .withDatabaseName(DATABASE).withUsername("postgres").withPassword("postgres")
        .withEnv("OPERATON_DB_PASSWORD", "operaton").withEnv("KEYCLOAK_DB_PASSWORD", "keycloak")
        .withEnv("FLOWSET_DB_PASSWORD", "flowset").withEnv("PORTAL_DB_PASSWORD", "portal")
        .withCopyFileToContainer(
            MountableFile.forHostPath(existing(EXAMPLE_ROOT.resolve("postgres/init-schemas.sh")), 0755),
            "/docker-entrypoint-initdb.d/init-schemas.sh");

    @SuppressWarnings("resource")
    final GenericContainer<?> keycloak = new GenericContainer<>("quay.io/keycloak/keycloak:26.6.3")
        .withNetwork(network).withNetworkAliases("keycloak")
        .dependsOn(postgres)
        .withCommand("start-dev", "--import-realm")
        .withEnv("KC_DB", "postgres")
        .withEnv("KC_DB_URL", "jdbc:postgresql://postgres:5432/" + DATABASE)
        .withEnv("KC_DB_SCHEMA", "keycloak")
        .withEnv("KC_DB_USERNAME", "keycloak").withEnv("KC_DB_PASSWORD", "keycloak")
        .withCopyFileToContainer(MountableFile.forHostPath(existing(EXAMPLE_ROOT.resolve("keycloak/capitol-realm.json"))),
            "/opt/keycloak/data/import/capitol-realm.json")
        .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", "admin")
        .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", "admin")
        .withEnv("KC_HOSTNAME_STRICT", "false")
        .withEnv("KC_HTTP_ENABLED", "true")
        .withExposedPorts(8080)
        .waitingFor(Wait.forHttp("/realms/" + REALM).forPort(8080)
            .withStartupTimeout(Duration.ofMinutes(3)));

    /** Keycloak's frontend URL on OpenShift: the issuer and the browser endpoints (its Route). */
    static final String OPENSHIFT_KEYCLOAK_FRONTEND = "https://keycloak.apps-crc.testing";

    /** Keycloak's fixed frontend URL once set with {@link #withKeycloakFrontend(String)}, otherwise null. */
    String keycloakFrontend;

    final List<GenericContainer<?>> engines = new ArrayList<>();

    /** The portal container, once started with {@link #withPortal()}. */
    GenericContainer<?> portal;

    /** Mailpit (SMTP on 1025 as {@code mailpit} in the network, API on 8025), once started with {@link #withJavaWorker()}. */
    GenericContainer<?> mailpit;

    /** The Java worker container, once started with {@link #withJavaWorker()}. */
    GenericContainer<?> javaWorker;

    /** The Bash worker container, once started with {@link #withBashWorker()}. */
    GenericContainer<?> bashWorker;

    /** Ollama (as {@code ollama} in the network), once {@link #startOllama()} was called by an llm test. */
    GenericContainer<?> ollama;

    private final Map<String, String> engineEnv = new LinkedHashMap<>();
    private int engineReplicas = 1;
    private boolean withPortal;
    private boolean withJavaWorker;
    private boolean withBashWorker;
    private boolean engineUsesOllama;

    /**
     * Runs Keycloak with the hostname setup of the OpenShift deployment ({@code openshift/base/keycloak.yaml}): the
     * issuer and the browser endpoints are always {@code frontend}, the back channel answers on the address it is
     * asked on, so the engine and the portal keep using {@code http://keycloak:8080}. {@link PortalBrowser} reaches
     * the frontend like the OpenShift router does (plain HTTP with X-Forwarded headers).
     */
    CapitolStack withKeycloakFrontend(String frontend) {
        keycloakFrontend = frontend;
        keycloak.withEnv("KC_HOSTNAME", frontend)
            .withEnv("KC_HOSTNAME_BACKCHANNEL_DYNAMIC", "true")
            .withEnv("KC_PROXY_HEADERS", "xforwarded");
        return this;
    }

    /** Sets an environment variable of every engine container, e.g. {@code OLLAMA_BASE_URL}. */
    CapitolStack withEngineEnv(String name, String value) {
        engineEnv.put(name, value);
        return this;
    }

    /** Number of engine containers sharing the database, started concurrently; 0 starts no engine. */
    CapitolStack withEngineReplicas(int replicas) {
        engineReplicas = replicas;
        return this;
    }

    /** Starts the portal container (wired to the stack's PostgreSQL, Keycloak and first engine). */
    CapitolStack withPortal() {
        withPortal = true;
        return this;
    }

    /** Starts Mailpit and the Java worker (wired to the first engine, the portal and Mailpit); implies the portal. */
    CapitolStack withJavaWorker() {
        withPortal = true;
        withJavaWorker = true;
        return this;
    }

    /**
     * Starts the Bash worker (photo check; wired to the first engine and the portal); implies the portal. It always
     * points at {@code http://ollama:11434/v1}: without {@link #startOllama()} that host does not exist, which the
     * tests without a valid image never notice because the handler does not call it for them.
     */
    CapitolStack withBashWorker() {
        withPortal = true;
        withBashWorker = true;
        return this;
    }

    /**
     * Makes the engine use the stack's Ollama for the classification: {@link #start()} starts Ollama and pulls
     * {@link #TEXT_MODEL} before the engines, which are configured with {@code OLLAMA_BASE_URL} pointing at it.
     */
    CapitolStack withOllamaForEngine() {
        engineUsesOllama = true;
        withEngineEnv("OLLAMA_BASE_URL", "http://ollama:11434/v1");
        withEngineEnv("LLM_TEXT_MODEL", TEXT_MODEL);
        return this;
    }

    CapitolStack start() {
        if (engineUsesOllama) {
            try {
                startOllama(TEXT_MODEL);
            } catch (Exception e) {
                throw new IllegalStateException("Could not start Ollama with " + TEXT_MODEL, e);
            }
        }
        postgres.start();
        keycloak.start();
        for (int i = 0; i < engineReplicas; i++) {
            engines.add(engine(i));
        }
        // Concurrently, like the replicas of a Deployment rolling out against an empty database.
        Startables.deepStart(engines).join();
        engines.forEach(CapitolStack::requireCleanStart);
        if (withPortal) {
            portal = portal();
            portal.start();
        }
        if (withJavaWorker) {
            mailpit = mailpit();
            mailpit.start();
            javaWorker = javaWorker();
            javaWorker.start();
        }
        if (withBashWorker) {
            bashWorker = bashWorker();
            bashWorker.start();
        }
        return this;
    }

    /**
     * Starts Ollama in the network (once) and pulls {@code models} (a no-op for those already in the models volume).
     * Only the {@code llm} tests call this; the first call downloads the models, which takes minutes.
     */
    @SuppressWarnings("resource")
    synchronized void startOllama(String... models) throws Exception {
        if (ollama != null) {
            pull(ollama, models);
            return;
        }
        GenericContainer<?> container = new GenericContainer<>(OLLAMA_IMAGE)
            .withNetwork(network).withNetworkAliases("ollama")
            .withExposedPorts(11434)
            .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
                .withBinds(new Bind(OLLAMA_MODELS_VOLUME, new Volume("/root/.ollama"))))
            .waitingFor(Wait.forHttp("/").forPort(11434).withStartupTimeout(Duration.ofMinutes(2)));
        boolean ready = false;
        try {
            container.start();
            pull(container, models);
            ready = true;
        } finally {
            if (!ready) {
                container.stop();
            }
        }
        ollama = container;
    }

    private static void pull(GenericContainer<?> container, String... models) throws Exception {
        for (String model : models) {
            var pull = container.execInContainer("ollama", "pull", model);
            if (pull.getExitCode() != 0) {
                throw new IllegalStateException("ollama pull " + model + " failed: " + pull.getStderr());
            }
        }
    }

    /** Starts one more engine container on the running stack; returns its index. */
    int startEngine() {
        GenericContainer<?> engine = engine(engines.size());
        engines.add(engine);
        engine.start();
        requireCleanStart(engine);
        return engines.size() - 1;
    }

    String engineLogs(int index) {
        return engines.get(index).getLogs();
    }

    private static void requireCleanStart(GenericContainer<?> engine) {
        String log = engine.getLogs();
        if (log.contains("WFLYSRV0026")) {
            throw new IllegalStateException("Engine " + engine.getNetworkAliases() + " started with errors:\n" + log);
        }
    }

    String keycloakUrl() {
        return "http://" + keycloak.getHost() + ":" + keycloak.getMappedPort(8080);
    }

    /** Base URL of the REST API of engine container {@code index}. */
    String engineRestUrl(int index) {
        GenericContainer<?> engine = engines.get(index);
        return "http://" + engine.getHost() + ":" + engine.getMappedPort(8080) + "/engine-rest";
    }

    String engineRestUrl() {
        return engineRestUrl(0);
    }

    /** The portal as reachable from the test JVM (the mapped port). */
    String portalUrl() {
        return "http://" + portal.getHost() + ":" + portal.getMappedPort(8080);
    }

    /** The Mailpit API as reachable from the test JVM. */
    String mailpitUrl() {
        return "http://" + mailpit.getHost() + ":" + mailpit.getMappedPort(8025);
    }

    @Override
    public void close() {
        if (bashWorker != null) {
            bashWorker.stop();
        }
        if (ollama != null) {
            ollama.stop();
        }
        if (javaWorker != null) {
            javaWorker.stop();
        }
        if (mailpit != null) {
            mailpit.stop();
        }
        if (portal != null) {
            portal.stop();
        }
        engines.forEach(GenericContainer::stop);
        keycloak.stop();
        postgres.stop();
        network.close();
    }

    @SuppressWarnings("resource")
    private GenericContainer<?> engine(int index) {
        GenericContainer<?> engine = new GenericContainer<>(engineImage())
            .withNetwork(network).withNetworkAliases("engine-" + index)
            .dependsOn(postgres, keycloak)
            .withEnv("DB_URL", "jdbc:postgresql://postgres:5432/" + DATABASE + "?currentSchema=operaton")
            .withEnv("DB_USER", "operaton").withEnv("DB_PASSWORD", "operaton")
            .withEnv("KEYCLOAK_URL", "http://keycloak:8080")
            .withEnv("KEYCLOAK_CLIENT_SECRET", "operaton-identity-secret")
            .withEnv(engineEnv)
            .withExposedPorts(8080)
            // WFLYSRV0025: started; WFLYSRV0026: started with errors (a failed deployment), rejected by requireCleanStart.
            .waitingFor(Wait.forLogMessage(".*WFLYSRV002[56].*", 1).withStartupTimeout(Duration.ofMinutes(5)));
        return engine;
    }

    /**
     * The portal talks to Keycloak and the first engine inside the network. Its issuer URL is Keycloak's
     * in-network address, which the browser of a user could not reach; the tests that log in rewrite it.
     */
    @SuppressWarnings("resource")
    private GenericContainer<?> portal() {
        if (engines.isEmpty()) {
            throw new IllegalStateException("The portal needs an engine");
        }
        return new GenericContainer<>(portalImage())
            .withNetwork(network).withNetworkAliases("portal")
            .withEnv("DB_URL", "jdbc:postgresql://postgres:5432/" + DATABASE + "?currentSchema=portal")
            .withEnv("DB_USER", "portal").withEnv("DB_PASSWORD", "portal")
            .withEnv("KEYCLOAK_URL", "http://keycloak:8080")
            .withEnv("ENGINE_REST_URL", "http://engine-0:8080/engine-rest")
            .withEnv("ENGINE_USER", "portal-service").withEnv("ENGINE_PASSWORD", "capitol")
            .withEnv("PORTAL_INTERNAL_TOKEN", PORTAL_TOKEN)
            .withEnv("PORTAL_BASE_URL", PORTAL_BASE_URL)
            .withExposedPorts(8080)
            .waitingFor(Wait.forLogMessage(".*Started PortalApplication.*", 1).withStartupTimeout(Duration.ofMinutes(3)));
    }

    @SuppressWarnings("resource")
    private GenericContainer<?> mailpit() {
        return new GenericContainer<>("axllent/mailpit:v1.35.1")
            .withNetwork(network).withNetworkAliases("mailpit")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/api/v1/info").forPort(8025).withStartupTimeout(Duration.ofMinutes(1)));
    }

    /** The Java worker talks to the first engine as worker-service, to the portal's internal API and to Mailpit. */
    @SuppressWarnings("resource")
    private GenericContainer<?> javaWorker() {
        return new GenericContainer<>(workerImage())
            .withNetwork(network).withNetworkAliases("worker-java")
            .withEnv("ENGINE_REST_URL", "http://engine-0:8080/engine-rest")
            .withEnv("ENGINE_USER", "worker-service").withEnv("ENGINE_PASSWORD", "capitol")
            .withEnv("PORTAL_INTERNAL_URL", "http://portal:8080")
            .withEnv("PORTAL_INTERNAL_TOKEN", PORTAL_TOKEN)
            .withEnv("SMTP_HOST", "mailpit").withEnv("SMTP_PORT", "1025")
            // Short back-off so that the failure-path IT exhausts the 3 attempts quickly (production default: 10 s).
            .withEnv("RETRY_BACKOFF_MS", "500")
            .waitingFor(Wait.forLogMessage(".*JavaWorker started.*", 1).withStartupTimeout(Duration.ofMinutes(1)));
    }

    /** The Bash worker talks to the first engine as worker-service, to the portal's internal API and (llm tests) to Ollama. */
    @SuppressWarnings("resource")
    private GenericContainer<?> bashWorker() {
        return new GenericContainer<>(bashWorkerImage())
            .withNetwork(network).withNetworkAliases("worker-bash")
            .withEnv("ENGINE_REST_URL", "http://engine-0:8080/engine-rest")
            .withEnv("ENGINE_USER", "worker-service").withEnv("ENGINE_PASSWORD", "capitol")
            .withEnv("PORTAL_INTERNAL_URL", "http://portal:8080")
            .withEnv("PORTAL_INTERNAL_TOKEN", PORTAL_TOKEN)
            .withEnv("OLLAMA_BASE_URL", "http://ollama:11434/v1")
            .withEnv("LLM_VISION_MODEL", VISION_MODEL)
            // Short back-off and long-poll so that a failing task is retried (and a waiting fetch ends) quickly.
            .withEnv("ETC_RETRY_TIMEOUT", "500").withEnv("ETC_ASYNC_RESPONSE_TIMEOUT", "5000")
            // A cap below two test photos, so that PhotoCheckIT sees the second one skipped (production: 16 MiB).
            .withEnv("PHOTO_CHECK_MAX_BYTES", "16")
            .waitingFor(Wait.forLogMessage(".*Bash worker started.*", 1).withStartupTimeout(Duration.ofMinutes(1)));
    }

    // withDockerfilePath is deprecated in favor of withDockerfile(Path), which makes the Dockerfile's directory the
    // build context; the engine image is built with the example root as context.
    @SuppressWarnings("deprecation")
    private static synchronized ImageFromDockerfile engineImage() {
        if (engineImage == null) {
            Path engineDir = existing(EXAMPLE_ROOT.resolve("engine"));
            String artifacts = requiredProperty("engine.artifacts");
            existing(EXAMPLE_ROOT.resolve(artifacts));
            // Build context = the example root, as with "docker build -f engine/Dockerfile ." there; only engine/ is sent.
            engineImage = new ImageFromDockerfile()
                .withFileFromPath("engine", engineDir)
                .withDockerfilePath("engine/Dockerfile")
                .withBuildArg("ARTIFACTS", artifacts);
        }
        return engineImage;
    }

    // Build context = the example root, as with "docker build -f portal/Dockerfile ." there; only the Dockerfile and
    // the staged jar are sent.
    @SuppressWarnings("deprecation")
    private static synchronized ImageFromDockerfile portalImage() {
        if (portalImage == null) {
            String artifacts = requiredProperty("portal.artifacts");
            portalImage = new ImageFromDockerfile()
                .withFileFromPath("portal/Dockerfile", existing(EXAMPLE_ROOT.resolve("portal/Dockerfile")))
                .withFileFromPath(artifacts + "/portal.jar", existing(EXAMPLE_ROOT.resolve(artifacts + "/portal.jar")))
                .withDockerfilePath("portal/Dockerfile")
                .withBuildArg("ARTIFACTS", artifacts);
        }
        return portalImage;
    }

    // Build context = the example root, as with "docker build -f worker-java/Dockerfile ." there; only the Dockerfile,
    // the staged jar and lib/ are sent.
    @SuppressWarnings("deprecation")
    private static synchronized ImageFromDockerfile workerImage() {
        if (workerImage == null) {
            String artifacts = requiredProperty("worker.artifacts");
            workerImage = new ImageFromDockerfile()
                .withFileFromPath("worker-java/Dockerfile", existing(EXAMPLE_ROOT.resolve("worker-java/Dockerfile")))
                .withFileFromPath(artifacts + "/worker.jar", existing(EXAMPLE_ROOT.resolve(artifacts + "/worker.jar")))
                .withFileFromPath(artifacts + "/lib", existing(EXAMPLE_ROOT.resolve(artifacts + "/lib")))
                .withDockerfilePath("worker-java/Dockerfile")
                .withBuildArg("ARTIFACTS", artifacts);
        }
        return workerImage;
    }

    // Build context = the example root, as with "docker build -f worker-bash/Dockerfile ." there; only worker-bash/ is sent.
    @SuppressWarnings("deprecation")
    private static synchronized ImageFromDockerfile bashWorkerImage() {
        if (bashWorkerImage == null) {
            bashWorkerImage = new ImageFromDockerfile()
                .withFileFromPath("worker-bash", existing(EXAMPLE_ROOT.resolve("worker-bash")))
                .withDockerfilePath("worker-bash/Dockerfile");
        }
        return bashWorkerImage;
    }

    private static Path existing(Path path) {
        if (!Files.exists(path)) {
            throw new IllegalStateException(path + " does not exist; build the example with ./mvnw verify or ./gradlew build");
        }
        return path;
    }

    private static String requiredProperty(String name) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("System property " + name + " is not set; the Maven and Gradle builds set it");
        }
        return value;
    }
}
