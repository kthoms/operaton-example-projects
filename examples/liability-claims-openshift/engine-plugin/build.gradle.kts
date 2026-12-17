plugins {
    `java-library`
}

group = "org.operaton.examples"
version = "0.1.0-SNAPSHOT"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

repositories { mavenCentral() }

// Versions are declared per module so the module builds the same under the repository-root
// settings and the example's own settings.
val operatonVersion = "2.2.2"
val aiLlmConnectorVersion = "0.2.0"
val junitVersion = "5.11.4"
val assertjVersion = "3.27.3"

dependencies {
    // Provided by the WildFly engine at runtime; the connector is installed as its own server module.
    compileOnly(platform("org.operaton.bpm:operaton-bom:$operatonVersion"))
    compileOnly("org.operaton.bpm:operaton-engine")
    compileOnly("io.github.kthoms.operaton.connector.ai-llm:ai-llm-connector:$aiLlmConnectorVersion")

    testImplementation(platform("org.operaton.bpm:operaton-bom:$operatonVersion"))
    testImplementation("org.operaton.bpm:operaton-engine")
    testImplementation("io.github.kthoms.operaton.connector.ai-llm:ai-llm-connector:$aiLlmConnectorVersion")
    testImplementation("org.junit.jupiter:junit-jupiter:$junitVersion")
    testImplementation("org.assertj:assertj-core:$assertjVersion")
    // Gradle 9+ requires junit-platform-launcher on the test runtime classpath
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }
