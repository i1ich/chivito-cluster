#!/bin/sh
# Liveness demo: set one cook's grill on fire. Liveness turns DOWN, and after
# 3 failed probes (about 30 s) the kubelet restarts the container. The pod keeps
# its name; only RESTARTS goes up.
set -eu
NS=chivito
POD=$(kubectl -n $NS get pods -l app.kubernetes.io/name=kitchen-worker -o jsonpath='{.items[0].metadata.name}')
BEFORE=$(kubectl -n $NS get pod "$POD" -o jsonpath='{.status.containerStatuses[0].restartCount}')

kubectl -n $NS port-forward "pod/$POD" 18080:8080 >/dev/null 2>&1 &
PF=$!
trap 'kill $PF 2>/dev/null || true' EXIT
sleep 2
curl -s -X POST http://localhost:18080/grill/fire
kill $PF

echo "Watching $POD, restarts before: $BEFORE"
start=$(date +%s)
while :; do
  now=$(kubectl -n $NS get pod "$POD" -o jsonpath='{.status.containerStatuses[0].restartCount} {.status.containerStatuses[0].ready}')
  echo "  +$(( $(date +%s) - start ))s  restarts=${now% *} ready=${now#* }"
  [ "${now% *}" -gt "$BEFORE" ] && { echo "Restarted by the liveness probe."; break; }
  [ $(( $(date +%s) - start )) -gt 90 ] && { echo "No restart after 90 s"; exit 1; }
  sleep 3
done
kubectl -n $NS get events --field-selector involvedObject.name="$POD" --sort-by=.lastTimestamp | grep -iE 'liveness|Killing' | tail -2
