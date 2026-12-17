plugins {
    java
}

group = "org.operaton.examples"
version = "0.1.0-SNAPSHOT"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

repositories { mavenCentral() }

// Versions are declared per module so the module builds the same under the repository-root
// settings and the example's own settings.
val testcontainersVersion = "1.21.3"
val junitVersion = "5.11.4"
val assertjVersion = "3.27.3"
val restAssuredVersion = "5.5.0"
val awaitilityVersion = "4.2.2"

// ":" in the example's own build, ":examples:liability-claims-openshift" from the repository root.
val example = project.parent!!.path.removeSuffix(":")

dependencies {
    // The worker image is built from the jar and lib/ that module stages; its PaymentInstructHandler and
    // PortalClient also run the payment step in JavaWorkerIT.
    testImplementation(project("$example:worker-java"))
    testImplementation(platform("org.testcontainers:testcontainers-bom:$testcontainersVersion"))
    testImplementation("org.junit.jupiter:junit-jupiter:$junitVersion")
    testImplementation("org.assertj:assertj-core:$assertjVersion")
    testImplementation("org.awaitility:awaitility:$awaitilityVersion")
    testImplementation("org.testcontainers:testcontainers")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testImplementation("io.rest-assured:rest-assured:$restAssuredVersion")
    testRuntimeOnly("org.slf4j:slf4j-simple:2.0.17")
    // Gradle 9+ requires junit-platform-launcher on the test runtime classpath
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    // The llm tests (Ollama and a vision model) run only with -Pllm, and then they are the only ones, as with
    // Maven's "-Pllm".
    useJUnitPlatform {
        if (project.hasProperty("llm")) includeTags("llm") else excludeTags("llm")
    }
    // The ITs run the engine and portal images built from what those modules stage.
    dependsOn("$example:engine:stageEngine", "$example:portal:bootJar", "$example:worker-java:stageWorker")
    inputs.dir(projectDir.parentFile.resolve("engine")).withPropertyName("engineImage")
    inputs.file(projectDir.parentFile.resolve("portal/Dockerfile")).withPropertyName("portalDockerfile")
    inputs.file(projectDir.parentFile.resolve("worker-java/Dockerfile")).withPropertyName("workerDockerfile")
    inputs.dir(projectDir.parentFile.resolve("worker-bash")).withPropertyName("bashWorkerImage")
    inputs.dir(projectDir.parentFile.resolve("postgres")).withPropertyName("postgresInit")
    inputs.dir(projectDir.parentFile.resolve("keycloak")).withPropertyName("keycloakRealm")
    inputs.files(project("$example:worker-java").tasks.named("stageWorker")).withPropertyName("workerArtifacts")
    inputs.files(project("$example:portal").tasks.named("bootJar")).withPropertyName("portalJar")
    systemProperty("example.root", projectDir.parentFile.absolutePath)
    systemProperty("engine.artifacts", "engine/build/docker")
    systemProperty("portal.artifacts", "portal/build/docker")
    systemProperty("worker.artifacts", "worker-java/build/docker")
    // PortalBrowser reaches Keycloak and the portal on their mapped ports under their in-network names.
    systemProperty("jdk.httpclient.allowRestrictedHeaders", "host")
}
