# 10 Quality Requirements — liability-claims-openshift

## Quality tree

| Quality | Requirement | Evidence |
|---|---|---|
| Correctness of routing | An explicit `not_covered` rejects, everything else reaches the responsible case handler; DMN hit policy UNIQUE | `ClaimPathsIT`, `ClaimResponsibilityDecisionTest`, `LlmClassificationIT` (`-Pllm`) |
| Safety of automation | A classification that fails ends in an incident; a photo check that cannot judge says `unclear` | `EngineIT`, `PhotoCheckIT` |
| Confidentiality | Policyholders have no engine access and see only their own claims (404 for others); documents only for the owner and the workers | `AuthorizationIT`, `EngineIT`, `PortalIT`, `RealmIT` |
| Integrity | One payment per claim; uploads checked by magic bytes and size; no document in process variables | `JavaWorkerIT`, `ClaimUiTest` (upload checks in `ClaimService`), `InternalApiTest` |
| Availability | Two replicas of engine, Flowset Control, Flowset Tasklist, Keycloak; probes detect a failed engine | `render-test.sh`; pod-kill scenario pending verification |
| Operability | One deploy command, idempotent; one teardown; a smoke check with a real claim | `deploy.sh`, `smoke.sh` |
| Testability | Real PostgreSQL, Keycloak, Mailpit, engine image, workers; no H2, no sleeps (Awaitility) | `integration-tests` |

## Quality scenarios

| Scenario | Expected result |
|---|---|
| A policyholder sends HTTP Basic credentials to `/engine-rest` | HTTP 401, no data |
| A case handler of `sb-mietsache` queries the task of a property-damage claim | The task is not visible and cannot be claimed |
| `portal-service` tries to complete a user task | Refused |
| `payment-instruct` runs twice for one claim | One payment record (`201`, then `200`) |
| A mail task is retried after the SMTP server accepted the message | A duplicate mail is possible (documented) |
| An 11 MB file (limit 10 MB) or a text file is uploaded | German error message, nothing stored |
| The engine pod holding the startup lock fails to build the engine | Probes fail, the pod is replaced, the lock is released when its server stops |
