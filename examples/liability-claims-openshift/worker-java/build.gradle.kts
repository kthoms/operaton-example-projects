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
val jaxbVersion = "4.0.0"
val angusMailVersion = "2.0.5"
val slf4jSimpleVersion = "2.0.17"
val junitVersion = "5.11.4"
val assertjVersion = "3.27.3"

dependencies {
    api(platform("org.operaton.bpm:operaton-bom:$operatonVersion"))
    // The handlers implement the client's interfaces; JavaWorkerIT calls them.
    api("org.operaton.bpm:operaton-external-task-client")
    // JAXB was removed from the JDK; the client's XML data format provider needs it at runtime.
    implementation("jakarta.xml.bind:jakarta.xml.bind-api:$jaxbVersion")
    runtimeOnly("com.sun.xml.bind:jaxb-impl:$jaxbVersion")
    // Jakarta Mail with its SMTP provider; pulls the Jakarta Mail API and Activation.
    implementation("org.eclipse.angus:angus-mail:$angusMailVersion")
    runtimeOnly("org.slf4j:slf4j-simple:$slf4jSimpleVersion")

    testImplementation("org.junit.jupiter:junit-jupiter:$junitVersion")
    testImplementation("org.assertj:assertj-core:$assertjVersion")
    // Gradle 9+ requires junit-platform-launcher on the test runtime classpath
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }

// Staged for worker-java/Dockerfile (build arg ARTIFACTS): worker.jar and lib/, like engine/build/docker.
tasks.jar { archiveFileName = "worker.jar" }

val stageWorker by tasks.registering(Sync::class) {
    description = "Stages the worker jar and its runtime dependencies for worker-java/Dockerfile."
    into(layout.buildDirectory.dir("docker"))
    from(tasks.jar)
    into("lib") {
        from(configurations.runtimeClasspath)
    }
}

tasks.assemble { dependsOn(stageWorker) }
