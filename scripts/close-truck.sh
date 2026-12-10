#!/bin/sh
# Readiness demo: close the window of one order-api pod. Readiness turns DOWN,
# the pod leaves the Service endpoints, customers still get served by the other
# pod, and nothing is restarted. Then open the window again.
set -eu
NS=chivito
URL=http://chivito.localhost:8080/menu
POD=$(kubectl -n $NS get pods -l app.kubernetes.io/name=order-api -o jsonpath='{.items[0].metadata.name}')

kubectl -n $NS port-forward "pod/$POD" 18081:8080 >/dev/null 2>&1 &
PF=$!
trap 'kill $PF 2>/dev/null || true' EXIT
sleep 2

show() {
  printf '  %-26s ready=%-5s restarts=%s  endpoints:' "$1" \
    "$(kubectl -n $NS get pod "$POD" -o jsonpath='{.status.containerStatuses[0].ready}')" \
    "$(kubectl -n $NS get pod "$POD" -o jsonpath='{.status.containerStatuses[0].restartCount}')"
  kubectl -n $NS get endpointslices -l kubernetes.io/service-name=order-api \
    -o jsonpath='{range .items[*].endpoints[*]}{" "}{.targetRef.name}={.conditions.ready}{end}'
  printf '  menu: HTTP %s\n' "$(curl -s -o /dev/null -w '%{http_code}' $URL)"
}

echo "Pod $POD"
show "before"
curl -s -X POST http://localhost:18081/truck/close
for i in 1 2 3 4; do sleep 4; show "closed +$((i * 4))s"; done
curl -s -X POST http://localhost:18081/truck/open
for i in 1 2; do sleep 4; show "open +$((i * 4))s"; done
