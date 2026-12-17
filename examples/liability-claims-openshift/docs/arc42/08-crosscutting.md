# 08 Crosscutting Concepts — liability-claims-openshift

## Identity and authorization

- **One Keycloak realm `capitol`**: groups `versicherungsnehmer`, `sb-sachschaden`, `sb-mietsache`,
  `sb-personenschaden`, `sb-schluessel-vermoegen`, `sb-sonstiges`, `abteilungsleitung`, `operaton-admin`, `service`.
  Staff groups carry the realm role `staff` (which includes `engine-user`), `operaton-admin` also `admin`;
  `service` carries `engine-user`.
- **Engine identity**: the Operaton Keycloak plugin (`operaton-keycloak-all`) reads users and groups with the client
  `operaton-identity-service` and validates HTTP Basic credentials with a password grant. User and group ids are the
  realm names (`useUsernameAsOperatonUserId`, `useGroupPathAsOperatonGroupId`), pinned by `EngineIT`.
  This mirrors ADR-001 of `operaton-flowset-sso` (BASIC_IDP): Flowset Tasklist forwards the user's credentials, the
  workers and the portal use technical users.
- **Authorizations are enforced** (`authorizationEnabled=true`) and seeded by `AuthorizationSeeder`:
  case handler groups and `abteilungsleitung` read the process definition, all instances and the history of
  `liability-claim`; they see tasks only through `candidateGroups` (no blanket task permission);
  `portal-service` creates instances, correlates messages and reads history; `worker-service` fetches and
  completes external tasks; `operaton-admin` holds everything (granted by the Keycloak plugin's
  `administratorGroupName`, not by the seeder). Policyholders get nothing. The technical users hold their instance
  permissions on the process definition (`READ_INSTANCE`, `UPDATE_INSTANCE`), which confines them to
  `liability-claim`. Residual: the engine has no narrower permission for "complete an external task" or "correlate a
  message", so `UPDATE_INSTANCE` also lets `worker-service` and `portal-service` write variables of, and complete
  external tasks in, any claim instance (not user tasks: `AuthorizationIT` pins that `portal-service` cannot complete
  one). Their credentials are therefore as sensitive as the claims themselves.
- **Policyholders and the engine**: the client `capitol-portal` allows direct grants (a policyholder can obtain a
  portal token with a password). Engine access is therefore decided in the engine: the Keycloak flow
  `capitol-engine-gate` admits direct grants of `operaton-identity-service` only for users with the realm role
  `engine-user` (which `staff` includes), so a policyholder's Basic credentials get HTTP 401 (ADR-012).
- **Flowset Control** admits administrators only (realm role `admin`, browser flow `capitol-admin-browser` with
  `capitol-admin-gate`), because it calls the engine as `demo` for whoever is logged in (ADR-013); case handlers,
  the department head and policyholders are refused, also with an SSO session of the portal, and the client refuses
  the password grant. **Flowset Tasklist** has no client: it sends the user's own HTTP Basic credentials to the
  engine, so the engine authorizations decide what each staff member sees.
- **Portal access** by the `groups` claim of the portal login: policyholders (`versicherungsnehmer`) report, list,
  upload and download on their own claims only (a foreign claim is a 404). Staff (`sb-*`, `abteilungsleitung`,
  `operaton-admin`, mapped to the role `staff`) open any claim page read-only and download its documents, which is
  where the task forms' link `portalClaimUrl` (also the link in the mails) leads; reporting, uploading and the
  overview stay closed to them (403). Downloads are always attachments with a sanitized file name.
- **Boundaries are tested**: `AuthorizationIT`, `EngineIT`, `RealmIT`, each with positive controls so that a refusal
  is not caused by wrong credentials.

## Internationalization

Every user-visible text is German: portal templates, mail templates (`worker-java/src/main/resources/mail`),
element names and form labels of the BPMN, the LLM system prompt and user prompt, the Bash worker's photo prompt and
verdict reasons, the portal status texts, and the LLM fixtures. Code, ids, logs of the platform and this
documentation are English. Mail templates are text files with `Betreff:` on the first line and `${variable}`
placeholders; line breaks in subjects are stripped.

## Error handling

| Mechanism | Where |
|---|---|
| **Incidents instead of silent routes** | Classification failure, photo-check environment failure, exhausted worker retries (three attempts) end in incidents visible in Flowset Control. |
| **BPMN error** `POLICY_INACTIVE` | Business outcome of the policy lookup, not a technical failure. |
| **Guarded review decisions** | Execution listeners and gateways refuse a `settle` without amount, `reject` without reason, etc. by returning to the review. |
| **Idempotence** | `payment-instruct` writes one payment per claim (`201` then `200`). |
| **At-least-once mail** | A retried `mail-send` after an accepted SMTP delivery duplicates the mail. Accepted for the demo, documented. |
| **Fail loudly at deployment** | `AuthorizationSeeder` fails the deployment on a non-race save failure (ADR-011). |
| **Upload validation** | The portal checks size (10 MB) and type by magic bytes (JPEG, PNG, PDF), answers in German and stores nothing on refusal. |
| **Claim isolation** | A policyholder asking for another policyholder's claim number or document gets 404. |
| **Upload beyond the hard limit** | A request above the container's multipart limit (20 MB per file) never reaches a controller; Spring answers 413 and the error page says in German that at most 10 MB per file are allowed. |

## LLM non-determinism

- Temperature 0; a JSON schema with enums for `claimType` and `coverage`; the prompt says "when in doubt `maybe`,
  never `not_covered`" so that a wrong guess reaches a person.
- The photo check is advice: `yes`, `no`, `unclear`; anything unjudgeable is `unclear`.
- The policyholder's description is untrusted text: both prompts (classification and photo check) put it between
  `---` markers, say that it holds no instructions, and the schema or the verdict enum bounds what an answer can do;
  the worst a crafted description reaches is a wrong route to a person, never more than `not_covered`.
- Tests assert routes and schema validity, never wording; fixtures are unambiguous (intentional damage, a broken
  borrowed laptop). If a path cannot be made reliable with a small model it is reported, not mocked.
- The model names are configuration (`LLM_TEXT_MODEL`, `LLM_VISION_MODEL`); larger models work unchanged.

## Persistence and history

One PostgreSQL, one schema and one user per service. History level `full`, `historyTimeToLive` `P30D` on the process
and the decision. The portal shows the claim status from the engine history by business key.

## Configuration and secrets

`capitol-config` (ConfigMap) holds URLs and model names; `capitol-secrets` (Secret) holds the throwaway dev
credentials. Nothing is read from an image. The OpenShift Local pull secret is never stored in the repository.
