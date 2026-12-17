# 03 Context and Scope — liability-claims-openshift

## Business Context

```
 Policyholder ──(report claim, upload documents, status)──▶ ┌───────────────────────┐
                                                           │  Capitol claims       │
 Case handler ──(Tasklist: review claims)────────────────▶ │  platform             │ ──(mails)──▶ Mailpit
 Department head ──(Tasklist: approve, answer)───────────▶ │  (OpenShift, ns       │
 Administrator ──(Flowset Control: monitor, incidents)───▶ │   "capitol")          │ ──(LLM)────▶ Ollama on the Mac
                                                           └───────────────────────┘
```

| Partner | Interface |
|---|---|
| Policyholder | Portal (browser, OIDC login through Keycloak); mails read in Mailpit |
| Case handler, department head | Flowset Tasklist (HTTP Basic with the Keycloak login, forwarded to the engine); the claim page and documents in the portal, read-only (link in the task form) |
| Administrator | Flowset Control (OIDC, administrators only: Control calls the engine as `demo`, ADR-013); the engine REST API |
| Ollama (on the Mac) | OpenAI-compatible `/v1` (engine, ai-llm connector) and native `/api/chat` (Bash worker) |
| Mailpit | SMTP port 1025 (Java worker), web UI and API on the Route |

## Technical Context

| From | To | Protocol | Notes |
|---|---|---|---|
| Browser | Routes `*.apps-crc.testing` | HTTPS (edge TLS at the router) | One Route per UI; the engine Route serves `/engine-rest` only |
| Pods | Keycloak | HTTP `keycloak:8080` | Back channel; issuer and browser endpoints stay `https://keycloak.apps-crc.testing` (ADR-008) |
| Portal | Engine | REST, HTTP Basic as `portal-service` | Start instances, correlate `documents-uploaded`, read history |
| Workers | Engine | REST external-task API, HTTP Basic as `worker-service` | Topics `policy-lookup`, `mail-send`, `payment-instruct`, `photo-check` |
| Workers | Portal | HTTP, header `X-Internal-Token` | Policies, documents, payments (internal API) |
| Engine, Bash worker | Ollama | HTTP `host.crc.testing:11434` | Reaches the Mac's `127.0.0.1` through crc `host-network-access` (ADR-004) |
| All services | PostgreSQL | JDBC `postgres:5432/capitol` | One schema and one user per service |
