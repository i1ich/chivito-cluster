# chivito-cluster: project plan

## 1. Repository

| Field | Value |
|---|---|
| Name | `chivito-cluster` |
| URL | `github.com/i1ich/chivito-cluster` |
| Visibility | Public |
| Description (GitHub "About") | A Montevideo chivito food truck that survives Friday night on Kubernetes: autoscaling on CPU and queue length, self-healing, Helm, Argo CD GitOps, Prometheus and Grafana. Java 21, Spring Boot, Redis Streams. |
| Topics | `kubernetes` `helm` `argocd` `gitops` `keda` `autoscaling` `kind` `prometheus` `grafana` `gateway-api` `java` `spring-boot` `redis-streams` `k6` |

```bash
gh repo create i1ich/chivito-cluster --public --clone \
  --description "A Montevideo chivito food truck that survives Friday night on Kubernetes: autoscaling on CPU and queue length, self-healing, Helm, Argo CD GitOps, Prometheus and Grafana. Java 21, Spring Boot, Redis Streams."
cd chivito-cluster
gh repo edit --add-topic kubernetes,helm,argocd,gitops,keda,autoscaling,kind,prometheus,grafana,gateway-api,java,spring-boot,redis-streams,k6
```

Save this file in the repo root as `PLAN.md`.

## 2. What we are building

Customers order chivitos through an API. Worker pods cook them by burning CPU. On Friday night 500 orders per minute hit the truck, and Kubernetes has to cope.

| Story | Kubernetes feature |
|---|---|
| Hire more cooks when orders pile up | HPA, then KEDA |
| Replace a cook whose grill caught fire | Liveness probe |
| Close the window without sending the cook home | Readiness probe |
| Change prices without closing the truck | ConfigMap, rolling update |
| Keep the order book when the database pod dies | StatefulSet, PVC |
| Count the cash every night | CronJob |
| Change the truck only through Git | Argo CD |

**The demo:** k6 runs the Friday rush while Grafana and `kubectl get hpa -w` show cook pods climbing from 1 to 8 and back.

Keep the Java small. The cluster is the point. Not in scope: UI, real payments, a paid cloud cluster.

## 3. Stack and decisions

| Area | Choice | Why |
|---|---|---|
| Cluster | kind: 1 control plane, 2 workers | Free, local |
| Apps | Java 21, Spring Boot 4.2.x, Maven multi-module, Jib | Boot 3.5 left open-source support in June 2026. If a dependency does not support 4.2 yet, use 4.1.x |
| Incoming traffic | Gateway API with Traefik | ingress-nginx was retired in March 2026 |
| Database | PostgreSQL 17, hand-written StatefulSet | Writing it is the lesson |
| Queue | Redis 7 Streams, consumer group | Supports lag-based scaling |
| Monitoring | kube-prometheus-stack | |
| Delivery | Helm, Argo CD, GitHub Actions, GHCR | |

Changes from the October draft:

- **Gateway API replaces ingress-nginx**, which no longer gets security fixes.
- **Cooking burns about 200 ms of CPU, not 2-5 s.** At 500 orders per minute, 2-5 s would need roughly 17-42 CPU cores. 200 ms needs about 1.7.
- **The readiness demo moved to `order-api`.** The worker pulls from Redis, so removing it from a Service would change nothing.
- **The disruption budget uses `maxUnavailable: 1`.** With one replica, `minAvailable: 1` would block node drains.

## 4. Architecture

```mermaid
flowchart LR
  K[k6 Friday rush] --> G[Gateway<br/>Traefik]
  G --> A[order-api]
  A --> P[(PostgreSQL<br/>StatefulSet)]
  A -->|order id| R[(Redis Stream)]
  R --> W[kitchen-worker<br/>1 to 8 pods]
  W --> P
  J[cierre-de-caja<br/>CronJob] --> P
  M[Prometheus + Grafana] -.-> A
  M -.-> W
  GIT[GitHub repo] --> CD[Argo CD] -.->|sync| A
  CD -.-> W
```

```
chivito-cluster/
  PLAN.md  README.md  Makefile  kind-config.yaml  pom.xml
  order-api/  kitchen-worker/
  k8s/base/            # plain YAML, evenings 1-3
  charts/chivito/      # Helm chart, evening 4
  argocd/application.yaml
  load/friday-rush.js
  dashboards/friday-night.json
  scripts/
  .github/workflows/ci.yml
```

| Component | Behaviour |
|---|---|
| `order-api` | `GET /menu`, `POST /orders`, `GET /orders/{id}`. Saves the order, then adds its id to the stream. Owns the Flyway migrations |
| `kitchen-worker` | One consumer thread per pod. `RECEIVED` -> `COOKING` -> `READY` |
| `cierre-de-caja` | Report: chivitos sold, revenue, slowest order. A SQL script in a `postgres` image is enough |

Two rules that stop orders from getting lost:

- **Crash between the database and Redis:** `order-api` re-queues orders that stay `RECEIVED` for more than 60 s. Safe, because the worker skips orders that are already `READY`.
- **Cook dies mid-order:** other workers take over stuck messages with `XAUTOCLAIM`, and acknowledge only after the order is `READY`.

Demo endpoints exist only in the Spring profile `demo` and are called through `kubectl port-forward`:

- `kitchen-worker`: `POST /grill/fire` breaks liveness.
- `order-api`: `POST /truck/close` and `POST /truck/open` switch readiness.

## 5. Prerequisites (Windows laptop)

- [ ] Docker Desktop with WSL2: 8 GB RAM, 4+ CPUs
- [ ] Inside WSL: JDK 21, `kubectl`, `kind`, `helm`, `k6`, `k9s`, `gh`, `make`
- [ ] Repo in the WSL file system (`~/projects`), not under `/mnt/c`
- [ ] If RAM is tight: stop Prometheus and Grafana while working on Argo CD

`kind-config.yaml`:

```yaml
kind: Cluster
apiVersion: kind.x-k8s.io/v1alpha4
name: chivito
nodes:
  - role: control-plane
    extraPortMappings:
      - containerPort: 30080
        hostPort: 8080
  - role: worker
  - role: worker
```

The truck answers on `http://chivito.localhost:8080`.

## 6. Build plan (4 evenings, 2-3 hours each)

Commit after each numbered step.

### Evening 1: cluster, first deploy, probes

1. Maven multi-module project with Actuator, orders in memory. Build images with Jib, load them with `kind load docker-image`.
2. `make cluster-up`: kind, Gateway API CRDs, Traefik with the Gateway API provider as NodePort 30080. Note: the Gateway listener port must match Traefik's internal entry point port, not 8080.
   **Done when:** 3 nodes are `Ready`.
3. Plain YAML for `order-api`: Deployment with 2 replicas, Service, Gateway, HTTPRoute.
   **Done when:** `curl http://chivito.localhost:8080/menu` returns the menu.
4. Resource requests and limits; startup, readiness and liveness probes. Liveness must not check the database.
   **Done when:** you can explain why a new pod gets no traffic while the JVM starts.
5. Menu and prices in a ConfigMap, graceful shutdown, a short `preStop` pause, `maxUnavailable: 0`.
   **Done when:** you change a price, run `kubectl rollout restart`, and a curl loop shows no failed requests.

### Evening 2: state, queue, self-healing

6. PostgreSQL StatefulSet with PVC and headless Service. The password is a Secret created by `make secrets`, never committed.
   **Done when:** orders survive `kubectl delete pod postgres-0`.
7. Redis, and `order-api` writing to the stream plus the re-queue job.
8. `kitchen-worker`: consumer group, `XAUTOCLAIM`, disruption budget.
   **Done when:** you delete a worker pod mid-order and every order still becomes `READY`.
9. Grill fire and closed truck.
   **Done when:** you can show in 60 seconds that liveness restarts a pod, while readiness only takes it out of the Service.

### Evening 3: Friday rush

10. metrics-server (kind needs `--kubelet-insecure-tls`). HPA on `kitchen-worker`: CPU 60%, 1 to 8 pods, scale-down window 60 s. Worker resources: request `250m`, limit `1000m`.
11. `friday-rush.js`: k6 `constant-arrival-rate`, 500 orders per minute for 5 minutes.
    **Done when:** pods climb toward 8 and return to 1. Save a screenshot.
12. kube-prometheus-stack and ServiceMonitors (set `serviceMonitorSelectorNilUsesHelmValues: false`). Dashboard: orders per minute, queue lag, cook pods, p95 cooking time, chivitos per minute.
    **Done when:** the dashboard shows the whole rush, and its JSON is in the repo.
13. `cierre-de-caja` CronJob, run by hand with `kubectl create job --from=cronjob/cierre-de-caja test-1`.
14. KEDA `ScaledObject` on the stream's consumer group, using **lag** (`lagCount`), not stream length: acknowledged messages stay in the stream. Remove the HPA first; both must not control one Deployment.
    **Done when:** the README compares CPU and queue scaling with two screenshots. Skip this step if the evening runs over.

**Milestone v0.1: the demo works.**

### Evening 4: Helm, GitOps, CI

15. Turn `k8s/base` into `charts/chivito`. Switch `autoscaling.mode: hpa | keda`. A ConfigMap checksum annotation, so a menu change triggers a rollout.
    **Done when:** `helm lint` passes and the chart installs on an empty cluster.
16. GitHub Actions: test, push images to GHCR tagged with the commit SHA, commit the new tag to the chart values. Make the GHCR packages public.
17. Argo CD with one Application and automatic sync. Leave `replicas` out of the autoscaled Deployment, or Argo CD will fight the autoscaler.
    **Done when:** a price change goes live through `git push` alone, a manual `kubectl edit` is reverted, and `git revert` rolls back a broken release.
18. README.

**Milestone v1.0.**

## 7. If time is short

- **Minimum worth publishing:** v0.1 (evenings 1-3) with a README.
- **Cut first:** KEDA, then the CronJob.
- **After v1.0:** deploy `mate-ledger` here, canary "chivito vegano" through Gateway API weights, NetworkPolicy for PostgreSQL, one evening on EKS and then delete it.

## 8. README checklist

- [ ] First line: "A learning project: running and scaling Spring Boot services on a local Kubernetes cluster."
- [ ] Architecture diagram
- [ ] How to run, in 5 commands or fewer
- [ ] Autoscaling and Grafana screenshots from the Friday rush
- [ ] "Break it yourself": grill fire, closed truck, deleted database pod
- [ ] "What I learned", 5 points
- [ ] CI badge

## 9. Kickoff prompt for Claude Code

```
Read PLAN.md. Implement Evening 1 only, then stop.
Follow the decisions in section 3. If one does not work, explain why and ask before changing it.
Use plain Kubernetes YAML; Helm comes in Evening 4. Check the current stable versions of
charts and dependencies instead of relying on memory. One commit per numbered step, and run
each "Done when" check before moving on.
At the end, explain each Kubernetes object you created in one sentence, so I can explain it myself.
```
