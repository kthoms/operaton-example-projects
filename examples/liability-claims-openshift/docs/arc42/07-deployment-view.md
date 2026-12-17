# 07 Deployment View — liability-claims-openshift

## Topology

```
Mac (Apple M4, 32 GB)
├── Ollama (127.0.0.1:11434, Metal GPU)  models qwen2.5:3b, qwen2.5vl:3b   (optionally in OLLAMA_MODELS_DIR)
└── OpenShift Local VM (16 GB, 6 CPUs)                                     (~/.crc, optionally CRC_DATA_DIR)
    └── project "capitol"
        ├── Routes (edge TLS, *.apps-crc.testing)
        │     portal · engine · control · tasklist · keycloak · mailpit
        ├── Deployments
        │     engine ×2 · flowset-control ×2 · flowset-tasklist ×2 · keycloak ×2
        │     portal ×1 · worker-java ×1 · worker-bash ×1 · mailpit ×1
        ├── StatefulSet postgres ×1 (PVC 2 Gi)  database capitol: schemas operaton, keycloak, flowset, portal
        ├── BuildConfigs + ImageStreams  engine, portal, worker-java, worker-bash (binary builds)
        └── ConfigMaps capitol-config, capitol-realm, postgres-init, flowset-tasklist · Secret capitol-secrets
```

Pods reach Ollama as `host.crc.testing:11434`; with crc `host-network-access` the VM's user network forwards this
to the Mac's `127.0.0.1` (ADR-004).

## Overlays

| Overlay | Replicas | Use |
|---|---|---|
| `demo` (default) | engine 2, Flowset Control 2, Flowset Tasklist 2, Keycloak 2; the rest 1 | The design of the example |
| `lean` (`./deploy.sh --lean`) | Flowset Control 1, Keycloak 1; engine and Flowset Tasklist stay 2 | Tight memory; never the engine or Tasklist |

## Routes and sessions

| Route | Service | Notes |
|---|---|---|
| `portal.apps-crc.testing` | portal:8080 | OIDC login through the external Keycloak host |
| `engine.apps-crc.testing` | engine:8080 | `/engine-rest` only |
| `control.apps-crc.testing` | flowset-control:8081 | Cookie `flowset-control-route` pins a browser to a pod (Vaadin session is pod-local); after the pod is lost the user logs in again |
| `tasklist.apps-crc.testing` | flowset-tasklist:8080, plus `/engine-rest` to the engine on the same host | Stateless; credentials stay in the browser |
| `keycloak.apps-crc.testing` | keycloak:8080 | Issuer of all tokens (`KC_HOSTNAME`) |
| `mailpit.apps-crc.testing` | mailpit:8025 | Web UI |

## Probes and resources

| Pod | Readiness | Requests / limit (memory) |
|---|---|---|
| engine | `GET /engine-rest/engine` must contain `"name":"default"` (a port alone says nothing; a failed engine build leaves the list empty and, holding the startup lock, would block the replicas). Startup budget 10 min. | 768 Mi / 1152 Mi |
| keycloak | `/health/ready` on the management port 9000 | 512 Mi / 896 Mi |
| flowset-control | `/actuator/health/readiness` | 512 Mi / 768 Mi |
| flowset-tasklist | `/healthz` (own nginx on 8080) | 32 Mi / 64 Mi |
| portal | actuator health | 384 Mi / 512 Mi |
| postgres | `pg_isready` | 256 Mi / 512 Mi |
| worker-java, worker-bash, mailpit | none that matters (pollers, SMTP sink) | 128 Mi / 256 Mi, 64 Mi / 512 Mi (the request to the vision model, at most 16 MiB of photos base64-encoded, is built in memory), 32 Mi / 128 Mi |

The memory limits of the demo overlay add up to 7.5 GiB (computed from the manifests, not measured).

## Images

The four built images come from `deploy.sh`: `./mvnw package -DskipTests` stages the artifacts under
`<module>/target/docker`, then `oc start-build <name> --from-dir=<context> --follow` builds with the module's
Dockerfile in the cluster. Deployments reference `<name>:dev` through ImageStreams with `lookupPolicy.local`; a
second `deploy.sh` run restarts the rebuilt Deployments. The pods run under OpenShift's restricted SCC (arbitrary
UID, group 0): Dockerfiles `chgrp 0` and `chmod g=u` what is written at run time; the third-party images that expect
root (Flowset Tasklist: nginx on port 80, Flowset Control: working directory) get their own nginx configuration or
an `emptyDir`.

<!-- verify-on-cluster -->
## Verified on a cluster?

Pending. `openshift/render-test.sh` checks the rendered manifests (replicas, pinned images, Routes, limits, schema),
and the integration tests run the same images and realm on Docker. The first real run still has to confirm: Ollama
reachable from the pods through `host-network-access`, the Keycloak cluster forming (JGroups ports 7800 and 57800),
no OOM kills and the rollout surge fitting the node, the ImageStream resolving after a rebuild, Flowset Control's role
mapping for the administrator, the `/engine-rest` path Route of Tasklist, and the measured memory.
