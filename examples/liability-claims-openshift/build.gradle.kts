// Shared configuration of the example's modules. Versions live here once.
val operatonVersion = "2.2.2"
val aiLlmConnectorVersion = "0.2.0"

extra["operatonVersion"] = operatonVersion
extra["aiLlmConnectorVersion"] = aiLlmConnectorVersion
extra["junitVersion"] = "5.11.4"
extra["assertjVersion"] = "3.27.3"

allprojects {
    group = "org.operaton.examples"
    version = "0.1.0-SNAPSHOT"
}
