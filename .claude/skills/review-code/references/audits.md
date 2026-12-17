# Step 6 audits — main-thread, same turn as reviewer dispatch

Each audit is a **trigger** (decided from the changed-file list) and a **procedure** you run yourself with Read/Grep, synchronously, in the turn that dispatches the reviewers. They are deliberately not delegated: they catch what reviewers who focus on the diff window systematically miss, and they must be done before synthesis.

Every CRITICAL raised here needs a `VERIFIED:` line (file:line + snippet, docs URL + section, or script output), exactly like a reviewer's.

---

## Built-in 1 — Test quality (ALWAYS RUNS)

**1a — Inline stubs.** For each changed test file: does it import the function under test from source, or define its own copy inline? A test that tests its own arithmetic passes forever regardless of the real code. → WARNING with file:line.

**1b — Silent ignore (schema ↔ runtime).** For each new or changed field in any schema or type in the diff: find where runtime code reads it. Defined but never read → CRITICAL ("users can configure this and it does nothing"). Also the reverse: runtime stopped reading a field the schema still accepts. High-risk shapes: filter/condition/rule fields; cadence/interval/proration fields; new optional API body fields (does the service pass them through, does storage persist them); new migration columns no query selects.

**1c — Adversarial coverage, three rounds.**
- Round 1: categorize every test case in changed test files as HAPPY PATH or ADVERSARIAL (error, invalid input, auth rejection, empty/null/zero, partial failure, concurrency, boundary, malformed, duplicate, timeout, rollback). Over 80% happy-path → WARNING naming the missing categories.
- Round 2: for each changed non-test file, list the adversarial cases that SHOULD exist and don't — inputs that break assumptions, dependencies failing mid-operation, what a malicious tenant could do, two requests racing, exactly-at-threshold boundaries. Each → WARNING.
- Round 3: combinations and cascades — concurrent + partial failure + retry; step 2 failing after step 1 committed; cache stale after a failed write. SUGGESTION unless it involves data corruption or financial accuracy, then WARNING.

---

## Built-in 2 — Real E2E coverage (ALWAYS RUNS; feeds Step 10)

**Trigger:** any changed file matching `CRITICAL_GLOBS`. No match → record the exemption category and reason, done.

For each matching file: identify what it exposes (a route and its methods, a service function, a handler). Search your E2E directories for a spec that exercises it at a **real boundary** — real HTTP through the real handler, a real browser, a real datastore. Then:
- No real spec → CRITICAL.
- Spec covers only the happy path → CRITICAL (needs auth rejection, validation failure, error responses, read-back after mutation).
- A file under the E2E directory that mocks the datastore or imports the handler in-process → CRITICAL ("integration test mislabeled as E2E"). Mechanical check: grep E2E dirs for your mocking framework's mock calls and for direct client imports paired with a mock.
- Spec exists but has not been EXECUTED in-session against this tree with green output → CRITICAL. Existence is not execution.

Print a table, one line per file, then hand the result to Step 10.

---

## Your audits — extension point

### Green means really tested (the domain invariant)

**Trigger:** the diff touches an example's tests (`examples/*/src/test/**`), its build files (`examples/*/pom.xml`, `examples/*/build.gradle.kts`), its `docker-compose.yml`, or any integration it tests.

1. **The ITs run in both builds** — `pom.xml` declares `maven-failsafe-plugin` with the `integration-test` and `verify` goals, and the IT classes are named `*IT`; Gradle's `test` task picks up the same classes. A change that makes failsafe run zero ITs, excludes an IT, or adds `@Disabled` without the user's stated reason → CRITICAL (`docs/EXAMPLE_STANDARDS.md:46-51`).
2. **Real systems only** — every IT starts PostgreSQL and each integrated external system via Testcontainers (`@Testcontainers`, `@Container`); grep the diff and the test tree for `h2`, `jdbc:h2`, `Mockito.mock(` / `@MockBean` / WireMock standing in for an integrated system → CRITICAL (`docs/EXAMPLE_STANDARDS.md:80-84`, `AGENTS.md:25-27`).
3. **End to end** — each process test deploys, starts, drives every wait state and asserts the end event; happy path plus at least one alternative or error path; Awaitility, never `Thread.sleep` (`docs/EXAMPLE_STANDARDS.md` §5). Missing → CRITICAL; `Thread.sleep` → CRITICAL.
4. **Evidence** — a claim that the example is green quotes failsafe's `Tests run:` line with a count above 0 (and the Gradle result). "BUILD SUCCESS" alone → WARNING.

```
GREEN-MEANS-TESTED AUDIT:
- ITs in both builds: OK — failsafe declared (pom.xml:115), LoanPlatformIT
- Real systems: CRITICAL — Keycloak replaced by WireMock in src/test/java/.../XIT.java:40
- End to end: OK
- Evidence: WARNING — no Tests run: line quoted
```

### BPMN ↔ worker contract (localized from the wire-contract check)

**Trigger:** the diff touches a BPMN/DMN model (`examples/**/*.bpmn`, `examples/**/*.dmn`) or an external-task worker / delegate.

For each changed model or worker: (1) every `operaton:topic` of an external service task has a worker subscribed to exactly that topic name, and every subscribed topic exists in a deployed model; (2) the process variables a worker reads and writes match the names and types the model's expressions, gateway conditions and DMN inputs use; (3) every BPMN error code a worker throws has a matching boundary or event-subprocess error event. Mismatch → CRITICAL with both file:lines (the model line and the worker line).

### Config existence (localized)

**Trigger:** the diff adds a required configuration value: an environment variable in `docker-compose.yml`, a Keycloak client/role/user in the realm seed, an engine or worker property.

Check that it is provided everywhere the example runs: the `docker-compose.yml` service, the Testcontainers setup of the ITs, and the README's run instructions. Missing in one of them → CRITICAL (the IT passes while `docker compose up` fails, or the reverse).
