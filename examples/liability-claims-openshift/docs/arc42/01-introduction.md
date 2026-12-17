# 01 Introduction and Goals — liability-claims-openshift

## Business Context

Capitol Versicherung AG (fictional) insures private liability (Privathaftpflicht). A policyholder reports a claim in
the Capitol portal with a description, an estimated amount and photos or invoices. The process then

1. checks that the policy is active,
2. lets an LLM classify the claim (claim type) and assess its coverage,
3. rejects explicitly uncovered claims by mail,
4. routes everything else to the case handler responsible for the claim type, who settles, rejects, requests
   documents or asks the department head,
5. requires the department head's approval (four eyes) when the settled amount is 10,000 EUR or more, and
6. instructs the payment and informs the policyholder.

The example shows Operaton in an enterprise-style deployment: **WildFly on a local OpenShift cluster**, operated
with Flowset Control and Tasklist, secured by Keycloak, on PostgreSQL, with two replicas of every platform app.

## Quality Goals

| Priority | Quality Goal | Scenario |
|---|---|---|
| 1 | **Honest decisions** | Only the explicit "not covered" outcome of the LLM ends a claim automatically; everything else reaches a person. The photo check is advice only. A model that never returns valid JSON produces an incident, not a silent route. |
| 2 | **Access like in a regulated setting** | Engine authorizations are on. Policyholders have no engine access; a case handler sees only the tasks of their claim type; `portal-service` cannot complete a task. |
| 3 | **Resilience of the platform apps** | Killing one pod of the engine, Flowset Control, Flowset Tasklist or Keycloak does not break the demo (two replicas, shared PostgreSQL). |
| 4 | **Reproducibility** | One command (`./deploy.sh`) brings up cluster and platform, one command tears it down; no registry, images are built in the cluster. |
| 5 | **Testability** | Every path runs against real containers; LLM paths run against a real Ollama behind `-Pllm`. "Green means really tested." |

## Stakeholders

| Role | Expectations |
|---|---|
| **Policyholder** (`pwagner`, `mkoenig`, `sbecker`) | Report a claim, upload documents when asked, see the status, receive mails. |
| **Case handler** (`bheisterkamp`, `usteinke`, `tsteinke`, `eburstedt`, `jschirrmann`) | Find the tasks of their claim type in Tasklist, see the LLM classification and the photo advice, decide. |
| **Department head** (`bstromberg`) | Approve large claims, answer questions of case handlers. |
| **Administrator** (`demo`) | Monitor instances and incidents in Flowset Control. |
| **Platform evaluator** | See Operaton, Flowset, Keycloak and an LLM working together on OpenShift on one laptop. |
