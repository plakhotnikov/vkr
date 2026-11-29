#!/usr/bin/env bash
# Пробрасывает источники телеметрии стенда на localhost (порты по умолчанию в app/src/vkr_rca/config.py).
set -euo pipefail
NS=otel-demo; CTX=kind-vkr
# Цикл: port-forward обрывается при перезапуске пода (OOM, rollout) — переподключаемся.
pf() { ( while true; do kubectl --context $CTX -n $NS port-forward "svc/$1" "$2" >/dev/null 2>&1; sleep 2; done ) & }
pf prometheus 9090:9090
pf loki 3100:3100
pf tempo 3200:3200
pf alertmanager 9093:9093
pf frontend-proxy 8080:8080
echo "port-forward запущен (PID группы $$). Остановить: kill \$(jobs -p) или закрыть терминал."
wait
