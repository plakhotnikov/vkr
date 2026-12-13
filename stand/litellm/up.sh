#!/usr/bin/env bash
# Общий LLM-прокси на :4000 (решение 20). Учёт затрат — runs/llm-usage.jsonl (vkr_usage_log.py).
set -euo pipefail
DIR=$(cd "$(dirname "$0")" && pwd); ROOT=$(cd "$DIR/../.." && pwd)
set -a; . "$ROOT/.env"; set +a
unset HTTP_PROXY HTTPS_PROXY http_proxy https_proxy ALL_PROXY all_proxy  # OpenAI доступен напрямую; SOCKS из ALL_PROXY ломает httpx
cd "$DIR"
exec "${LITELLM_BIN:-litellm}" --config config.yaml --port 4000
