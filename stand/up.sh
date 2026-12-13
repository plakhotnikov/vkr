#!/usr/bin/env bash
# Поднимает стенд: kind-кластер, Loki, Tempo, OpenTelemetry Demo (+Prometheus, Alertmanager).
# Переменные прокси хоста не передаём в kind: 127.0.0.1 внутри узла — сам узел.
set -euo pipefail
cd "$(dirname "$0")"
unset HTTP_PROXY HTTPS_PROXY http_proxy https_proxy ALL_PROXY all_proxy NO_PROXY no_proxy
kind get clusters | grep -qx vkr || kind create cluster --config kind-config.yaml
kubectl config use-context kind-vkr
kubectl get ns otel-demo >/dev/null 2>&1 || kubectl create ns otel-demo
helm repo add open-telemetry https://open-telemetry.github.io/opentelemetry-helm-charts >/dev/null
helm repo add grafana https://grafana.github.io/helm-charts >/dev/null
helm upgrade --install loki grafana/loki --version 7.7.0 -n otel-demo -f helm/loki-values.yaml
helm upgrade --install tempo grafana/tempo --version 1.24.4 -n otel-demo -f helm/tempo-values.yaml
helm upgrade --install otel-demo open-telemetry/opentelemetry-demo --version 0.42.8 -n otel-demo -f helm/demo-values.yaml
kubectl -n otel-demo wait --for=condition=Ready pods --all --timeout=15m
