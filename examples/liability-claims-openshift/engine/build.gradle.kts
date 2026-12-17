// Stages what engine/Dockerfile copies into the WildFly image under build/docker (build arg ARTIFACTS):
// ai-llm/ (the connector and its runtime dependencies without Jackson, which the server provides),
// engine-plugin/, keycloak/ and deployments/. Mirrors engine/pom.xml.
plugins {
    base
}

group = "org.operaton.examples"
version = "0.1.0-SNAPSHOT"

repositories { mavenCentral() }

// Versions are declared per module so the module builds the same under the repository-root
// settings and the example's own settings.
val aiLlmConnectorVersion = "0.2.0"
val operatonKeycloakVersion = "2.2.0"

// ":" in the example's own build, ":examples:liability-claims-openshift" from the repository root.
val example = project.parent!!.path.removeSuffix(":")

val aiLlm by configurations.creating
val keycloakPlugin by configurations.creating { isTransitive = false }

dependencies {
    aiLlm("io.github.kthoms.operaton.connector.ai-llm:ai-llm-connector:$aiLlmConnectorVersion") {
        // Jackson 2 is the server's (modules com.fasterxml.jackson.*:2.22.4, shared with Spin): one version.
        // SLF4J and JSpecify are server modules as well.
        exclude(group = "com.fasterxml.jackson.core")
        exclude(group = "org.slf4j")
        exclude(group = "org.jspecify")
    }
    keycloakPlugin("org.operaton.bpm.extension:operaton-keycloak-all:$operatonKeycloakVersion")
}

evaluationDependsOn("$example:engine-plugin")
evaluationDependsOn("$example:process-application")

val stageEngine by tasks.registering(Sync::class) {
    description = "Stages the engine image artifacts for engine/Dockerfile."
    into(layout.buildDirectory.dir("docker"))
    into("ai-llm") {
        from(aiLlm)
        // Version-less names, as Maven's stripVersion: the module.xml lists them.
        rename("(.+?)-\\d[\\w.-]*\\.jar", "$1.jar")
    }
    into("engine-plugin") {
        from(project("$example:engine-plugin").tasks.named("jar"))
        rename { "liability-claims-openshift-engine-plugin.jar" }
    }
    into("keycloak") {
        from(keycloakPlugin)
        rename { "operaton-keycloak-all.jar" }
    }
    into("deployments") {
        from(project("$example:process-application").tasks.named("war"))
    }
}

tasks.assemble { dependsOn(stageEngine) }
