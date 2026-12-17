# 12 Glossary — liability-claims-openshift

| Term | Definition |
|---|---|
| **Privathaftpflicht** | German private liability insurance; covers damages the policyholder causes to third parties. |
| **Schaden, Schadenfall** | A damage, a claim. The process `liability-claim` handles one claim; the business key is the claim number `CLM-YYYY-NNNNNN`. |
| **Versicherungsnehmer** | Policyholder; the portal's users, group `versicherungsnehmer`. |
| **Sachbearbeiter (sb-\*)** | Case handler; one group per claim type. |
| **Abteilungsleitung** | Department head (Bernd Stromberg); approves large claims and answers questions. |
| **Police** | Policy; seeded in the portal database (`PHV-100001` to `PHV-100003`). |
| **Großschaden** | Large claim, settled amount of 10,000 EUR or more; needs the department head's approval. |
| **OpenShift Local (crc)** | Single-node OpenShift cluster in a VM on the developer's machine. |
| **Route** | OpenShift's HTTP(S) entry to a Service; here `*.apps-crc.testing` with edge TLS. |
| **Kustomize** | Template-free customization of Kubernetes manifests; `oc apply -k`. |
| **BuildConfig / ImageStream** | OpenShift objects that build an image in the cluster and name it for the Deployments. |
| **Restricted SCC** | OpenShift's default security context constraint: arbitrary UID, group 0, no root. |
| **WildFly distribution** | `operaton/wildfly`, the engine as a subsystem of the WildFly application server. |
| **`configure.cli`** | WildFly CLI script that writes datasource and engine configuration into `standalone.xml`. |
| **ai-llm connector** | `io.github.kthoms.operaton.connector.ai-llm`; connector `llm-extract` returns JSON validated against a schema. |
| **Ollama** | Local model server; runs on the Mac, text model `qwen2.5:3b`, vision model `qwen2.5vl:3b`. |
| **External task** | Service work done by a worker that fetches, locks and completes tasks over REST (topics `policy-lookup`, `mail-send`, `payment-instruct`, `photo-check`). |
| **Flowset Control / Tasklist** | Community UIs for monitoring and administration, and for user tasks. |
| **BASIC_IDP** | Engine REST authentication with HTTP Basic checked against Keycloak (see ADR-001 of `operaton-flowset-sso`). |
| **jdbc-ping** | JGroups discovery through a database table; Keycloak's default cluster stack. |
| **Mailpit** | SMTP sink with a web UI; every mail of the demo ends there. |
| **`llm` profile** | Maven profile / Gradle property `-Pllm` that runs only the model-backed tests. |
