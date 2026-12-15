# chivito-cluster

[![CI](https://github.com/i1ich/chivito-cluster/actions/workflows/ci.yml/badge.svg)](https://github.com/i1ich/chivito-cluster/actions/workflows/ci.yml)

A learning project: running and scaling Spring Boot services on a local Kubernetes cluster.

A Montevideo chivito food truck that survives Friday night on Kubernetes: autoscaling on CPU and queue length, self-healing, Helm, Argo CD GitOps, Prometheus and Grafana. Java 21, Spring Boot, Redis Streams.

The build plan is in [PLAN.md](PLAN.md), the exact behaviour and its known gaps in [docs/SPEC.md](docs/SPEC.md).

## What it does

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

## Architecture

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

## Run it

Requires Docker, kind, kubectl, helm, JDK 21 and k6 (see [PLAN.md section 5](PLAN.md#5-prerequisites-windows-laptop)). Run from Git Bash (Windows) or any POSIX shell.

```bash
make cluster-up   # kind, Gateway API, Traefik, metrics-server
make deploy       # build images with Jib, load them into kind, install the Helm chart
make monitoring   # Prometheus, Grafana and the Friday-night dashboard
make rush         # k6: 500 orders per minute for 5 minutes
kubectl -n monitoring port-forward svc/monitoring-grafana 3000:80   # http://localhost:3000, read-only without login
```

The truck answers on `http://chivito.localhost:8080`. Grafana's password: `kubectl -n monitoring get secret monitoring-grafana -o jsonpath="{.data.admin-password}" | base64 -d`. Watch the cooks hired and sent home with `kubectl -n chivito get hpa -w`.

`make lint` lints the chart. Instead of `make deploy`, you can let Argo CD run the truck from GitHub: see [GitOps](#gitops).

## Friday rush

`make rush` sends 500 orders per minute for 5 minutes (k6 `constant-arrival-rate`). The HPA (CPU target 60% of the 250m request, 1 to 8 pods, scale-down window 60 s) hires cooks as the grill heats up and sends them home after the rush:

![Grafana: Friday night at the truck, HPA scaling kitchen-worker from 1 to 8 pods and back](docs/friday-night-hpa.jpg)

- The queue lag spikes to about 175 orders while the first cook is alone, then the new pods drain it.
- Every order was accepted (0 failed requests). The k6 threshold `p(95)<500ms` on `POST /orders` does **not** hold: p95 was 1.0-1.3 s, because 8 busy cooks and 2 `order-api` pods share one laptop's CPUs.
- The dashboard is `dashboards/friday-night.json`; `make dashboard` reloads it into Grafana.
- The repo also has a `cierre-de-caja` CronJob (04:00 Montevideo). Run it by hand: `kubectl -n chivito create job --from=cronjob/cierre-de-caja test-1`, then `kubectl -n chivito logs job/test-1`.

### CPU or queue? The same rush, two autoscalers

`make keda-on` switches the chart to `autoscaling.mode=keda`: the CPU HPA goes, and KEDA scale `kitchen-worker` on the **lag** of the Redis consumer group (`lagCount: 5`, so cooks = ceil(lag / 5), 1 to 8). `make keda-off` goes back. A later `make deploy` returns to the HPA unless you pass `AUTOSCALING=keda`.

| | CPU HPA | KEDA on queue lag |
|---|---|---|
| Looks at | how hot the cooks are (60% of 250m) | how many orders wait |
| Reaction | climbs to 8 cooks and stays there for the whole rush | hires cooks when a backlog appears, sends them home when lag hits 0 |
| Shape | one plateau, one clean descent | sawtooth: 1, 5, 1, 8, 1, 8, 1 |
| `POST /orders` p95 | 1.0-1.3 s (8 cooks fight `order-api` for CPU) | 0.41 s |
| Failed requests | 0 | 4 of 2501 (0.15%) |

![Grafana: KEDA scaling kitchen-worker on queue lag, a sawtooth between 1 and 8 pods](docs/friday-night-keda.jpg)

Lag is a lagging signal: a cook that keeps up leaves no queue, so KEDA fires it, the queue builds again, and it hires it back. CPU is steadier but keeps cooks that the queue no longer needs. Scaling on lag fits spiky queues; for a steady rush a lag target plus a longer scale-down window (or `pendingEntriesCount`) would flatten the sawtooth.

## GitOps

```bash
make cluster-up
make argocd       # creates the database Secret, installs Argo CD, applies argocd/application.yaml
kubectl -n argocd get application chivito -w
```

Argo CD renders `charts/chivito` from `main` and keeps the cluster equal to Git. CI tests every push, pushes both images to GHCR tagged with the commit SHA, and commits that tag to `charts/chivito/values.yaml`. Pull before your next push, because of that commit.

| Change | How | What happens |
|---|---|---|
| New price | edit `truck.menu` in `values.yaml`, `git push` | the menu checksum changes, `order-api` rolls out with no `kubectl` |
| Manual edit | `kubectl -n chivito scale deploy/order-api --replicas=4` | Argo CD puts it back to 2 within seconds |
| Broken release | push an image tag that does not exist | new pods hang in `ImagePullBackOff`, the old ones keep serving; `git revert` cleans up |
| KEDA | set `autoscaling.mode: keda` in `values.yaml` after `make keda-install` | Argo CD swaps the autoscaler |

With Argo CD in charge, do not use `make deploy` or `make keda-on`: it reverts them. To run a fork, change `repoURL` in `argocd/application.yaml` and `image.prefix` in `values.yaml`.

The UI: `kubectl -n argocd port-forward svc/argocd-server 8443:443`, user `admin`, password from `kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath="{.data.password}" | base64 -d`.

## Break it yourself

Run these from Git Bash (Windows) or any POSIX shell, with the truck deployed.

| Break | Command | What you see |
|---|---|---|
| Grill fire (liveness) | `make grill-fire` | Liveness returns 503, after 3 failed probes the kubelet restarts the container. Same pod, `RESTARTS` goes up |
| Closed truck (readiness) | `make close-truck` | The pod leaves the Service endpoints and gets no traffic, but is not restarted. Customers are served by the other pod |
| Deleted database pod | `kubectl -n chivito delete pod postgres-0` | The StatefulSet brings back `postgres-0` with the same PersistentVolumeClaim; every order is still there |
| Dead cook | `kubectl -n chivito delete pod <kitchen-worker pod>` during a rush | On SIGTERM the cook finishes its chivito first. After a hard crash, another cook takes the unacknowledged order over with `XAUTOCLAIM` after 30 s |

The demo endpoints (`/grill/fire`, `/truck/close`, `/truck/open`) exist only in the Spring profile `demo` and are not routed through the Gateway; the scripts reach them with `kubectl port-forward`.

## What I learned

1. **A healthy pod and a ready pod are not the same thing.** A failed liveness probe restarts the container; a failed readiness probe only stops the traffic to it. If liveness checked the database, one slow database would restart every `order-api` pod at once.
2. **An autoscaler is only as good as the number it watches.** On CPU, the cooks climbed to 8 and stayed there for the whole rush. On queue lag, they bounced between 1 and 8, because an empty queue looks exactly like no customers.
3. **More pods do not mean more machine.** Eight busy cooks took CPU away from `order-api`, and `POST /orders` p95 reached 1.0-1.3 s against a 500 ms target. Scaling one service can slow down its neighbour.
4. **A rollout can fail safely.** With `maxUnavailable: 0`, a release pointing at a missing image left the old pods serving, and `git revert` was the whole fix.
5. **Git and the cluster must not argue over a field.** The autoscaled Deployment has no `replicas`, and a price change needs a checksum annotation, because a new ConfigMap alone restarts nothing.

## License

[MIT](LICENSE)
