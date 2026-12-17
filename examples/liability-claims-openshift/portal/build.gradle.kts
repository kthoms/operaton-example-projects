plugins {
    java
    id("org.springframework.boot") version "4.1.0"
}

group = "org.operaton.examples"
version = "0.1.0-SNAPSHOT"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

repositories { mavenCentral() }

// Versions are declared per module so the module builds the same under the repository-root
// settings and the example's own settings.
val springBootVersion = "4.1.0"
val testcontainersVersion = "1.21.3"

dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:$springBootVersion"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-thymeleaf")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")
    implementation("org.springframework.boot:spring-boot-starter-restclient")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-starter-restclient-test")
    // The repository pins Testcontainers 1.21.3; Spring Boot 4.1 manages 2.x.
    testImplementation("org.testcontainers:postgresql") {
        version { strictly(testcontainersVersion) }
    }
    // Gradle 9+ requires junit-platform-launcher on the test runtime classpath
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Staged for portal/Dockerfile (build arg ARTIFACTS), like engine/build/docker.
tasks.bootJar {
    destinationDirectory = layout.buildDirectory.dir("docker")
    archiveFileName = "portal.jar"
}
tasks.jar { enabled = false }

tasks.test { useJUnitPlatform() }
