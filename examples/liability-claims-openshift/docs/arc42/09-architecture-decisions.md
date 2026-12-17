# Architecture Decisions — liability-claims-openshift

| ADR | Decision |
|---|---|
| [001](#adr-001-openshift-with-kustomize-instead-of-docker-compose) | OpenShift with Kustomize instead of Docker Compose (and not Helm or operators) |
| [002](#adr-002-wildfly-distribution-configured-in-standalonexml) | WildFly distribution, configured in `standalone.xml` through `configure.cli` |
| [003](#adr-003-multi-module-build) | Multi-module build |
| [004](#adr-004-ollama-on-the-mac-through-crc-host-network-access) | Ollama on the Mac, reached through crc `host-network-access` |
| [005](#adr-005-default-build-without-ollama-llm-paths-behind--pllm) | Default build without Ollama, LLM paths behind `-Pllm` |
| [006](#adr-006-enginestartuplockplugin-for-the-first-schema-creation) | `EngineStartupLockPlugin` for the first schema creation |
| [007](#adr-007-keycloak-clustering-with-the-default-jdbc-ping-stack) | Keycloak clustering with the default `jdbc-ping` stack |
| [008](#adr-008-keycloak-external-hostname-and-dynamic-back-channel) | Keycloak external hostname and dynamic back channel |
| [009](#adr-009-amounts-as-whole-euros-generated-forms-terms-inlined-in-the-bpmn) | Amounts as whole euros, generated forms, terms inlined in the BPMN |
| [010](#adr-010-documents-in-the-portal-database-with-an-internal-api) | Documents in the portal database with an internal API |
| [011](#adr-011-authorizationseeder-fails-the-deployment) | `AuthorizationSeeder` fails the deployment on real errors |
| [012](#adr-012-the-engine-is-the-boundary-for-policyholders) | The engine is the boundary for policyholders |
| [013](#adr-013-flowset-control-is-the-administrators-console) | Flowset Control is the administrator's console; staff work in Tasklist |

## ADR-001: OpenShift with Kustomize instead of Docker Compose

### Status

Accepted. Deviates from `docs/EXAMPLE_STANDARDS.md` §6 (compose) and from the "`docker compose up` then
`./mvnw spring-boot:run`" run path of §8.

### Context

The example is about Operaton in an enterprise-style deployment: several replicas, routes, probes, restricted
security contexts, images built in the platform. Compose shows none of that. Three ways to describe an OpenShift
deployment were considered:

1. **Kustomize** (built into `oc`): plain Deployments, one StatefulSet, Services, Routes; a `base` and overlays.
2. **Helm**: parameterizable, `helm install/uninstall`, but the resources hide behind templating and it is one more
   tool.
3. **Operators** (Keycloak operator, CloudNativePG): the most OpenShift-native, but 1-1.5 GB extra RAM in a tight
   budget, a slower and more fragile installation through OLM, and less visible structure.

### Decision

Kustomize manifests in `openshift/base` with the overlays `demo` (two replicas for engine, Flowset Control, Flowset
Tasklist, Keycloak) and `lean` (Keycloak and Flowset Control once). The images are built inside the cluster
(`oc start-build --from-dir`), so no registry is needed. `deploy.sh`, `teardown.sh` and `smoke.sh` wrap the
lifecycle. `docker-compose.yml` is not provided; the Testcontainers fixture is the local, containerized run.

### Consequences

- Readable, no operator RAM; Keycloak clustering and PostgreSQL are written by hand (ADR-007).
- `openshift/render-test.sh` validates the rendering without a cluster (replicas, pinned images, Routes, limits,
  schemas); a real cluster is needed for everything behavior-related (pending verification, see README).
- Checklist items about compose do not apply; their replacement is `./deploy.sh` and its smoke check.

## ADR-002: WildFly distribution configured in `standalone.xml`

### Status

Accepted. Deviates from `docs/EXAMPLE_STANDARDS.md` §7 (Spring Boot application, `application.yaml`, `demo/demo`
through `operaton.bpm.admin-user`). The portal is the Spring Boot application of the example.

### Context

An enterprise-style OpenShift setup runs a server distribution with a process application WAR. The WildFly
distribution (`operaton/wildfly:2.2.2-jdk21`) offers exactly that, with its own configuration mechanism: the engine
is a subsystem (`operaton-bpm-platform`) of `standalone.xml`, not a `bpm-platform.xml` file as on Tomcat. The design
spec planned `bpm-platform.xml`; the first image build showed it is not the mechanism of this distribution.

### Decision

`engine/configure.cli` runs at image build time (offline, embedded server) and writes the PostgreSQL datasource
and the default engine with its plugin list (Spin, Connect, Keycloak identity, ai-llm, startup lock) into
`standalone.xml`. Values that differ per environment stay WildFly expressions resolved from the container
environment at start (`${env.DB_URL}`, `${env.KEYCLOAK_URL}`, ...). `SKIP_DB_CONFIG=true` stops the distribution's
start script from rewriting the datasource. Only the REST API (HTTP Basic filter) and the process application are
deployed; Cockpit, Tasklist, Admin and the welcome page are removed. Keycloak plugin, ai-llm connector and the
Capitol plugin are WildFly modules.

### Consequences

- The engine configuration is reviewable in one script; there is no `bpm-platform.xml` in the repository.
- `demo/demo` is a realm user (group `operaton-admin`), not an engine property; users are seeded in the realm
  JSON, grants by `AuthorizationSeeder`.
- The Docker build needs the Maven artifacts first (ADR-003); the images run under an arbitrary UID in group 0.
- A version bump touches only the `FROM` tag: the Dockerfile unpacks the REST WAR by pattern and renames the
  distribution's Connect plugin jar to the version-less name its replaced `module.xml` lists.

## ADR-003: Multi-module build

### Status

Accepted. Deviates from `docs/EXAMPLE_STANDARDS.md` §2 (single `src/` tree).

### Context

The example ships several deployables with different lifecycles: an engine plugin JAR (WildFly module), the
process application WAR, the Spring Boot portal, the Java worker, and a WildFly image that needs them all.

### Decision

A Maven reactor and a Gradle multi-project build in the example root with the modules `engine-plugin`,
`process-application`, `engine`, `portal`, `worker-java` and `integration-tests`; the Bash worker has no Maven
module. Both builds stage the artifacts the Dockerfiles copy (`<module>/target/docker` or `build/docker`, passed as
the build argument `ARTIFACTS`); the ITs build the images with `ImageFromDockerfile` from the example root and
depend on the packaged artifacts. The repository root aggregators include the example as one project. Every
dependency change goes into both builds; BOMs only (`operaton-bom`, `spring-boot-dependencies`, the Testcontainers
BOM).

### Consequences

- The portal uses Spring Boot 4.1's managed **JUnit 6**; the other modules use JUnit **5.11.4**. Pinning the portal
  to 5 would contradict "never pin what a BOM manages"; two JUnit generations coexist in one example.
- Testcontainers stays 1.21.3 in all modules through its BOM (the portal pins it against Boot's managed 2.x line).
- Gradle IT tasks depend on the engine and process-application staging; Maven failsafe runs after `package`.

## ADR-004: Ollama on the Mac through crc `host-network-access`

### Status

Accepted. Supersedes the design spec's wording (section 6.1: `OLLAMA_HOST=0.0.0.0`).

### Context

The cluster VM has no GPU, so Ollama runs natively on the Mac (Metal). The pods must reach it. The spec proposed
`OLLAMA_HOST=0.0.0.0`, which exposes the unauthenticated Ollama API to the whole local network.

### Decision

Ollama keeps listening on `127.0.0.1`. `deploy.sh` sets `crc config set host-network-access true`; OpenShift Local's
user-mode network then forwards `host.crc.testing` to the Mac's localhost. The pods use
`OLLAMA_BASE_URL=http://host.crc.testing:11434/v1`. The option takes effect when the VM starts, so `deploy.sh`
stops with the instruction `crc stop && ./deploy.sh` if it was just switched on in a running cluster. The ai-llm
plugin allows insecure HTTP because the host is not a loopback address. `smoke.sh` checks from a pod that Ollama
answers and has both models.

### Consequences

- Nothing is opened to the local network.
- The setting is a crc property and is not verified on a real cluster yet (see README, pending verification).

## ADR-005: Default build without Ollama, LLM paths behind `-Pllm`

### Status

Accepted. Deviates from `docs/EXAMPLE_STANDARDS.md` §5 for one integrated system.

### Context

Standards ask for every integrated system as a container. A model container needs about 4.8 GB of models plus a
2.7 GB image, and CPU-only inference is slow, so it does not fit CI or a quick `./mvnw verify`.

### Decision

The default build starts everything except Ollama. A claim is reported through the real portal; the instance stops
with an incident at `Task_ClassifyClaim`; the test moves it past the classification with **process instance
modification** (cancel the transition instance, `startBeforeActivity` `Gateway_Coverage` with the classification
variables of the path) and drives the rest through the real workers, Mailpit and the real authorization setup.
Claims in the default build carry no image, or a PDF where a document is needed, because a valid image would
correctly raise an incident without a vision model. The `llm` profile (`-Pllm`, Gradle property `-Pllm`) runs
only the `llm`-tagged tests against `ollama/ollama` with the real models: the real start event for a covered and an
uncovered claim, and a fixture photo through the vision check.

### Consequences

- The incident at the classification is part of each default path's history (the test asserts it is resolved).
- The classification step is covered only by `-Pllm`; its failure behavior (incident) is pinned in the default build
  with an unreachable `OLLAMA_BASE_URL`.
- The cost of `-Pllm` is documented in the README (download sizes, run time).

## ADR-006: `EngineStartupLockPlugin` for the first schema creation

### Status

Accepted

### Context

Two engine replicas starting at the same time on an empty database both create the Operaton schema and the rows its
own startup locks rely on. They collide (duplicate key on `ACT_GE_PROPERTY`) and one engine fails to start, which
would make the first `./deploy.sh` flaky.

### Decision

The plugin `EngineStartupLockPlugin`, registered last, takes a PostgreSQL advisory lock in `postInit` (the data
source is ready, the schema operations follow) and releases it in `postProcessEngineBuild`, so the replicas build
their engines one after the other, including the work of the other plugins in `postProcessEngineBuild`. A replica
waits at most five minutes. The readiness and startup probes of the engine look at the engine list so that a pod
whose engine failed to build (and may hold the lock) is replaced.

An alternative was considered: an init Job that creates the schema once before the engines start. It needs a second
image or script, its own ordering and failure handling, and it would hide the problem from the ITs, which start
replicas on an empty database as well (`EngineIT` covers a second replica).

### Consequences

- Replicas start serially on first start; later starts do not wait.
- The lock is a session lock: if an engine fails while holding it, it is released when the server stops.

## ADR-007: Keycloak clustering with the default `jdbc-ping` stack

### Status

Accepted. Supersedes the design spec's wording (section 6.1: Kubernetes cache stack with a headless Service).

### Context

Two Keycloak replicas share sessions through Infinispan; the replicas must find each other. The `kubernetes` stack
(DNS_PING with a headless Service) is deprecated in Keycloak 26.6.

### Decision

`KC_CACHE=ispn` and no stack override: Keycloak 26.6's default `jdbc-ping` registers each pod's address in a table
of schema `keycloak`; the pods then talk on the JGroups ports 7800 and 57800. No headless Service is needed.

### Consequences

- Fewer resources, no deprecated option; the discovery depends on the database Keycloak already uses.
- No NetworkPolicy may block 7800/57800 (the project has none). Cluster formation and session survival after a pod
  loss are pending verification on a real cluster.
- The realm import runs under Keycloak's own bootstrap lock, so two pods importing at the same time are safe.

## ADR-008: Keycloak external hostname and dynamic back channel

### Status

Accepted

### Context

Browsers reach Keycloak at `https://keycloak.apps-crc.testing` (edge TLS). Pods should not depend on resolving that
Route or on trusting the router's certificate for their server-to-server calls, but tokens must carry one issuer.

### Decision

`KC_HOSTNAME=https://keycloak.apps-crc.testing` fixes the issuer and all browser endpoints.
`KC_HOSTNAME_BACKCHANNEL_DYNAMIC=true` lets pods call `http://keycloak:8080` and receive token, key and user-info
endpoints on that address. The engine plugin, the portal (OIDC back channel) and Flowset Control use the internal address (the workers never call Keycloak: they use HTTP Basic against the engine);
the portal reads Keycloak's discovery document internally and takes issuer and login endpoints from it
(`KeycloakClientRegistrations`); Flowset Control is configured without discovery (external authorization endpoint,
internal token, keys and user info). `KC_PROXY_HEADERS=xforwarded` accounts for TLS ending at the router.

### Consequences

- No pod needs the Route's DNS name or the router CA.
- The realm has `sslRequired: none` because the internal address is plain HTTP; this is a development setup and the
  README says so.

## ADR-009: Amounts as whole euros, generated forms, terms inlined in the BPMN

### Status

Accepted

### Context

- User tasks are rendered by Flowset Tasklist; the generated forms (`operaton:formData`) have no decimal type.
- The LLM system prompt contains the terms summary; a classpath text file cannot be read by a connector input
  without a script engine.

### Decision

- `statedAmount` and `settledAmount` are `Long`, whole euros. The shared design names said Double; the large-claim
  threshold is `settledAmount >= 10000`.
- User task forms are generated forms in the BPMN, not embedded HTML; the review form shows claim data, the
  classification, the photo advice and a link to the portal (`portalClaimUrl`).
- The terms summary lives inline in the BPMN as the `systemPrompt` input (CDATA); there is no separate
  `avb-privathaftpflicht.txt`.

### Consequences

- No cents; a real system would use a decimal type and a form mechanism that supports it.
- Prompt edits happen in the BPMN.
- Whether Flowset Tasklist renders the generated forms as expected is pending verification on a cluster; the
  fallback is Flowset's own form mechanism.

## ADR-010: Documents in the portal database with an internal API

### Status

Accepted

### Context

The Bash external task client reads `File` variables as text and never writes them, so documents cannot travel as
process variables to the photo check. Variables should also stay small and free of personal documents.

### Decision

Documents (images and PDFs, at most 10 MB each, type checked by magic bytes) are stored in schema `portal`
(`bytea`). The workers get them only through the portal's internal API, authenticated with the shared token in
`X-Internal-Token`; the process variables hold only routing data, classification, decisions and amounts.

### Consequences

- The portal is a runtime dependency of the Bash worker; its API is the stable contract (see 05).
- Known demo limitation: `/internal/**` is served on the portal's only port, so the public Route
  (`portal.apps-crc.testing`) reaches it too. The shared token (compared in constant time) is the only boundary
  there; a production setup would serve the internal API on a second port that only a cluster-internal Service
  exposes (in Spring Boot an extra connector plus a port check in the filter chain), or put it behind a
  NetworkPolicy-protected Service of its own. Not done here: it would add a second connector and Service for a
  demo with throwaway secrets.
- Large documents load fully into memory; fine for a demo with a size limit.
- Payments are records in the same database; `payment-instruct` is idempotent per claim.

## ADR-011: `AuthorizationSeeder` fails the deployment

### Status

Accepted

### Context

The seeder runs at every deployment of the process application, on several replicas. Two replicas may create the
same grant at the same time. A failure of any other kind leaves the engine running without grants, which is a
security-relevant silent failure.

### Decision

A create that loses against another replica (unique constraint) is merged into the winner's grant; an update that
loses is accepted if the winner holds the wanted permissions. Any other save failure fails the deployment of the
process application, so the pod does not become ready with missing grants.

### Consequences

- A misconfiguration makes a pod fail to deploy loudly (intended).
- `EngineIT` pins the race behavior with a second replica and the failure behavior with an unsaveable grant.

## ADR-012: The engine is the boundary for policyholders

### Status

Accepted

### Context

The portal logs policyholders in with the client `capitol-portal`, which allows direct grants. A policyholder can
therefore obtain a token for the portal with a password, and cannot be prevented from sending HTTP Basic credentials
to `/engine-rest` by the portal's own checks.

### Decision

Engine authorizations (nothing for policyholders) plus the realm role `engine-user`, enforced in the identity check
of the engine's Keycloak client (direct-grant flow `capitol-engine-direct-grant`), are the boundary. Flowset Control
admits administrators only through its browser flow (ADR-013). Negative ITs prove each boundary with a positive
control.

### Consequences

- A policyholder's credentials against the engine get HTTP 401 by design (not 403).
- The realm uses `sslRequired: none` and dev passwords; do not reuse it outside a demo.

## ADR-013: Flowset Control is the administrator's console

### Status

Accepted

### Context

Flowset Control talks to the engine with one technical user configured in the Deployment (`demo`, group
`operaton-admin`, every permission), whoever is logged in to Control. Admitting all staff to Control would let a
case handler see and change every claim, modify instances and read the history of other claim types: the engine's
authorizations (6.2 of the design, `AuthorizationSeeder`) would not apply to anything done in Control. Flowset
Tasklist instead sends the user's own HTTP Basic credentials to the engine.

### Decision

The client `flowset-control` admits only the realm role `admin`, which only the group `operaton-admin` carries
(browser flow `capitol-admin-browser` with the gate `capitol-admin-gate`, like the engine's `engine-user` gate).
Case handlers and the department head work in Flowset Tasklist with their own credentials and open the claim's
documents read-only in the portal. The unused `flowset-tasklist` client is removed from the realm.

### Consequences

- The authorization boundaries of the design hold for every staff member; `RealmIT` pins that `bheisterkamp`,
  `bstromberg` and policyholders are refused at Control and `demo` is admitted.
- The department head has no Control view of the claims (no process diagrams, no overview of all instances); a
  read-only Control for him would need Control to call the engine with the user's own identity.
