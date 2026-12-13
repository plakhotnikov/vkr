#!/usr/bin/env bash
# HolmesGPT (S6) по тому же инциденту. Лимит — только --max-steps (решение 34).
# Пример: stand/holmes/ask.sh 10 "Alert HighErrorRate on service checkout since 12:00Z. Find the root cause."
set -euo pipefail
STEPS=${1:?max steps}; QUESTION=${2:?question}
DIR=$(cd "$(dirname "$0")" && pwd); ROOT=$(cd "$DIR/../.." && pwd)
set -a; . "$ROOT/.env"; set +a
unset HTTP_PROXY HTTPS_PROXY http_proxy https_proxy ALL_PROXY all_proxy  # OpenAI доступен напрямую; SOCKS из ALL_PROXY ломает httpx
HOLMES=${HOLMES_BIN:-holmes}
RUN=holmes-$(date -u +%Y%m%dT%H%M%S)
mkdir -p "$ROOT/runs/holmes"
# Через LLM-прокси, если он поднят (stand/litellm/up.sh); иначе напрямую.
if curl -s -o /dev/null --noproxy localhost http://localhost:4000/health/liveliness; then
  export OPENAI_API_BASE=http://localhost:4000 OPENAI_API_KEY=$LITELLM_MASTER_KEY
fi
export NO_PROXY=localhost,127.0.0.1 no_proxy=localhost,127.0.0.1
/usr/bin/time -p "$HOLMES" ask "$QUESTION" --model openai/gpt-5.4-mini --config "$DIR/config.yaml" \
  --max-steps "$STEPS" --no-interactive --json-output-file "$ROOT/runs/holmes/$RUN.json" 2>&1 | tee "$ROOT/runs/holmes/$RUN.log"
echo "run: $RUN"
