# Liability claims on OpenShift

Capitol Versicherung AG, a fictional insurer, handles **private liability claims (Privathaftpflicht)** with
Operaton: a policyholder reports a damage in a small web portal, an LLM classifies the claim and assesses its
coverage, uncovered claims are rejected by mail, covered ones are reviewed by the responsible case handler, and
large claims need the department head's approval. The whole platform runs on a **local OpenShift cluster**
(OpenShift Local), with the engine on WildFly, Flowset Tasklist for the staff and Flowset Control for the
administrator, Keycloak, PostgreSQL
and two replicas of every platform app.

Everything a user sees is German (portal, mails, task names, forms, the LLM prompt); code, ids and this
documentation are English.

<!-- verify-on-cluster -->
> [!NOTE]
> **Verification status.** Everything below is verified by the integration tests (both builds) and by a rendering
> test of the OpenShift manifests. Not yet verified against a running cluster: the first real `./deploy.sh`, the
> measured memory table in [Run it](#6-run-it), and the walk-through in [Walk through it](#7-walk-through-it). These places carry the marker `<!-- verify-on-cluster -->` in the source of this file and
> read "pending" until the cluster run replaces them.

## 2. What this project demonstrates

- **Operaton on WildFly on OpenShift**: the `operaton/wildfly` distribution configured in `standalone.xml`
  (PostgreSQL, Keycloak identity plugin, ai-llm connector, authorizations on), two replicas on one database.
- **Flowset Tasklist and Control** on a REST-only engine: case handlers and the department head work in Tasklist
  with their own credentials, Control is the administrator's console; **Keycloak** is the identity provider and
  **engine authorizations are enforced** (policyholders have no engine access at all).
- **LLM inside a business process**: the `ai-llm` connector (`llm-extract`) classifies the claim and assesses
  coverage with a JSON schema; only an explicit "not covered" ends a claim automatically.
- **External task workers in two languages**: a Java worker (policy lookup, mails, payment) and a **Bash worker**
  (`operaton-etc.sh`) that asks a vision model whether the photos fit the description.
- **Honest tests**: Testcontainers run every path against real PostgreSQL, Keycloak, Mailpit, the engine image and
  the real workers; the LLM paths run against a real Ollama behind `-Pllm`.
- **Kustomize instead of compose**: `base` plus overlays `demo` (two replicas) and `lean` (tight memory), images
  built inside the cluster, `deploy.sh` / `teardown.sh` / `smoke.sh`.

## 3. Architecture overview

Namespace `capitol` on OpenShift Local; Routes use the cluster wildcard `*.apps-crc.testing` with edge TLS.

| Component | Image | Replicas (demo) | Route |
|---|---|---|---|
| Operaton engine (REST API only) | built from `engine/Dockerfile` on `operaton/wildfly:2.2.2-jdk21` | 2 | `engine.apps-crc.testing` |
| Flowset Control | `flowset/flowset-control-community:2026.0.1` | 2 (sticky Route) | `control.apps-crc.testing` |
| Flowset Tasklist | `flowset/flowset-tasklist-react-community:2026.0.1` | 2 | `tasklist.apps-crc.testing` |
| Keycloak (realm `capitol`) | `quay.io/keycloak/keycloak:26.6.3` | 2 (jdbc-ping cluster) | `keycloak.apps-crc.testing` |
| Capitol portal (Spring Boot 4.1.0, Thymeleaf) | built from `portal/Dockerfile` | 1 | `portal.apps-crc.testing` |
| Java worker | built from `worker-java/Dockerfile` | 1 | - |
| Bash worker | built from `worker-bash/Dockerfile` (Alpine, bash 5, jq, curl) | 1 | - |
| Mailpit | `axllent/mailpit:v1.35.1` | 1 | `mailpit.apps-crc.testing` |
| PostgreSQL 16 (database `capitol`, schemas `operaton`, `keycloak`, `flowset`, `portal`) | `postgres:16.16-alpine` | 1 (StatefulSet) | - |
| Ollama | **on the Mac**, not in the cluster | - | reached as `host.crc.testing:11434` |

```mermaid
flowchart LR
    PH([Policyholder]) -->|OIDC| Portal
    Staff([Case handler / department head]) -->|Basic| Tasklist[Flowset Tasklist]
    Admin([Administrator]) -->|OIDC| Control[Flowset Control]
    Portal -->|REST, portal-service| Engine
    Control -->|REST| Engine
    Tasklist -->|REST| Engine
    Engine -->|identity| KC[Keycloak]
    Engine -->|llm-extract| Ollama[(Ollama on the Mac)]
    JW[Java worker] -->|external tasks, mails, payment| Engine
    BW[Bash worker] -->|photo-check| Engine
    BW -->|vision| Ollama
    JW --> Portal
    BW --> Portal
    JW -->|SMTP| Mailpit
    Engine --- PG[(PostgreSQL)]
    Portal --- PG
    KC --- PG
    Control --- PG
```

Actors: policyholders (`pwagner`, `mkoenig`, `sbecker`), five case handlers (one per claim type), the department
head Bernd Stromberg, and the technical users `portal-service` and `worker-service`. The full views are in
[docs/arc42](docs/arc42/01-introduction.md); the decisions behind the deviations from the repository defaults are
in [docs/arc42/09-architecture-decisions.md](docs/arc42/09-architecture-decisions.md).

## 4. Process models

![Privathaftpflicht-Schadenfall](process-application/src/main/resources/liability-claim.png)

`liability-claim.bpmn` (business key = claim number `CLM-YYYY-NNNNNN`):

1. **Police prüfen** (external task `policy-lookup`, Java): an inactive or unknown policy raises the BPMN error
   `POLICY_INACTIVE` and ends in the rejection path ("no active policy").
2. **Schaden klassifizieren (KI)** (`llm-extract`, in the engine, `asyncBefore`): claim type, coverage
   (`guaranteed`, `maybe`, `not_covered`) and a German reasoning, validated against a JSON schema. A model that
   never produces a valid answer ends in an **incident** (visible in Flowset Control), never in a silent route.
3. **Deckung?**: `not_covered` leads to **Ablehnungsmail senden** (topic `mail-send`) and the end event
   `EndEvent_Rejected`; everything else goes on to a person.
4. **Zuständigkeit ermitteln** (DMN `claim-responsibility`) and **Fotos prüfen** (external task `photo-check`,
   Bash; advice only).
5. **Schaden prüfen** (user task, candidate group from the DMN; the form shows the claim, the policy's coverage sum
   and deductible, the KI classification and the photo advice): settle, reject, request documents or ask the
   department head. Requested documents wait for the message `documents-uploaded` with a 14-day timer and one
   reminder; a question goes to **Rückfrage beantworten** (group `abteilungsleitung`).
6. **Großschaden?**: a settled amount of 10,000 EUR or more needs **Großschaden genehmigen**
   (`abteilungsleitung`; approve or send back to the review); then **Zahlung veranlassen** (`payment-instruct`,
   idempotent), **Regulierungsmail senden** and `EndEvent_Settled`.

`claim-responsibility.dmn` maps the claim type to the responsible group:

| claimType | responsibleGroup | Case handler |
|---|---|---|
| `third_party_property` | `sb-sachschaden` | Berthold Heisterkamp |
| `rented_property` | `sb-mietsache` | Ulf Steinke |
| `personal_injury` | `sb-personenschaden` | Tanja Steinke |
| `keys_financial_loss` | `sb-schluessel-vermoegen` | Erika Burstedt |
| `other` | `sb-sonstiges` | Jennifer Schirrmann |

The hit policy is **UNIQUE** on purpose: the five claim types are exhaustive and exclusive, so every input matches
exactly one rule. An unknown claim type would match none and fail the business rule task loudly; a second rule for
the same type would be a modelling error the engine reports instead of picking silently.

## 5. Prerequisites

- **OpenShift Local** (`crc`) with **your own pull secret** from
  <https://console.redhat.com/openshift/create/local>. The pull secret is personal: this repository never contains
  it, `deploy.sh` only passes the file you name to `crc start`. The VM needs 16 GB RAM and 6 CPUs; stop Colima or
  Docker Desktop VMs while the cluster runs.
- **oc** (installed by `crc oc-env`, `deploy.sh` evaluates it)
- **Ollama** on the Mac (listening on localhost, as installed) with the two models
  `ollama pull qwen2.5:3b` and `ollama pull qwen2.5vl:3b`
- **JDK 21** (the Maven wrapper builds the artifacts for the images) and `jq`
- **Docker** for the integration tests only. Colima users need
  `export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock`.
- Optional, if your internal disk is short of space: copy `.deploy.env.example` to `.deploy.env` (untracked) and set
  `CRC_DATA_DIR` (the CRC VM, tens of GB: `deploy.sh` links `~/.crc` there and stops if its volume is not mounted)
  and `OLLAMA_MODELS_DIR` (`deploy.sh` stops unless Ollama keeps its models there). Both can also come from the
  environment. Without them `deploy.sh` relocates nothing.

Versions: Operaton **2.2.2**, Spring Boot **4.1.0**, JDK **21**, Keycloak **26.6.3** with `operaton-keycloak-all`
**2.2.0**, ai-llm connector **0.2.0**, Flowset **2026.0.1**, Mailpit **v1.35.1**, PostgreSQL **16**, Bash external
task client `clients/bash/v0.1.0`. The shared pins live in the [root README](../../README.md).

To re-render the diagram (`scripts/render-bpmn.sh`, needs `npm install -g bpmn-to-image`): on macOS the default Puppeteer Chrome can hang on the screenshot; point `PUPPETEER_EXECUTABLE_PATH` at Puppeteer's `chrome-headless-shell` binary (under `~/.cache/puppeteer/chrome-headless-shell/`) instead.

## 6. Run it

OpenShift replaces Docker Compose here (see ADR-001); there is no `./mvnw spring-boot:run` because the engine is
the WildFly distribution and the portal runs in the cluster.

```bash
cd examples/liability-claims-openshift
./deploy.sh --pull-secret-file ~/Downloads/pull-secret.txt   # first start; the secret is only needed once
./deploy.sh                                                  # later runs reuse the cluster
./deploy.sh --lean                                           # Keycloak and Flowset Control once instead of twice
./teardown.sh [--stop]                                       # delete project "capitol" (and stop the cluster)
```

`deploy.sh` is idempotent: it checks the prerequisites, configures `crc` (16 GB, 6 CPUs, `host-network-access`),
starts the cluster, logs in as `developer`, packages the artifacts, builds the four images in the cluster
(`oc start-build --from-dir`), applies `openshift/overlays/demo` (or `lean`), waits for the rollouts and ends with
`smoke.sh`: every Route answers, the cluster reaches Ollama with both models, and one claim runs to
`EndEvent_Settled`.

All values below are **throwaway dev credentials**, the same in every checkout. The certificates are OpenShift
Local's own; accept them once per host in the browser.

| What | URL | Login |
|---|---|---|
| Portal (policyholders; staff read claims) | https://portal.apps-crc.testing | `pwagner`, `mkoenig`, `sbecker` / `capitol`; staff read-only |
| Flowset Tasklist (staff) | https://tasklist.apps-crc.testing | staff users / `capitol`, `demo` / `demo` |
| Flowset Control (administrator) | https://control.apps-crc.testing | `demo` / `demo` only |
| Mailpit (every mail) | https://mailpit.apps-crc.testing | none |
| Keycloak admin console | https://keycloak.apps-crc.testing | `admin` / `admin` |
| Engine REST API | https://engine.apps-crc.testing/engine-rest | any realm user (HTTP Basic), staff and technical users only |
| OpenShift console | `crc console --url` | `developer` / see `crc console --credentials` |

| User | Password | Group | Role in the demo |
|---|---|---|---|
| `pwagner` | `capitol` | `versicherungsnehmer` | Policyholder, policy `PHV-100001` |
| `mkoenig` | `capitol` | `versicherungsnehmer` | Policyholder, policy `PHV-100002` |
| `sbecker` | `capitol` | `versicherungsnehmer` | Policyholder, policy `PHV-100003` (expired) |
| `bheisterkamp` | `capitol` | `sb-sachschaden` | Case handler, property damage |
| `usteinke` | `capitol` | `sb-mietsache` | Case handler, rented property |
| `tsteinke` | `capitol` | `sb-personenschaden` | Case handler, personal injury |
| `eburstedt` | `capitol` | `sb-schluessel-vermoegen` | Case handler, keys and financial loss |
| `jschirrmann` | `capitol` | `sb-sonstiges` | Case handler, other |
| `bstromberg` | `capitol` | `abteilungsleitung` | Department head, approves large claims |
| `demo` | `demo` | `operaton-admin` | Administrator (everything, Flowset Control) |
| `portal-service`, `worker-service` | `capitol` | `service` | Technical users of the portal and the workers |

Client secrets (realm `capitol`, also dev values): `operaton-identity-service` / `operaton-identity-secret`,
`capitol-portal` / `capitol-portal-secret`, `flowset-control` / `flowset-control-secret` (Tasklist has no client: it
sends the user's HTTP Basic credentials to the engine); the portal-to-worker token is `capitol-internal-token`. They
are collected in `openshift/base/secrets.yaml`, which is also where to replace them. The realm sets
`sslRequired: none` because it is a development realm behind the router's TLS; do not reuse it outside a demo.

<!-- verify-on-cluster -->
**Memory budget (pending measurement).** Design estimate, not measured: OpenShift Local itself 9-10 GB; two engines,
two Flowset Control, two Flowset Tasklist and two Keycloak pods 4-6 GB; PostgreSQL, portal, both workers and
Mailpit 1.2-1.8 GB; together about **16 GB for the VM**. Ollama with the two 3B models needs 5-7 GB on the Mac,
macOS and tools another 6-8 GB, so the whole demo fits a 32 GB machine. The first real deploy replaces this
paragraph with a measured table. If memory is short, `./deploy.sh --lean` runs Keycloak and Flowset Control once
(never the engine or Flowset Tasklist), and `OLLAMA_MAX_LOADED_MODELS=1` keeps one model in memory at a time.

Other models: set `LLM_TEXT_MODEL` and `LLM_VISION_MODEL` in `openshift/base/config.yaml`, pull them with Ollama
and run `./deploy.sh` again.

## 7. Walk through it

<!-- verify-on-cluster -->
*Pending: the scenarios are the ones the integration tests prove on containers; the click path through the real
cluster is walked through once and the text below adjusted to what is seen.*

1. **A covered claim with photos.** Open the portal, log in as `pwagner` / `capitol`, choose **Schaden melden**,
   keep the policy `PHV-100001`, enter a date and the text *Ich habe mir den Laptop eines Freundes geliehen. Er ist
   mir aus Versehen vom Tisch gefallen und das Display ist kaputt.*, an amount of `850` and add a JPEG or PNG photo.
   The claim page shows the **Bearbeitungsstand**. The engine classifies the claim (the first call loads the model,
   which takes a while) as `third_party_property`, covered. Log in to Flowset Tasklist as `bheisterkamp` /
   `capitol`, open the task **Schaden prüfen**, read the KI classification and the photo check (advice only), open
   **Unterlagen im Kundenportal** (the portal shows staff the claim read-only and offers the photo as a download),
   set **Entscheidung** to **Schaden regulieren** and **Regulierungsbetrag** to `850`. Mailpit shows the
   **Regulierung** mail to `pwagner@example.org`; Flowset Control (as `demo`) shows the instance at
   `EndEvent_Settled`.
2. **An uncovered claim.** As `mkoenig` (policy `PHV-100002`) report *Ich war wütend auf meinen Nachbarn und habe
   absichtlich mit einem Stein seine Fensterscheibe eingeworfen.* No case handler sees it: the classification says
   `not_covered` and Mailpit shows the **Ablehnung** mail with the model's reasoning. The same path is taken by
   `sbecker` (expired policy) without the LLM: "no active policy".
3. **A 15,000 EUR claim.** Report a covered claim with a stated amount of `15000`, settle it as the case handler
   with `15000`. The task **Großschaden genehmigen** appears for `bstromberg` / `capitol` in Tasklist; approve it
   (or send it back with a comment) and the claim is paid and settled.
4. **A document request.** As the case handler choose "request documents" and enter what is missing. The
   policyholder gets a mail with a link, the portal shows **Angeforderte Unterlagen hochladen**; after the
   upload the claim returns to the photo check and the review. (After 14 days without documents a reminder is
   sent, and after 14 more the case handler decides.)
5. **Kill an engine pod during a claim.** With a claim in flight, run `oc get pods -l app.kubernetes.io/name=engine`
   and `oc delete pod <one of the two engine pods>`, then keep working in Tasklist: the second replica
   answers, the job executor of both pods keeps the claim moving, and the deleted pod comes back by itself.
   The same works for Flowset Control (log in again, its UI state is pod-local) and Flowset Tasklist.
   Keycloak sessions are meant to survive in the Infinispan cluster; that is part of the pending cluster
   verification above.

REST users can follow a claim with `curl -u bheisterkamp:capitol
"https://engine.apps-crc.testing/engine-rest/task?processInstanceBusinessKey=<claim number>"`; `smoke.sh` runs a
shortened scenario 1: it inserts the claim into the portal database, starts the process before
`Gateway_Coverage` with a preset classification (no model, no photo) and settles it as `bheisterkamp`.

## 8. How it works

- **Engine image**: [engine/Dockerfile](engine/Dockerfile) on `operaton/wildfly:2.2.2-jdk21`;
  [engine/configure.cli](engine/configure.cli) writes the PostgreSQL datasource and the engine plugins into
  `standalone.xml` at build time (there is no `bpm-platform.xml`, ADR-002). The Keycloak plugin, the ai-llm
  connector and the Capitol plugin are WildFly modules under [engine/modules](engine/modules); only the REST API
  (HTTP Basic, checked against Keycloak) and the process application are deployed, the webapps are removed. On a
  version bump only the `FROM` tag of the Dockerfile changes (no versioned file names in it or in the modules).
- **Engine plugins**: [CapitolAiLlmPlugin](engine-plugin/src/main/java/org/operaton/examples/liabilityclaimsopenshift/engine/CapitolAiLlmPlugin.java)
  builds the Ollama models from `OLLAMA_BASE_URL` and `LLM_TEXT_MODEL`;
  [EngineStartupLockPlugin](engine-plugin/src/main/java/org/operaton/examples/liabilityclaimsopenshift/engine/EngineStartupLockPlugin.java)
  serializes the engine start of replicas on one empty database (ADR-006).
- **Process application**: [process-application](process-application) holds the BPMN, the DMN, the generated user
  task forms and `AuthorizationSeeder`, which seeds the engine authorizations idempotently and replica-safe at
  deployment (and fails the deployment if a grant cannot be saved). Task visibility of the case handlers comes
  from `candidateGroups`; there is no blanket task permission.
- **Portal**: [portal](portal) is the Spring Boot app with the policyholder UI, the internal API for the workers
  (`X-Internal-Token`) and the engine client. Staff open the claim link of their task forms there read-only and
  download the documents; reporting and uploading stay with the policyholders
  ([SecurityConfig](portal/src/main/java/org/operaton/examples/liabilityclaimsopenshift/portal/SecurityConfig.java)).
  Policies, claims, documents and payments live in schema `portal`; documents never become process variables
  (ADR-010).
- **Workers**: [worker-java](worker-java) handles `policy-lookup`, `mail-send` and `payment-instruct`;
  [worker-bash](worker-bash) handles `photo-check` with `operaton-etc.sh` (sha256-pinned) and the Ollama vision
  model. Anything the photo check cannot judge is `unclear`, never `no`.
- **Identity and access**: [keycloak/capitol-realm.json](keycloak/capitol-realm.json) defines groups, users, the
  three clients and the browser flow that admits only administrators (realm role `admin`) to Flowset Control. See
  [docs/arc42/08-crosscutting.md](docs/arc42/08-crosscutting.md).
- **Deployment**: [openshift/base](openshift/base) and the overlays `demo` and `lean`;
  [openshift/render-test.sh](openshift/render-test.sh) renders both and checks replicas, pinned images, Routes and
  resource limits without a cluster.

Behaviour worth knowing:

- **Mails are at-least-once.** If a mail task fails after SMTP accepted the message, the retry sends it again; a
  duplicate mail is possible. Payments are idempotent per claim (exactly one record).
- **An orphan instance is possible**: if the portal's start request reaches the engine but the response is lost,
  the portal deletes the claim while the instance keeps running without a claim.
- **The internal API is reachable through the portal's Route.** `/internal/**` shares the portal's only port, so
  only the token `X-Internal-Token` protects it from outside the cluster (a known demo limitation, ADR-010).
- **Photo check size.** At most four photos and 16 MiB of them go to the vision model per check; further photos are
  skipped with a log line of the Bash worker (`PHOTO_CHECK_MAX_BYTES`).
- **Policyholder tokens.** The client `capitol-portal` allows direct grants, so a policyholder can mint a portal
  token with a password. The boundary is the engine: policyholders lack the realm role `engine-user`, so the engine
  identity check refuses them (HTTP 401), and the admin-only flow keeps them out of Flowset Control.
- **Who uses which Flowset app.** Flowset Control calls the engine as one technical user, `demo`, with every
  permission, so it is open to administrators only (ADR-013). Case handlers and the department head use Flowset
  Tasklist, which sends their own credentials, so the engine's authorizations apply to them; Stromberg has no
  Control view of the claims.
- **LLM non-determinism.** Temperature 0 and unambiguous German fixtures make the routes stable, but wording is not;
  the tests assert routes and schema validity, never sentences.
- **Two JUnit generations.** The portal uses the JUnit 6 that Spring Boot 4.1 manages; the other modules use JUnit
  5.11.4. Pinning the portal to 5 would contradict "never pin what a BOM manages".

## 9. Run the tests

```bash
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock   # Colima only
./mvnw verify          # failsafe runs the Testcontainers ITs
./gradlew build
```

The default ITs prove, against real PostgreSQL, Keycloak with the realm import, Mailpit, the engine image built from
`engine/Dockerfile`, the portal and both real workers: every process path (settled below the threshold, not covered,
large claim with the department head's send-back and approval, question to the department head, document request and
upload, document request with the reminder and the second timeout (both timers executed through the job API),
inactive policy, settle-without-amount guard), the authorization boundaries (policyholder refused, case handler of
another claim type sees nothing, `portal-service` cannot complete a task, staff read claims and download documents
in the portal but cannot report or upload, positive controls for each), idempotent payments, retries ending in
incidents, and the Keycloak realm. The classification step needs a model, so the default build starts each claim
after it (process instance modification at `Gateway_Coverage`), and a classification failure is pinned to end in an
incident.

```bash
./mvnw verify -Pllm    # or: ./gradlew build -Pllm
```

`-Pllm` runs **only** the `llm`-tagged tests: the real start event through the real model for a covered and an
uncovered claim, and a photo through the vision model. It starts `ollama/ollama` in a container and pulls the two
models into a named Docker volume (`capitol-ollama-models`) once: about **4.8 GB of models plus a 2.7 GB Ollama
image**. With cached models a run takes about **1-2 minutes** (59-72 s measured for the two classification tests);
the first run adds the downloads (about 200 s measured for the vision test including them). It is not part of CI.
The container runs on the CPU only, so it is slower than the cluster's Ollama on the Mac's GPU.

`openshift/render-test.sh` (needs Docker) renders both overlays and validates them; `smoke.sh` is the check of a
running deployment.
