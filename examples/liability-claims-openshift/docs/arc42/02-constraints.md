# 02 Constraints — liability-claims-openshift

| Constraint | Effect |
|---|---|
| **Repository standards** (`docs/EXAMPLE_STANDARDS.md`, `AGENTS.md`) | Operaton namespace only, BPMN/DMN conventions with DI, dual Maven/Gradle build with identical versions, Testcontainers ITs against real systems, README with nine sections. Deviations are recorded as ADRs (001, 002, 003). |
| **Versions** | Operaton 2.2.2, Spring Boot 4.1.0, JDK 21, PostgreSQL 16 (root README table); Keycloak 26.6.3 with `operaton-keycloak-all` 2.2.0, ai-llm connector 0.2.0, Flowset 2026.0.1, Mailpit v1.35.1, Bash external task client `clients/bash/v0.1.0`. |
| **Machine** | Apple M4, 32 GB RAM. OpenShift Local needs a 16 GB VM; Ollama needs 5-7 GB; Colima must be stopped while the cluster runs. Models are about 3B parameters (see the README, "Memory budget"). |
| **Storage** | The CRC VM (tens of GB) and the Ollama models (about 5 GB) may not fit the internal disk. `deploy.sh` can relocate them on request (`CRC_DATA_DIR`, `OLLAMA_MODELS_DIR` from the environment or an untracked `.deploy.env`); then it stops if the volume is not mounted and never falls back to the internal disk. Without them nothing is relocated. |
| **Pull secret** | OpenShift Local needs the user's own Red Hat pull secret. It is never stored in the repository. |
| **ai-llm connector** | An in-engine Connect connector (not an external task), text only. On a shared engine its jars go into the server and its plugin into the engine configuration; models come from a plugin subclass. |
| **Bash external task client** | Reads `File` variables as text and never writes them, so documents are not process variables (ADR-010). |
| **Language** | Everything a user sees is German; code, ids and documentation are English. |
| **No production hardening** | Throwaway dev credentials, `sslRequired: none` in the realm, one PostgreSQL, no backups. |
