# 04 Solution Strategy — liability-claims-openshift

| Goal | Approach | Where |
|---|---|---|
| Realistic enterprise platform on one laptop | OpenShift Local with Kustomize manifests (`base` plus overlays `demo` and `lean`), images built in the cluster, one deploy script | ADR-001, [07](07-deployment-view.md) |
| Operaton as in a regulated shop | WildFly distribution, REST API only, engine configured in `standalone.xml`, Keycloak identity plugin, authorizations on | ADR-002, [08](08-crosscutting.md) |
| LLM in the process, but not in charge | `llm-extract` with a JSON schema; only `not_covered` ends a claim; `maybe` and `guaranteed` go to a case handler; invalid answers become incidents | [06](06-runtime-view.md), [08](08-crosscutting.md) |
| Service work outside the engine | External tasks: Java worker (policy, mail, payment) and Bash worker (photo check) | [05](05-building-blocks.md) |
| Documents without process variables | Portal database plus an internal API; the workers fetch what they need | ADR-010 |
| Two replicas that really work | Shared PostgreSQL, startup lock for the first schema creation, Keycloak jdbc-ping cluster, sticky Route for Flowset Control | ADR-006, ADR-007 |
| Tests that prove something | Testcontainers against real systems for every path; Ollama behind `-Pllm`; the default build moves instances past the classification | ADR-005 |

## Test strategy

- Module `integration-tests` holds all ITs and the fixture `CapitolStack` (PostgreSQL, the engine image built from
  `engine/Dockerfile`, Keycloak with the realm import, Mailpit, portal, Java and Bash worker, optionally Ollama).
- Default build: everything except Ollama. A claim is reported through the real portal; the instance stops with an
  incident at `Task_ClassifyClaim` because no model is reachable, and the test moves it with process instance
  modification (cancel the transition instance, start before `Gateway_Coverage` with the classification
  variables the path needs). Documents, payments and mails remain the real ones.
- `-Pllm` runs only the `llm` tests (Maven profile `llm`, Gradle property `-Pllm`).
- `openshift/render-test.sh` renders and validates the manifests without a cluster; `smoke.sh` checks a running
  deployment.
