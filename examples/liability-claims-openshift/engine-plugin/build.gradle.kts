plugins {
    `java-library`
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

repositories { mavenCentral() }

val operatonVersion: String by rootProject.extra
val aiLlmConnectorVersion: String by rootProject.extra
val junitVersion: String by rootProject.extra
val assertjVersion: String by rootProject.extra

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
