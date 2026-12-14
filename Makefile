# Run from a POSIX shell: Git Bash on Windows, or WSL/Linux/macOS.
SHELL := /bin/sh

CLUSTER   ?= chivito
IMAGE_TAG ?= dev
APPS      := order-api kitchen-worker
AUTOSCALING ?= hpa
HELM_APP  = helm upgrade --install chivito charts/chivito -n chivito -f charts/chivito/values-local.yaml

# Pinned versions, checked December 2026
GATEWAY_API_VERSION   ?= v1.7.0
TRAEFIK_CHART_VERSION ?= 43.1.0
METRICS_SERVER_CHART_VERSION ?= 3.14.0
PROMETHEUS_STACK_CHART_VERSION ?= 96.2.1
KEDA_CHART_VERSION ?= 2.21.1
ARGOCD_CHART_VERSION ?= 10.20.12

.PHONY: help build test images load cluster-up cluster-down lint metrics-server monitoring dashboard rush keda-install keda-on keda-off argocd secrets deploy grill-fire close-truck

help:
	@grep -E '^[a-z-]+:.*## ' $(MAKEFILE_LIST) | awk -F':.*## ' '{printf "  %-14s %s\n", $$1, $$2}'

build: ## Compile and run the tests
	mvn -B verify

test: build

lint: ## Lint the Helm chart in both autoscaling modes
	helm lint --strict charts/chivito
	helm lint --strict charts/chivito --set autoscaling.mode=keda

images: ## Build both images into the local Docker daemon with Jib
	mvn -B -DskipTests -Dimage.tag=$(IMAGE_TAG) package jib:dockerBuild

load: ## Copy the images into the kind nodes
	for app in $(APPS); do kind load docker-image chivito/$$app:$(IMAGE_TAG) --name $(CLUSTER); done

cluster-up: ## Create the kind cluster with Gateway API CRDs and Traefik
	kind get clusters | grep -qx $(CLUSTER) || kind create cluster --config kind-config.yaml
	kubectl wait --for=condition=Ready nodes --all --timeout=180s
	kubectl apply --server-side -f https://github.com/kubernetes-sigs/gateway-api/releases/download/$(GATEWAY_API_VERSION)/standard-install.yaml
	helm upgrade --install traefik oci://ghcr.io/traefik/helm/traefik --version $(TRAEFIK_CHART_VERSION) \
	  --namespace traefik --create-namespace -f k8s/cluster/traefik-values.yaml --wait
	$(MAKE) metrics-server
	kubectl get nodes

metrics-server: ## Install metrics-server (needed by the HPA; kind needs --kubelet-insecure-tls)
	helm upgrade --install metrics-server metrics-server --repo https://kubernetes-sigs.github.io/metrics-server/ \
	  --version $(METRICS_SERVER_CHART_VERSION) --namespace kube-system \
	  -f k8s/cluster/metrics-server-values.yaml --wait

monitoring: ## Install Prometheus + Grafana, the monitors and the dashboard
	helm upgrade --install monitoring kube-prometheus-stack --repo https://prometheus-community.github.io/helm-charts \
	  --version $(PROMETHEUS_STACK_CHART_VERSION) --namespace monitoring --create-namespace \
	  -f k8s/cluster/monitoring-values.yaml --wait --timeout 10m
	kubectl apply -k k8s/monitoring
	$(MAKE) dashboard

dashboard: ## (Re)load dashboards/friday-night.json into Grafana
	kubectl -n monitoring create configmap friday-night-dashboard --from-file=dashboards/friday-night.json \
	  --dry-run=client -o yaml | kubectl label --local -f - grafana_dashboard=1 -o yaml | kubectl apply -f -

rush: ## Run the Friday rush: 500 orders per minute for 5 minutes (needs k6)
	k6 run load/friday-rush.js

keda-install: ## Install KEDA
	helm upgrade --install keda keda --repo https://kedacore.github.io/charts --version $(KEDA_CHART_VERSION) \
	  --namespace keda --create-namespace -f k8s/cluster/keda-values.yaml --wait --timeout 5m

keda-on: keda-install ## Scale the cooks on queue lag with KEDA (removes the CPU HPA first)
	kubectl -n chivito delete hpa kitchen-worker --ignore-not-found
	$(HELM_APP) --set autoscaling.mode=keda

keda-off: ## Back to the CPU HPA (removes the KEDA ScaledObject first)
	kubectl -n chivito delete scaledobject kitchen-worker --ignore-not-found
	$(HELM_APP) --set autoscaling.mode=hpa

argocd: secrets ## Install Argo CD and let it deploy the chart from GitHub
	helm upgrade --install argocd argo-cd --repo https://argoproj.github.io/argo-helm --version $(ARGOCD_CHART_VERSION) \
	  --namespace argocd --create-namespace -f k8s/cluster/argocd-values.yaml --wait --timeout 10m
	kubectl apply -f argocd/application.yaml

cluster-down: ## Delete the kind cluster
	kind delete cluster --name $(CLUSTER)

secrets: ## Create the database password Secret once (never committed)
	kubectl create namespace chivito --dry-run=client -o yaml | kubectl apply -f -
	kubectl -n chivito get secret postgres >/dev/null 2>&1 || \
	  kubectl -n chivito create secret generic postgres --from-literal=password="$$(openssl rand -hex 16)"

deploy: images load secrets ## Build, load and install the Helm chart
	$(HELM_APP) --set autoscaling.mode=$(AUTOSCALING)
	kubectl -n chivito rollout status statefulset/postgres --timeout=180s
	kubectl -n chivito rollout status deployment/redis --timeout=180s
	@# The tag stays "dev", so a new image does not change the Deployment spec:
	@# restart the apps so they pick up the freshly loaded image.
	kubectl -n chivito rollout restart deployment/order-api deployment/kitchen-worker
	kubectl -n chivito rollout status deployment/order-api --timeout=180s
	kubectl -n chivito rollout status deployment/kitchen-worker --timeout=180s

grill-fire: ## Demo: break liveness on one cook and watch it restart
	scripts/grill-fire.sh

close-truck: ## Demo: fail readiness on one order-api pod, then recover
	scripts/close-truck.sh
