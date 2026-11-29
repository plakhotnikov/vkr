#!/usr/bin/env bash
# Поднять стенд: kind-кластер + OpenTelemetry Demo.
set -euo pipefail
cd "$(dirname "$0")"

# Если на хосте прокси на 127.0.0.1, внутри узла kind этот адрес не работает:
# kind передаёт переменные прокси в containerd узла, поэтому подменяем на host.docker.internal.
for v in HTTP_PROXY HTTPS_PROXY http_proxy https_proxy; do
  if [[ -n "${!v:-}" ]]; then export "$v=${!v//127.0.0.1/host.docker.internal}"; fi
done
unset ALL_PROXY all_proxy

kind get clusters | grep -qx vkr || kind create cluster --config kind-config.yaml

helm repo add open-telemetry https://open-telemetry.github.io/opentelemetry-helm-charts >/dev/null 2>&1 || true
helm upgrade --install otel-demo open-telemetry/opentelemetry-demo --version 0.42.8 \
  -n otel-demo --create-namespace -f demo-values.yaml
