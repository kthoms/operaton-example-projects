package org.operaton.examples.liabilityclaimsopenshift.it;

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
 * ({@code postgres/init.sql}), Keycloak on schema {@code keycloak} importing {@code keycloak/capitol-realm.json}
 * and the WildFly engine image built from {@code engine/Dockerfile} with what the build staged; optionally the
 * portal image built from {@code portal/Dockerfile}.
 *
 * <p>The build passes {@code example.root} (the example's directory), {@code engine.artifacts} and
 * {@code portal.artifacts} (the staged artifacts, relative to it: {@code engine/target/docker} for Maven,
 * {@code engine/build/docker} for Gradle, the same for the portal) as system properties.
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

    final Network network = Network.newNetwork();

    @SuppressWarnings("resource")
    final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
        .withNetwork(network).withNetworkAliases("postgres")
        .withDatabaseName(DATABASE).withUsername("postgres").withPassword("postgres")
        .withCopyFileToContainer(MountableFile.forClasspathResource("postgres/init.sql"),
            "/docker-entrypoint-initdb.d/init.sql");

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

    final List<GenericContainer<?>> engines = new ArrayList<>();

    /** The portal container, once started with {@link #withPortal()}. */
    GenericContainer<?> portal;

    private final Map<String, String> engineEnv = new LinkedHashMap<>();
    private int engineReplicas = 1;
    private boolean withPortal;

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

    CapitolStack start() {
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
        return this;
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

    @Override
    public void close() {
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
