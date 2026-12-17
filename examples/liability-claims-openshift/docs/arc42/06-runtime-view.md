# 06 Runtime View — liability-claims-openshift

## Scenario 1: covered claim, settled below the threshold

```mermaid
sequenceDiagram
    actor PH as Policyholder
    participant P as Portal
    participant E as Engine
    participant JW as Java worker
    participant LLM as Ollama
    participant BW as Bash worker
    actor CH as Case handler
    participant M as Mailpit
    PH->>P: report claim (description, amount, photos)
    P->>P: store claim and documents
    P->>E: start liability-claim (business key = claim number)
    JW->>E: policy-lookup (policy active)
    E->>LLM: llm-extract (claimType, coverage, reasoning)
    E->>E: Gateway_Coverage: not "not_covered"; DMN responsibility
    BW->>E: photo-check (images from the portal, vision model)
    CH->>E: Task_ReviewClaim: settle 850 EUR (Tasklist)
    JW->>P: payment (idempotent)
    JW->>M: settlement mail
    E->>E: EndEvent_Settled
```

## Scenario 2: not covered

The classification returns `not_covered`; the flow sets `rejectionReason` from the model's reasoning, the Java worker
sends the rejection mail, the instance ends at `EndEvent_Rejected`. No person sees the claim. An inactive policy
takes the same path from the `POLICY_INACTIVE` boundary event ("no active policy") without calling the model.

## Scenario 3: large claim

After `settle`, `Gateway_LargeClaim` routes amounts of 10,000 EUR or more to `Task_ApproveLargeClaim`
(`abteilungsleitung`). Approve leads to payment and settlement; send back returns to `Task_ReviewClaim` with the
comment. The decision values are guarded: a settle without amount returns to the review instead of raising an
incident.

## Scenario 4: documents requested

`request-documents` sends the document request mail and waits at an event-based gateway for the message
`documents-uploaded` (the portal correlates it when the policyholder uploads) or a 14-day timer. After the timer a
reminder is sent and a second 14-day wait follows; then the case handler decides. An upload arrives through the
portal only while documents are requested; the instance returns to the photo check and the review.

## Scenario 5: engine pod lost

The second replica serves REST calls and runs jobs; the Service stops routing to the deleted pod; the Deployment
creates a new one, which waits for the startup lock (only relevant on an empty database) and then reports ready
once `GET /engine-rest/engine` lists `default`.

## Scenario 6: failures

| Failure | Behaviour |
|---|---|
| Classification fails (model unreachable, or never schema-valid JSON) | The job ends in an incident at `Task_ClassifyClaim` (Flowset Control), never in a route. Pinned by `EngineIT` with an unreachable `OLLAMA_BASE_URL`. |
| Ollama unreachable during the photo check | The Bash worker exits non-zero, the client retries, the engine raises an incident. Pinned by `PhotoCheckIT`. |
| No photo, unreadable image | `photoCheck = unclear` with a reason, never `no`. |
| Payment step run twice (lost completion) | One payment record. Pinned by `JavaWorkerIT`. |
| Mail step retried after SMTP accepted | A duplicate mail is possible (at-least-once). |
| Start response lost after the engine started | Orphan instance without a claim in the portal (the portal deletes the claim on a failed start). |
