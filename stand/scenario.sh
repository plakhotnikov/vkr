#!/usr/bin/env bash
# Тестирование по инциденту (спринт 3): карточка сценария → поломка → алерт → инцидент →
# стратегии на одном окне W → сравнение с эталоном карточки → откат поломки.
#
#   stand/scenario.sh payment-failure-50                     # S1–S6, по одному запуску
#   STRATEGIES="S1 S4" REPEATS=3 SERIES=main stand/scenario.sh product-catalog-failure
#   EXTRA=',"disabledSources":["logs"]' INCIDENT=inc-… …     # условия запуска: без логов
#   INCIDENT=inc-… stand/scenario.sh payment-failure-50       # повторить стратегии на готовом инциденте
#
# Нужны: стенд и port-forward, платформа (platform/run.sh). Запуски — в PostgreSQL
# (GET /api/runs?series=…), ответы и журнал прогона — runs/scenarios/<id>-<время>/.
set -euo pipefail
cd "$(dirname "$0")/.."
export NO_PROXY='*' no_proxy='*'   # прокси хоста не должен перехватывать localhost

ID=${1:?id сценария (файл scenarios/<id>.yaml)}
STRATEGIES=${STRATEGIES:-"S1 S2 S3 S4 S5 S6"}
SERIES=${SERIES:-trial}
REPEATS=${REPEATS:-1}
ALERT_TIMEOUT=${ALERT_TIMEOUT:-900}    # сколько ждать алерт, с
QUIET_TIMEOUT=${QUIET_TIMEOUT:-900}    # сколько ждать тишины перед поломкой, с
# Пауза после выключения прошлой поломки: окно W начинается за Δ_before (15 мин) до алерта —
# без паузы в W попадает хвост предыдущего сценария (найдено 13.12, решение 66).
COOLDOWN=${COOLDOWN:-1080}
LAST_OFF=runs/scenarios/.last-off
APP=${APP:-http://localhost:8090}
AM=${AM:-http://localhost:9093}
EXTRA=${EXTRA:-}                       # доп. поля запроса, например ',"maxInputTokens":32000'

CARD=$(curl -sf "$APP/api/scenarios/$ID") || { echo "нет карточки $ID или rca-app не запущен" >&2; exit 2; }
OUT=runs/scenarios/$ID-$(date -u +%Y%m%dT%H%M%S); mkdir -p "$OUT"
echo "$CARD" > "$OUT/card.json"
log() { echo "[$(date -u +%H:%M:%S)] $*" | tee -a "$OUT/scenario.log"; }

INC=${INCIDENT:-}
if [ -z "$INC" ]; then
  if [ -f "$LAST_OFF" ]; then
    WAIT=$(( $(cat "$LAST_OFF") + COOLDOWN - $(date +%s) ))
    if [ "$WAIT" -gt 0 ]; then log "пауза после прошлой поломки: $WAIT с"; sleep "$WAIT"; fi
  fi
  # 1. Тишина: фоновые алерты испортили бы инцидент (отчёт спринта 2, раздел 7).
  active() { curl -s "$AM/api/v2/alerts?active=true&silenced=false&inhibited=false" \
    | jq -r '[.[] | .labels.alertname + ":" + (.labels.service_name // .labels.group // .labels.k8s_container_name // "")] | join(", ")'; }
  for ((t = 0; ; t += 15)); do
    A=$(active); [ -z "$A" ] && break
    [ $t -ge "$QUIET_TIMEOUT" ] && { log "активные алерты не стихли: $A"; exit 3; }
    [ $((t % 60)) -eq 0 ] && log "жду тишины: $A"
    sleep 15
  done
  # 2. Поломка. Выключаем при любом выходе.
  SINCE=$(date -u +%Y-%m-%dT%H:%M:%SZ)
  revert() { stand/inject.sh "$OUT/card.json" off >> "$OUT/inject.log" 2>&1 && log "поломка $ID выключена" \
    || log "ВНИМАНИЕ: поломку $ID выключить не удалось, см. $OUT/inject.log"; date +%s > "$LAST_OFF"; }
  trap revert EXIT
  stand/inject.sh "$OUT/card.json" on 2>&1 | tee -a "$OUT/inject.log"
  log "поломка $ID включена, жду алерт (до ${ALERT_TIMEOUT} с)"
  # 3. Инцидент создаёт webhook Alertmanager → платформа (окна W и B фиксируются в момент приёма).
  for ((t = 0; t < ALERT_TIMEOUT; t += 10)); do
    INC=$(curl -s "$APP/api/incidents?since=$SINCE" | jq -r '.[0].id // empty')
    [ -n "$INC" ] && break
    sleep 10
  done
  [ -n "$INC" ] || { log "алерта нет за ${ALERT_TIMEOUT} с — сценарий брак (нет симптомов)"; exit 4; }
  log "инцидент $INC: $(curl -s "$APP/api/incidents?since=$SINCE" | jq -c '.[0].alerts') через $(( $(date +%s) - $(date -ju -f %Y-%m-%dT%H:%M:%SZ "$SINCE" +%s) )) с"
fi
echo "$INC" > "$OUT/incident.txt"

# 4. Стратегии на одном окне, вперемешку по повторам (docs/4.8, раздел 6).
printf "strategy\trep\ttop3\thit@1\thit@3\tcause@1\tin_tokens\tllm_req\tseconds\terror\n" | tee "$OUT/summary.tsv"
for r in $(seq 1 "$REPEATS"); do
  for s in $STRATEGIES; do
    curl -s -m 1200 -X POST "$APP/api/investigations" -H 'Content-Type: application/json' \
      -d "{\"incidentId\":\"$INC\",\"strategy\":\"$s\",\"scenario\":\"$ID\",\"series\":\"$SERIES\"$EXTRA}" > "$OUT/$s-$r.json"
    jq -r --arg s "$s" --arg r "$r" '[$s, $r, ((.evaluation.answer_services // []) | join(",")),
      .evaluation.hit_at_1, .evaluation.hit_at_3, .evaluation.cause_at_1,
      .usage.input_tokens, .usage.llm_requests, .timing.total_seconds, (.error // "")] | @tsv' "$OUT/$s-$r.json" \
      | tee -a "$OUT/summary.tsv"
  done
done
log "готово: $OUT"
