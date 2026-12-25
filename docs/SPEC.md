# chivito-cluster: specification

What the truck does, precisely enough to test. [PLAN.md](../PLAN.md) says why and in which order it was built; where the two disagree, this file wins.

Sections 1 to 5 describe the intended behaviour. Where the code differs today, the rule points to a deviation (**D-nn**) in section 6. Choices the plan left open are questions (**Q-nn**) in section 7.

## 1. Contracts

| Boundary | Schema | Checked by |
|---|---|---|
| HTTP API of `order-api` | [`contracts/order-api.openapi.yaml`](../contracts/order-api.openapi.yaml) | `ContractTest`, on every `mvn verify` |
| Redis stream `orders` | [`contracts/order-queued.schema.json`](../contracts/order-queued.schema.json) | `ContractTest`, producer side only. The worker checks only `orderId`, and drops entries without a valid one |
| Chart values, including the menu | [`charts/chivito/values.schema.json`](../charts/chivito/values.schema.json) | Helm and Argo CD on every render; `make lint` in CI |
| Chart rules across fields | `fail` in the templates: `maxReplicas >= minReplicas`, unique menu ids | Same |
| Table `orders` | Flyway migrations in `order-api` | PostgreSQL. State rules O-2 to O-4 are not in the DDL |
| Kubernetes manifests | The API server's own schemas | Only on apply. Nothing checks them in CI |
| Metrics used by the dashboard | Section 5 | Nothing |

A change to a contract goes in the same commit as the code that needs it.

## 2. Orders

| State | `cooked_by` | `ready_at` | Entered when |
|---|---|---|---|
| `RECEIVED` | null | null | `POST /orders` saved the order |
| `COOKING` | pod name | null | A cook took the message |
| `READY` | pod name | set | The cook finished. Final |

- **O-1** Transitions: `RECEIVED -> COOKING -> READY`, plus `COOKING -> COOKING` when another cook takes over. Nothing else.
- **O-2** `READY` never changes again, including `ready_at` and `cooked_by`. *(D-05)*
- **O-3** Every saved order becomes `READY` as long as PostgreSQL, Redis and one cook are eventually up.
- **O-4** `total = price * quantity`, with the price the serving pod had at `POST` time. Later price changes do not touch existing orders. During a rollout two prices are live at once.
- **O-5** `item` must be on the serving pod's menu; `quantity` is an integer from 1 to 20. *(D-06)*
- **O-6** `POST /orders` is not idempotent. *(Q-05)*

## 3. Queue

- **K-1** PostgreSQL is the source of truth. Redis keeps nothing on disk, and losing the stream must not lose orders.
- **K-2** Order of work: save, then `XADD`. If `XADD` fails, the client still gets `201` and the re-queue job repairs it. `XADD` may take at most 1 s.
- **K-3** Delivery is at least once: the same `orderId` may arrive more than once.
- **K-4** A cook acknowledges only after `READY` is committed.
- **K-5** An entry that does not match the schema is logged, acknowledged and dropped, so it cannot stop other orders.

| Setting | Value | Where |
|---|---|---|
| Stream, group | `orders`, `kitchen` | `KitchenQueue`, `KitchenProperties`, `autoscaling.yaml`, `redis.yaml`, dashboard. Change all together |
| Consumer name | Pod name | `HOSTNAME` |
| Stream cap | About 100 000 entries | `KitchenQueue` |
| Re-queue after | 60 s in `RECEIVED` or 120 s in `COOKING`, checked every 15 s, up to 200 orders per run and replica | `RequeueJob` |
| Take over after | 30 s without acknowledgement | `kitchen.claim-after` |
| Cooking | 200 ms of CPU per order *(Q-01)* | `kitchen.cook-cpu` |
| Shutdown | Up to 10 s to finish the current order | `Cook.stop` |

Required: `cook-cpu` in wall-clock time < `claim-after` < re-queue age. Nothing checks this.

## 4. Failures and operations

| Event | Required behaviour |
|---|---|
| PostgreSQL down | `GET /menu` works. Orders fail fast with a 5xx. No restarts. *(D-03, Q-03)* |
| Redis down | Orders are accepted at normal speed and cooked once Redis is back. |
| Cook killed | Another cook finishes the order after 30 s |
| Liveness fails 3 times, 10 s apart | The container restarts; the pod keeps its name |
| Readiness fails twice, 5 s apart (`order-api`) | The pod leaves the endpoints and is not restarted |
| Menu changed in `values.yaml` | `order-api` rolls out with no failed requests |
| Invalid `values.yaml` | The render fails and the running truck is untouched |

- **S-1** Exactly one autoscaler owns `kitchen-worker`, from 1 to 8 pods; the Deployment has no `replicas`.
- **S-2** `hpa`: 60% of the CPU request. `keda`: `ceil(lag / 5)`. Scale-down window 60 s in both.
- **S-3** The demo endpoints `POST /grill/fire`, `/truck/close` and `/truck/open` exist only in the profile `demo`, answer `200 text/plain`, and are not routed by the Gateway. The chart always turns the profile on.
- **S-4** The Gateway routes only `/menu` and `/orders`. Everything else is Traefik's own `404 text/plain`, and no ready pod is `503 text/plain`. Neither follows the API's error schema.
- **S-5** `cierre-de-caja` runs at 04:00 America/Montevideo and prints chivitos sold, revenue, orders, orders not ready, and the slowest order. *(D-08, Q-02)*

## 5. Metrics

Renaming any of these silently empties a dashboard panel.

| Metric | Labels used | Source |
|---|---|---|
| `http_server_requests_seconds_count` | `uri="/orders"`, `method="POST"` | `order-api` |
| `chivito_cooking_seconds_count`, `_bucket` | `le` | `kitchen-worker`; one observation per order, not per chivito (D-07) |
| `redis_stream_group_lag`, `redis_stream_group_messages_pending` | `stream="orders"` | Redis exporter |

## 6. Known deviations

Fixed deviations are removed and their numbers are not reused. "Run" means reproduced, "read" means found in the code and not reproduced.

| Id | What happens today | Evidence | Suggested fix |
|---|---|---|---|
| **D-03** | With PostgreSQL down, requests hang for 30 s, then get `500`; readiness stays `UP` | Run | Hikari `connection-timeout` of 2 to 3 s, and `503` instead of `500` |
| **D-05** | A duplicate message for an order being cooked is cooked again, and the second `markReady` overwrites `ready_at`. Likely when the backlog is older than 60 s, because the job then re-queues waiting orders | Read: `OrderBook` | `markReady` only from `COOKING` and only for the same cook |
| **D-06** | `quantity: 1.7` is accepted as 1, `"3"` as 3; unknown fields are ignored and a repeated key takes the last value | Run | Strict Jackson settings in `order-api` |
| **D-07** | An order of 20 chivitos takes as much CPU as an order of 1, and "chivitos per minute" counts orders. The nightly report counts `quantity`, so the two disagree | Read: `Cook.handle` | Depends on Q-01 |
| **D-08** | The report fails for good if the database is unreachable for about a minute: three attempts, no later run. It covers "the last 24 hours" from whenever it runs, so a late or manual run overlaps or leaves gaps | Run (3 failed pods during a DNS outage); read for the window | A fixed business day in the query, a higher `backoffLimit` |
| **D-09** | A worker without Redis is `Ready`, and an `Error` such as `OutOfMemoryError` ends the cook thread while the pod stays healthy | Run for Redis; read for the thread | Liveness that checks the cook thread is alive |
| **D-10** | Finished report jobs are deleted after 24 h (`ttlSecondsAfterFinished`), so `successfulJobsHistoryLimit: 3` never keeps three | Read | Drop the TTL |
| **D-11** | If `/config/menu.yaml` is missing, `order-api` starts with the prices built into the jar | Read: `optional:` in `application.yaml` | Required import in the cluster profile |
| **D-12** | The k6 threshold p95 < 500 ms depends on how busy the laptop is: 1.0 to 1.3 s in the first `hpa` runs, 25 ms on 24 December 2026. When it fails, `make rush` ends with an error | Run; README | Depends on Q-04 |

## 7. Open questions

The default applies until somebody decides otherwise.

| Id | The plan does not say | Default |
|---|---|---|
| **Q-01** | Is 200 ms of CPU per order or per chivito? | Per order, as coded. k6 always orders 1, so the rush is the same either way |
| **Q-02** | Does revenue include orders that are not `READY`? What is a business day? | All orders count; the last 24 h |
| **Q-03** | What does a client see when the database is down? | `500` |
| **Q-04** | Is p95 < 500 ms an acceptance criterion or an observation? The plan asks only for pods climbing toward 8 and returning to 1 | Observation |
| **Q-05** | May a client safely retry `POST /orders`? | No |
| **Q-06** | Should errors say what is wrong? | No: status only |
| **Q-07** | What exactly is "v1.0": a commit, a Git tag, the chart version? | A Git tag `v1.0` on a commit where section 6 has no open item the owner calls blocking |
