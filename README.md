# chivito-cluster

A learning project: running and scaling Spring Boot services on a local Kubernetes cluster.

A Montevideo chivito food truck that survives Friday night on Kubernetes: autoscaling on CPU and queue length, self-healing, Helm, Argo CD GitOps, Prometheus and Grafana. Java 21, Spring Boot, Redis Streams.

> **Status:** work in progress. See [PLAN.md](PLAN.md) for the build plan.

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

_Coming in Evening 1._ Requires Docker, kind, kubectl, helm and JDK 21 (see [PLAN.md §5](PLAN.md#5-prerequisites-windows-laptop)).

## Friday rush

_Autoscaling and Grafana screenshots go here after Evening 3._

## Break it yourself

_Grill fire, closed truck, deleted database pod: coming in Evening 2._

## What I learned

_Five points, written at the end._

## License

[MIT](LICENSE)
