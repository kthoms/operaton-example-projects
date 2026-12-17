# 05 Building Block View — liability-claims-openshift

## Level 1: modules of the build

```
examples/liability-claims-openshift
├── engine-plugin        CapitolAiLlmPlugin, EngineStartupLockPlugin          (jar, WildFly module)
├── process-application  liability-claim.bpmn, claim-responsibility.dmn,
│                        AuthorizationSeeder, CapitolProcessApplication       (war)
├── engine               Dockerfile, configure.cli, WildFly modules           (stages the image inputs)
├── portal               Spring Boot 4.1.0 + Thymeleaf                        (image)
├── worker-java          external task worker                                 (image)
├── worker-bash          worker.sh, handlers/photo-check.sh                   (image, no Maven module)
├── integration-tests    Testcontainers ITs (default and llm)
├── keycloak             capitol-realm.json
├── postgres             init-schemas.sh
└── openshift            base, overlays demo and lean, render-test.sh
```

## Level 1: runtime components

| Component | Responsibility | Source |
|---|---|---|
| **Engine** (2 replicas) | Runs `liability-claim`; REST API only; Keycloak identity; authorizations enforced; ai-llm connector; job executor on every pod | `engine/`, `engine-plugin/`, `process-application/` |
| **Portal** | Policyholder UI (report, list, status, upload, download); read-only claim page and document download for staff; owns policies, claims, documents, payments; internal API for the workers; engine client (`portal-service`) | `portal/` |
| **Java worker** | Topics `policy-lookup`, `mail-send`, `payment-instruct` | `worker-java/` |
| **Bash worker** | Topic `photo-check`: images from the portal, vision model on Ollama, `photoCheck` and `photoCheckReason` | `worker-bash/` |
| **Flowset Control** (2) | Administrator's console: monitoring, incidents, administration; engine access as `demo`, so administrators only (ADR-013) | `openshift/base/flowset-control.yaml` |
| **Flowset Tasklist** (2) | Staff task UI; the browser sends the user's credentials to the engine | `openshift/base/flowset-tasklist.yaml` |
| **Keycloak** (2) | Realm `capitol`: users, groups, clients, browser flow admitting administrators to Flowset Control | `keycloak/`, `openshift/base/keycloak.yaml` |
| **PostgreSQL** | Database `capitol`, schemas `operaton`, `keycloak`, `flowset`, `portal` | `openshift/base/postgres.yaml`, `postgres/` |
| **Mailpit** | SMTP sink and web UI | `openshift/base/mailpit.yaml` |

## Level 2: process application

- `liability-claim.bpmn`: external service tasks, `llm-extract` connector task (`asyncBefore`), business rule task,
  user tasks with generated forms (`operaton:formData`), event-based gateways for documents and timers.
- `claim-responsibility.dmn`: claim type to responsible group, hit policy UNIQUE.
- `AuthorizationSeeder`: grants for the case handler groups, `abteilungsleitung`, `portal-service` and
  `worker-service`; runs as `@PostDeploy`. `operaton-admin` gets everything from the Keycloak plugin
  (`administratorGroupName`).

## Level 2: portal internal API (header `X-Internal-Token`)

| Request | Answer |
|---|---|
| `GET /internal/policies/{policyNumber}` | `{policyNumber, holderName, holderEmail, active, coverageSum, deductible}` (the limits go into the review form as `policyCoverageSum`, `policyDeductible`) |
| `GET /internal/claims/{claimNumber}/documents` | `[{id, fileName, contentType, size}]` |
| `GET /internal/claims/{claimNumber}/documents/{id}` | the bytes |
| `POST /internal/claims/{claimNumber}/payments` `{amount}` | `201` new payment, `200` existing (idempotent per claim) |
