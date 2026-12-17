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

dependencies {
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

// ":" in the example's own build, ":examples:liability-claims-openshift" from the repository root.
val example = project.parent!!.path.removeSuffix(":")

tasks.test {
    useJUnitPlatform()
    // The ITs run the engine image built from what the engine module stages.
    dependsOn("$example:engine:stageEngine")
    inputs.dir(projectDir.parentFile.resolve("engine")).withPropertyName("engineImage")
    systemProperty("example.root", projectDir.parentFile.absolutePath)
    systemProperty("engine.artifacts", "engine/build/docker")
}
