# Liability claims on OpenShift — design

Date: 2026-12-17 · Status: approved by the user (2026-12-17) · Example directory: `examples/liability-claims-openshift` (name: builder's call, see §10)

## 1. Intent

A showcase of Operaton in an enterprise-style deployment: **Operaton on WildFly running on a local OpenShift cluster**, operated through **Flowset Control and Flowset Tasklist**, secured by **Keycloak**, on **PostgreSQL**, with the stateless apps running **two replicas each**. The business workload is the claims handling of the fictional insurer **Capitol Versicherung AG** for **private liability insurance (Privathaftpflicht)**: a policyholder reports a claim in a small web portal, an **Ollama model classifies it and assesses coverage** through the ai-llm connector of `kthoms/operaton-extensions`, uncovered claims are rejected by mail (**Mailpit**), covered ones are reviewed by the responsible case handler, and large claims need the department head's approval. Service work runs as **external tasks** with at least one **Java** and one **Bash** worker (the Bash external task client from `operaton-extensions`).

Who it is for: people evaluating Operaton for a regulated, on-premise/OpenShift setting who want to see the whole platform working end to end on one laptop, including AI assistance inside a real business process.

## 2. Goals, non-goals, anti-goals

**Goals**
- One command brings up a local OpenShift cluster with the whole platform; one command tears it down.
- The user can log in as a policyholder, report a claim with photos and invoices, and follow its status; log in as a case handler or as the department head and work the claim in Flowset Tasklist; watch the process in Flowset Control; read every mail in Mailpit.
- The two-replica setup is real: killing one pod of any doubled platform app (engine, Flowset Control, Flowset Tasklist, Keycloak) does not break the demo. Portal, workers and Mailpit run once.
- Access is enforced like in a regulated setting: engine authorizations are on (§6.2).
- Everything runs locally; Ollama runs on the Mac (Metal GPU), not in the cluster.

**Non-goals**
- Production hardening (resource tuning beyond a demo, backups, monitoring, network policies beyond defaults).
- A real payment system or real mail delivery: payments are recorded in the portal database, mail goes to Mailpit.
- High availability of PostgreSQL (one instance; the user chose "apps doubled, one database").
- Multi-tenancy.

**Anti-goals** (failure even if it technically works)
- The photo check or the LLM silently deciding a claim a human should decide. Only the explicit "not covered" outcome may end a claim automatically (the user's requirement); everything else reaches a person, and the photo check is advice only.
- A demo that only works with a big model or more RAM than the 32 GB machine has (see §7).
- Fake integrations in the tests: the repository's invariant is "green means really tested" (CLAUDE.md, `docs/EXAMPLE_STANDARDS.md` §5).

## 3. Constraints

- Machine: Apple M4, 32 GB RAM, macOS; internal disk nearly full — large data (OpenShift Local VM, models) lives on `/Volumes/SSD990/data/<tool>` (user's storage rule). Colima (8 GB) must be stopped while the cluster runs.
- Repository standards (`docs/EXAMPLE_STANDARDS.md`, `AGENTS.md`): Operaton namespace only, BPMN/DMN with DI and conventions, dual Maven/Gradle build, Testcontainers ITs against real systems, README with 9 sections, pinned versions from the root README (today Operaton 2.1.1, distribution images 2.1.1, Spring Boot 4.1.0, PostgreSQL 16, JDK 21). **This example uses Operaton 2.2.2**, so the repository is bumped to 2.2.2 first, repo-wide, as its own step (AGENTS.md: "Never bump a version in a single project"): the root README table (Operaton and distribution images 2.2.2), the reference example (`operaton/operaton:2.2.2`, Keycloak plugin `operaton-keycloak-all` 2.2.0, both build files), verified with both builds of the reference example. Available and checked: `org.operaton.bpm:operaton-bom` 2.2.2, `operaton/wildfly:2.2.2` and `:2.2.2-jdk21` (amd64, arm64), `operaton-keycloak-all` 2.2.0; the ai-llm connector lists Operaton 2.2 as verified. Whether Spring Boot 4.1.0 stays compatible with Operaton 2.2.2's starter is checked during the bump.
- Deliberate deviations from the standards, recorded in an ADR in `docs/arc42/09-architecture-decisions.md` like the reference example: OpenShift manifests replace `docker-compose.yml` (§6); the engine is the WildFly distribution, not a Spring Boot app (§7; the portal is the Spring Boot app); the example is a multi-module build (§2), because it ships several deployables.
- The ai-llm connector is an in-engine Connect connector/JavaDelegate, not an external task; on a shared engine its jars go into the server and its plugin into `bpm-platform.xml`, with models set by a plugin subclass (connector README, "Shared engine / distribution"). It handles text only, no images.
- The Bash external task client reads `File` variables as text and never writes them, so documents are not process variables.
- Checked during the design review: Flowset 2026.0.1 publishes arm64 images (runs on OpenShift Local on Apple Silicon); the ai-llm connector is released as 0.2.0, lists Operaton 2.1 as verified, and reaches Ollama through its OpenAI-compatible `/v1` endpoint.

## 4. Approaches considered

1. **Kustomize manifests plus a deploy script — chosen by the user.** Plain Deployments, one StatefulSet, Services and Routes; a `base` and an overlay `demo` with two replicas for the apps; images built inside the cluster from the example's Dockerfiles (`oc start-build --from-dir`), so no external registry; `deploy.sh` / `teardown.sh`. Most readable for an example, no operator RAM, `kustomize` is built into `oc`. Cost: Keycloak clustering and PostgreSQL are written by hand.
2. Helm chart: parameterizable and `helm install/uninstall`, but the resources hide behind templating and Helm is one more tool.
3. OpenShift operators (Keycloak operator, CloudNativePG): most OpenShift-native, but ~1–1.5 GB extra RAM in an already tight budget, slower and more fragile installation via OLM, and less visible structure.

## 5. Decided with the user

- Platform on **OpenShift Local** (CRC), apps **two replicas each**: WildFly engine, Flowset Control, Flowset Tasklist, Keycloak. **One PostgreSQL** instance.
- Ollama **natively on the Mac**, reached from the cluster (recommended for speed; the cluster VM has no GPU).
- **Case handler responsibility by claim type** (Schadenart) as classified by the LLM.
- **Large claim from 10,000 €**: **Bernd Stromberg approves (four eyes)** — the case handler keeps working the claim, Stromberg approves the settlement or sends it back. The gate is the amount the case handler settles (my reading of "approves the settlement"; the stated amount is shown to the case handler but routes nothing).
- **If the RAM budget does not fit, comfort and models win**: Keycloak and Flowset Control may drop to one replica; the engine and Flowset Tasklist keep two. The overlay starts with two for all four; the first real deploy is measured and the result goes into the README (§7).
- **Engine authorizations are enforced** (§6.2).
- **LLM integration tests run behind a profile** (`-Pllm`); the default build runs every other path against real systems (§6.8), recorded as an ADR.
- Delivery approach 1 (Kustomize + script).
- **Operaton 2.2.2**, reached by a repo-wide version bump done first (§3).
- People (from the user): department head **Bernd Stromberg**; case handlers **Berthold Heisterkamp, Ulf Steinke, Tanja Steinke (geb. Seifert), Erika Burstedt, Jennifer Schirrmann**. Insurer: **Capitol Versicherung AG**. Product: **Privathaftpflicht**.

## 6. The design

### 6.1 Components and topology

Namespace `capitol` on OpenShift Local. Routes use the cluster's default wildcard `*.apps-crc.testing` with edge TLS.

| Component | Runs as | Replicas | Notes |
|---|---|---|---|
| Operaton engine | `operaton/wildfly:2.2.2-jdk21` + additions (Deployment) | 2 | Shared PostgreSQL; job executor active on both pods (the engine's optimistic locking makes this safe on a shared DB); only `/engine-rest` exposed (no webapps), Route `engine.apps-crc.testing` for Flowset and the portal |
| Flowset Control | `flowset/flowset-control-community` (pinned tag, not `latest`) | 2 | Route; sticky sessions on the Route if its session is pod-local (builder verifies) |
| Flowset Tasklist | `flowset/flowset-tasklist-react-community` (pinned tag) | 2 | Route |
| Keycloak | `quay.io/keycloak/keycloak` (version of the reference example) | 2 | `KC_CACHE=ispn`, Kubernetes cache stack with a headless Service for JGroups DNS ping, so sessions survive a pod loss; DB in schema `keycloak` |
| PostgreSQL 16 | StatefulSet with a PVC | 1 | Schemas `operaton`, `flowset`, `keycloak`, `portal` (one DB, like the reference example) |
| Capitol portal | Spring Boot 4.1.0 + Thymeleaf | 1 | Policyholder UI; owns policies, claims and documents |
| Java worker | Plain Java, Operaton external task client | 1 | Topics in §6.3 |
| Bash worker | Bash external task client (`operaton-etc.sh` from a pinned `clients/bash/v<version>` release) | 1 | Photo plausibility check |
| Mailpit | `axllent/mailpit` | 1 | SMTP for the workers, web UI Route |
| Ollama | **on the Mac**, not in the cluster | — | Reached as `http://host.crc.testing:11434`; `OLLAMA_HOST=0.0.0.0` required, the README says what that exposes (superseded, see §11) |

Resource requests/limits are set for every container so the overlay fits the VM budget in §7.

### 6.2 Identity and access

One Keycloak realm `capitol`:
- Groups: `versicherungsnehmer` (policyholders), one group per claim type (§6.4), `abteilungsleitung` (Stromberg), `operaton-admin`.
- Staff users with human logins (e.g. `bstromberg`, `bheisterkamp`, `usteinke`, `tsteinke`, `eburstedt`, `jschirrmann`) and the standards' admin `demo/demo`; three or four fictional policyholders, each with a seeded private liability policy in the portal database (one with an expired policy, to show a non-coverage path that is not the LLM's). Throwaway dev credentials, listed in the README.
- The engine reads users and groups from Keycloak through the Operaton Keycloak identity provider plugin (as in the reference example); REST authentication and the Flowset apps' engine access follow the reference example's ADR (builder mirrors `examples/operaton-flowset-sso/docs/arc42/09-architecture-decisions.md`).
- The portal logs in policyholders via OIDC (Spring Security OAuth2 client) and calls the engine REST API as a technical user `portal-service`; workers authenticate as `worker-service`.

**Engine authorizations are enabled** (`authorizationEnabled=true`) and seeded idempotently at engine start (builder's call how: a process-application `@PostDeploy` hook, an engine plugin, or an init Job calling the REST API):
- Policyholders (`versicherungsnehmer`) get no engine permission at all: they cannot use Flowset Tasklist or Control or `/engine-rest`; the Flowset clients in Keycloak only admit staff groups.
- Case handler groups: tasks of their own claim type only (through `candidateGroups`; no blanket task READ), READ on the `liability-claim` process definition and its instances/history as Flowset needs.
- `abteilungsleitung`: READ on all claims and their history, its own approval and question tasks.
- `portal-service`: CREATE instances of `liability-claim`, correlate `documents-uploaded`, READ history of claim instances — nothing else. `worker-service`: fetch and lock and complete external tasks of its topics.
- `demo` (`operaton-admin`): everything, for Flowset Control administration.
- Negative ITs prove the boundaries: a policyholder is refused by `/engine-rest`; a case handler of another claim type cannot see or claim a task; `portal-service` cannot complete a task. The builder verifies how Flowset Control and Tasklist behave under restricted users and documents anything they need beyond these grants.

### 6.3 Process

One BPMN process `liability-claim` (business key = claim number), one DMN decision `claim-responsibility`.

1. **Start**: the portal stores the claim (policy, date, place, description, injured party, stated amount) and its documents, then starts the process via REST with the claim number and the variables the process routes on (no document contents).
2. **Look up policy** (external task, Java, topic `policy-lookup`): reads the policy from the portal API; an inactive or unknown policy → BPMN error → "not covered" path with reason "no active policy".
3. **Classify claim** (ai-llm `llm-extract`, in-engine, `asyncBefore`): JSON schema `{ claimType: enum, coverage: enum[guaranteed, maybe, not_covered], reasoning: string }`; system prompt = a short fictional Capitol private-liability terms summary kept in the repository (what is covered, typical exclusions such as intent, own property, motor vehicles, professional activity). Retries on invalid JSON per the connector; a model that never validates becomes an incident (visible in Flowset Control).
4. **Gateway coverage**: `not_covered` → **Send rejection mail** (Java, topic `mail-send`, template "rejection" with the LLM's reasoning) → end "rejected". Otherwise:
5. **Determine responsibility** (business rule task, DMN `claim-responsibility`, hit policy UNIQUE): claimType → candidate group. Mapping (my proposal, user may change): property damage to third-party items → Heisterkamp; rented property → Ulf Steinke; personal injury → Tanja Steinke; lost keys and pure financial loss → Burstedt; other/gratuitous acts → Schirrmann.
6. **Check photos** (external task, **Bash**, topic `photo-check`, after start and after each requested upload; policyholders upload at reporting time and afterwards only when documents were requested, which keeps the flow linear): fetches the claim's images from the portal's internal API, sends them with the claim description to the Ollama **vision** model (`/api/chat`, images base64, JSON answer `{ plausible: yes|no|unclear, reason }`), sets variables `photoCheck`, `photoCheckReason`. Advice only, shown to the case handler. No images → `unclear` with reason.
7. **Review claim** (user task, candidate group from step 5): the form shows claim data, LLM classification and reasoning, photo check, documents (links to the portal). Decision: `settle` (with settled amount), `reject` (with reason), `request-documents` (with text), `ask-department-head` (with question).
   - `request-documents` → **Send document request** (Java, `mail-send`, link to the portal) → event-based wait: message `documents-uploaded` (the portal correlates it when the policyholder uploads) → back to photo check and review; timer 14 days → **Send reminder** (Java, `mail-send`) → keep waiting (one reminder, then the case handler decides; builder's call on the exact loop).
   - `ask-department-head` → user task **Answer question** (group `abteilungsleitung`) → back to review with the answer.
   - `reject` → **Send rejection mail** → end "rejected".
   - `settle` → gateway: settled amount ≥ 10,000 € → user task **Approve large claim** (group `abteilungsleitung`; approve or send back to review with a comment); below → directly:
8. **Instruct payment** (Java, topic `payment-instruct`): writes a payment record (portal DB via portal API), idempotent per claim. → **Send settlement mail** (Java, `mail-send`) → end "settled".

`operaton:historyTimeToLive=P30D`, every element named, gateway flows named with conditions and one default, full DI, user tasks with `operaton:candidateGroups` (standards §4). The portal shows the claim status from the engine's history by business key.

### 6.4 Data and documents

- The portal database (schema `portal`) holds policies (seeded), claims, documents (bytea, size-limited per file, images and PDFs only) and payments.
- Workers and the engine get documents only through the portal's **internal API** (`/internal/claims/{no}/documents`, authenticated with a shared service secret or the worker's token — builder's call), never as process variables. Process variables hold only routing data, classification, decisions and amounts.

### 6.5 Engine image (WildFly)

`engine/Dockerfile` on `operaton/wildfly:2.2.2-jdk21`:
- PostgreSQL datasource replacing the default (WildFly CLI script at build time), schema `operaton`, `databaseSchemaUpdate` true.
- Operaton Keycloak identity provider plugin.
- ai-llm connector and its dependencies (LangChain4j, Jackson 2 kept on one version — see the connector's "Jackson" note — and the JSON schema validator), plus Connect and Spin as the distribution provides them; a small plugin subclass (module `engine-plugin`) that builds the models from environment variables (`OLLAMA_BASE_URL`, `LLM_TEXT_MODEL`) with `allow-insecure-http=true` because `host.crc.testing` is not a loopback address.
- `bpm-platform.xml` registering both plugins.
- The process application (module `process-application`, a WAR with the BPMN, DMN and forms) deployed into the server.

### 6.6 Ollama models

Defaults sized for the RAM budget (§7): a ~3B text model for classification (e.g. `qwen2.5:3b`) and a ~3B vision model for the photo check (e.g. `qwen2.5vl:3b`); `OLLAMA_MAX_LOADED_MODELS=1` documented as the fallback when memory is short. The model names are configuration (env vars in the overlay), and the README explains how to switch to 7B models on a bigger machine. Models are stored under `/Volumes/SSD990/data/ollama-models` (existing). Builder verifies the tags exist in the Ollama library at build time.

### 6.7 Delivery

```
examples/liability-claims-openshift/
├── pom.xml, build.gradle.kts, settings.gradle.kts, wrappers
├── engine/                 Dockerfile, CLI scripts, bpm-platform.xml
├── engine-plugin/          ai-llm plugin subclass (jar)
├── process-application/    BPMN, DMN, forms (war)
├── portal/                 Spring Boot app (Dockerfile)
├── worker-java/            external task worker (Dockerfile)
├── worker-bash/            worker.sh, handlers/, Dockerfile (bash, curl, jq ≥ 1.7)
├── keycloak/               realm import (users, groups, clients)
├── openshift/
│   ├── base/               Deployments, StatefulSet, Services, Routes, ConfigMaps, Secrets, BuildConfigs/ImageStreams
│   └── overlays/demo/      replicas: 2 for engine, Flowset Control, Flowset Tasklist, Keycloak; model names; resource limits
├── deploy.sh, teardown.sh
├── src/test/java/…         Testcontainers ITs (or per-module tests; builder's call)
├── docs/arc42/             incl. ADRs for the deviations
└── README.md
```

`deploy.sh` (idempotent): checks `crc`, `oc`, Ollama and the models; ensures `~/.crc` points to `/Volumes/SSD990/data/crc` (stops if SSD990 is not mounted, never falls back to the internal disk); warns if Colima is running; `crc config set memory 16384`, `cpus 6`; `crc start`; `oc login` as developer; `oc new-project capitol`; starts the binary builds for engine, portal, workers; `oc apply -k openshift/overlays/demo`; waits for rollouts; prints the URLs and demo users. `teardown.sh` deletes the project (and optionally stops the cluster). The OpenShift Local pull secret is the user's own (from the Red Hat console) and is never stored in the repository; the README says where to get it.

### 6.8 Tests

Testcontainers ITs against real systems (the invariant):
- PostgreSQL, the engine image built from `engine/Dockerfile` (`ImageFromDockerfile`), Keycloak with the realm import, Mailpit, and **Ollama in a container** (`ollama/ollama`) with the smallest models that still produce valid JSON (pulled once per run; builder measures the CI cost and reports it).
- Process paths, driven through the engine REST API and the real workers: (a) happy path below 10,000 € → settled, payment recorded, mail in Mailpit; (b) not covered → rejection mail; (c) large claim → approval by `abteilungsleitung` → settled; (d) document request → upload correlates → review; (e) inactive policy → rejection. Awaitility, no sleeps.
- **Default build (`./mvnw verify`, `./gradlew build`, CI)**: everything except Ollama — PostgreSQL, the engine image, Keycloak, Mailpit, the real Java and Bash workers, authorizations. The classification step is not faked: the test starts each instance *after* it (process instance modification at start, `startBeforeActivity` on the coverage gateway, with the classification variables the path needs), and claims carry no images, so the photo check answers `unclear` without calling a model. Paths (a)–(e) and the negative authorization tests run here.
- **Profile `llm`** (`./mvnw verify -Pllm`, Gradle property equivalent): additionally starts `ollama/ollama` with the smallest models that still produce valid JSON and runs (a) and (b) from the real start event through classification, plus one claim with a fixture photo through the vision check. Not in CI; the README says how to run it and what it costs (download size, run time measured by the builder).
- LLM non-determinism: temperature 0, German fixtures written to be unambiguous (e.g. an intentional act for "not covered", a broken borrowed laptop for "guaranteed"); tests assert the route and the schema-valid result, not wording. If a path cannot be made reliable with a real small model, that is reported, not mocked away.
- ADR: the default build does not start Ollama (standards §5 asks for every integrated system); the reason is model size and CPU-only inference in CI, and the `llm` profile is the full check.
- The OpenShift deployment itself is verified by `deploy.sh` ending with a smoke check (all rollouts ready, Routes answer, one claim through the happy path via REST) — not part of `./mvnw verify`.

## 7. RAM budget (estimate, not measured)

| Block | RAM |
|---|---|
| OpenShift Local itself | ~9–10 GB |
| 2× engine, 2× Flowset Control, 2× Flowset Tasklist, 2× Keycloak | ~4–6 GB |
| PostgreSQL, portal, Java worker, Bash worker, Mailpit | ~1.2–1.8 GB |
| **VM** | **~16 GB** |
| Ollama, two ~3B models | ~5–7 GB |
| macOS and tools | ~6–8 GB |

Colima stopped while the cluster runs; the ITs run when the cluster is down. If the first deploy does not fit, Keycloak and Flowset Control go to one replica (a second overlay `lean`, or a `deploy.sh --lean` switch: builder's call), never the engine or Flowset Tasklist; the measured numbers replace this table in the README.

## 8. What the README walks through

Prerequisites (OpenShift Local with the user's pull secret, `oc`, Ollama with the models, JDK 21, Docker for the tests), `./deploy.sh`, the URLs, then the scenario: policyholder reports a covered claim with photos → case handler for that claim type settles it → mail in Mailpit; an uncovered claim → rejection mail; a 15,000 € claim → Stromberg approves; a document request and upload; kill one engine pod during a claim to show the second replica.

## 9. Open for the builder

- Exact pinned image tags (Flowset Control/Tasklist, Keycloak, Mailpit) and whether Flowset needs sticky sessions with two replicas.
- How the Flowset apps authenticate against the engine on WildFly (mirror the reference example's ADR; the WildFly distribution's REST auth differs from Run).
- Whether forms are Flowset/Operaton embedded or generated forms.
- The portal–worker internal API authentication.
- Maven/Gradle multi-module layout and where the ITs live.
- The CI cost of Ollama in Testcontainers; the root CI's Gradle whitelist is empty today (follow-up in `docs/humanmaxxing-follow-ups.md`).

## 10. My calls (not discussed with the user)

- Example name `liability-claims-openshift`; one Keycloak realm with groups instead of two realms.
- Portal as Spring Boot 4 + Thymeleaf; documents in the portal database; payments as records in the portal database.
- Java worker owns policy lookup, all mails and payment; Bash worker owns the photo check; mails via the Java worker (not the in-engine mail connector) so service work stays external.
- The claim-type → case handler mapping (§6.3 step 5), the DMN for it, the 14-day reminder, the seeded policyholders.
- ~3B models by default; Ollama listening on all interfaces (superseded, see §11: it stays on localhost).
- Language: everything a user sees is German (portal, mails, task and element names shown in Tasklist, forms, the terms summary used as the LLM prompt, LLM test fixtures); code, IDs, README and docs are English.
- Portal, workers and Mailpit run one replica each ("two replicas" covers the platform apps).
- Uploads at reporting time and afterwards only on request (no event subprocess).
- The large-claim gate uses the settled amount.

## 11. Implementation deviations

Where the implementation differs from the design above; the reasons are the ADRs in
`examples/liability-claims-openshift/docs/arc42/09-architecture-decisions.md`.

- Ollama stays on `127.0.0.1`; the cluster reaches it through crc `host-network-access` instead of `OLLAMA_HOST=0.0.0.0` (§6.1) — ADR-004.
- The engine is configured in `standalone.xml` through `engine/configure.cli`; there is no `bpm-platform.xml` (§6.5) — ADR-002.
- Keycloak clusters with the default `jdbc-ping` stack, not the Kubernetes stack with a headless Service (§6.1) — ADR-007.
- An `EngineStartupLockPlugin` serializes the first schema creation of replicas on one database (not in the design) — ADR-006.
- `statedAmount` and `settledAmount` are `Long` whole euros (shared names said Double) — ADR-009.
- User task forms are generated forms and the terms summary is inlined in the BPMN, no `avb-privathaftpflicht.txt` — ADR-009.
- In the default build, path (d) uploads a PDF, because a valid image would correctly raise an incident without a vision model — ADR-005.
- `AuthorizationSeeder` fails the deployment on a non-race save failure — ADR-011.
- Policyholder direct grants stay enabled on `capitol-portal`; the engine (realm role `engine-user`, authorizations) is the boundary, so a policyholder gets HTTP 401 at the engine — ADR-012.
- The portal uses Spring Boot 4.1's managed JUnit 6, other modules JUnit 5.11.4 — ADR-003.
- `deploy.sh` relocates `~/.crc` and checks the Ollama model directory only when `CRC_DATA_DIR` / `OLLAMA_MODELS_DIR` are set (environment or an untracked `.deploy.env`); the machine's storage rule is no longer built into the example (§6.7).
- Flowset Control admits only `operaton-admin` (realm role `admin`), because it calls the engine as `demo`; case handlers and the department head use Flowset Tasklist and the portal's read-only claim page (§6.2, §6.3 step 7) — ADR-013.
