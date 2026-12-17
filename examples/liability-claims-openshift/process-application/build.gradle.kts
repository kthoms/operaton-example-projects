plugins {
    war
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
val jakartaServletVersion = "6.0.0"
val junitVersion = "5.11.4"
val assertjVersion = "3.27.3"

dependencies {
    // Provided by the WildFly engine at runtime; the WAR carries only the app's own classes and resources.
    compileOnly(platform("org.operaton.bpm:operaton-bom:$operatonVersion"))
    compileOnly("org.operaton.bpm:operaton-engine")
    compileOnly("jakarta.servlet:jakarta.servlet-api:$jakartaServletVersion")

    testImplementation(platform("org.operaton.bpm:operaton-bom:$operatonVersion"))
    testImplementation("org.operaton.bpm:operaton-engine")
    testImplementation("org.junit.jupiter:junit-jupiter:$junitVersion")
    testImplementation("org.assertj:assertj-core:$assertjVersion")
    // Gradle 9+ requires junit-platform-launcher on the test runtime classpath
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.war { archiveFileName = "liability-claims.war" }

tasks.test { useJUnitPlatform() }
