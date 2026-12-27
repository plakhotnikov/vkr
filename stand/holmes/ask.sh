#!/usr/bin/env bash
# HolmesGPT (S6) по вопросу об инциденте. Лимит — только --max-steps (решение 34).
# Запускает платформа (стратегия S6): ответ — JSON в файле $HOLMES_OUT. Вручную:
#   stand/holmes/ask.sh 10 "Alert HighErrorRate on service checkout since 12:00Z. Find the root cause."
# Установка: uv venv --python 3.13 stand/holmes/.venv && uv pip install --python stand/holmes/.venv/bin/python holmesgpt==0.48.0
set -euo pipefail
STEPS=${1:?max steps}; QUESTION=${2:?question}
DIR=$(cd "$(dirname "$0")" && pwd); ROOT=$(cd "$DIR/../.." && pwd)
set -a; . "$ROOT/.env"; set +a
unset HTTP_PROXY HTTPS_PROXY http_proxy https_proxy ALL_PROXY all_proxy  # OpenAI доступен напрямую; SOCKS из ALL_PROXY ломает httpx
HOLMES=${HOLMES_BIN:-$DIR/.venv/bin/holmes}
mkdir -p "$ROOT/runs/holmes"
OUT=${HOLMES_OUT:-$ROOT/runs/holmes/holmes-$(date -u +%Y%m%dT%H%M%S).json}
# Свой kubeconfig с правами из rbac.yaml: токен на час, контекст один.
CTX=kind-vkr; KC=$(mktemp); trap 'rm -f "$KC"' EXIT
kubectl --context $CTX apply -f "$DIR/rbac.yaml" >/dev/null
SERVER=$(kubectl config view --raw -o jsonpath="{.clusters[?(@.name==\"$CTX\")].cluster.server}")
CA=$(kubectl config view --raw -o jsonpath="{.clusters[?(@.name==\"$CTX\")].cluster.certificate-authority-data}")
TOKEN=$(kubectl --context $CTX -n otel-demo create token holmes --duration=1h)
cat > "$KC" <<KUBE
apiVersion: v1
kind: Config
clusters: [{name: vkr, cluster: {server: "$SERVER", certificate-authority-data: "$CA"}}]
users: [{name: holmes, user: {token: "$TOKEN"}}]
contexts: [{name: vkr, context: {cluster: vkr, user: holmes, namespace: otel-demo}}]
current-context: vkr
KUBE
export KUBECONFIG=$KC
# Через LLM-прокси, если он поднят (stand/litellm/up.sh); иначе напрямую.
if curl -s -o /dev/null --noproxy localhost http://localhost:4000/health/liveliness; then
  export OPENAI_API_BASE=http://localhost:4000 OPENAI_API_KEY=$LITELLM_MASTER_KEY
fi
export NO_PROXY=localhost,127.0.0.1 no_proxy=localhost,127.0.0.1
"$HOLMES" ask "$QUESTION" --model openai/gpt-5.4-mini --config "$DIR/config.yaml" \
  --max-steps "$STEPS" --no-interactive --json-output-file "$OUT" 2>&1 </dev/null  # открытый stdin HolmesGPT читает до конца и виснет
echo "ответ: $OUT"
