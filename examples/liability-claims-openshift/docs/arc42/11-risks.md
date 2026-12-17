# 11 Risks and Technical Debt — liability-claims-openshift

## Not yet verified on a real cluster

<!-- verify-on-cluster -->
The manifests are rendered and validated (`openshift/render-test.sh`) and every component runs in the integration
tests, but the first real `./deploy.sh` is pending. Open points to check (README lists the same):

| Point | Why it matters |
|---|---|
| Ollama from the pods through crc `host-network-access` (ADR-004) | The classification and photo check depend on it; `smoke.sh` checks it |
| Keycloak cluster forms with `jdbc-ping`; NetworkPolicy for 7800 and 57800 (ADR-007) | Sessions must survive the loss of a pod |
| Memory: OOM kills, node allocatable, rollout surge with 2 replicas | The demo budget is an estimate |
| ImageStream local lookup after a rebuild | `deploy.sh` restarts the rebuilt Deployments |
| Flowset Control role mapping ("roles claim") for the administrator | `demo` must get permissions in Control |
| Flowset Tasklist rendering of generated forms; `/engine-rest` path Route | Task work depends on it (ADR-009) |
| `crc console --credentials` JSON paths, `oc login` TLS | Used by `deploy.sh` |
| Engine pod kill mid-claim, sticky Route of Flowset Control | The headline scenario of the demo |

## Risks

| Risk | Impact | Mitigation |
|---|---|---|
| **LLM wrong or non-deterministic** | A claim is routed to the wrong group, or `not_covered` is wrong | Only `not_covered` is automatic and the prompt prefers `maybe`; the reasoning is in the rejection mail; temperature 0; larger models via configuration. A wrongly rejected claim is a real risk of a real deployment, not solved by this demo. |
| **Small models fail the schema** | Incident at the classification | By design an incident, visible in Flowset Control; a retry reruns the job |
| **At-least-once mail** | Duplicate mail after a retry | Documented; a real system would deduplicate by message id |
| **Orphan instance** | A start response lost after the engine started leaves an instance without a claim | Documented; compensation would query by business key |
| **Direct grants of `capitol-portal`** | Policyholders can mint portal tokens | Engine authorizations and the `engine-user` gate are the boundary (ADR-012) |
| **Dev security settings** | `sslRequired: none`, dev passwords and secrets in `secrets.yaml` | Demo only; stated in the README |
| **Memory on a 32 GB machine** | Swapping, OOM | Overlay `lean`, `OLLAMA_MAX_LOADED_MODELS=1`, resource limits on every container |
| **Flowset community images** | Behavior (forms, roles claim, sessions) may differ in other versions | Tags pinned to 2026.0.1 |
| **Flowset Control for administrators only** | The department head has no Control view of the claims (ADR-013) | Tasklist, the portal's read-only claim page and the engine REST API cover his work; widening needs Control to use the user's identity |
| **Two JUnit generations** | Confusing for contributors (ADR-003) | Documented |
| **Jackson versions** | The server's Jackson (2.22.x) and the connector's (2.23.x) must stay aligned in the WildFly module | The first model-response parsing is exercised by `-Pllm`; green in the recorded `-Pllm` runs |

## Technical debt

- Amounts are whole euros (ADR-009).
- `AuthorizationSeeder` grants `PROCESS_INSTANCE READ` on all instances to the case handler groups; claim types are
  separated by tasks, not by instance reads.
- Documents are stored as `bytea`; no virus scan, no object store.
