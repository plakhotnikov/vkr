#!/usr/bin/env bash
# Включает поломку OpenTelemetry Demo: меняет defaultVariant флага.
# flagd читает не ConfigMap, а её копию в emptyDir (init-контейнер копирует при старте),
# общую с контейнером flagd-ui. Поэтому правим живой файл через flagd-ui (flagd перечитывает
# его сам) и ConfigMap — чтобы значение пережило перезапуск пода.
# Флаги с таргетингом (productCatalogFailure: «if product_id == X then A else B») flagd решает по
# правилу, а не по defaultVariant: ставим вариант в ветку совпадения (как flagd-ui), иначе «else» остаётся off.
# Пример: stand/flag.sh paymentFailure 50%   |   stand/flag.sh paymentFailure off
# Третий аргумент — перезапустить сервис, если он читает флаг только при старте
# (на стенде так ведёт себя checkout для kafkaQueueProblems): stand/flag.sh kafkaQueueProblems on checkout
set -euo pipefail
NAME=${1:?flag name}; VALUE=${2:?variant}; RESTART=${3:-}
K="kubectl --context kind-vkr -n otel-demo"
FILE=/app/data/demo.flagd.json

LIVE=$($K exec deploy/flagd -c flagd-ui -- cat $FILE)
jq -e --arg n "$NAME" --arg v "$VALUE" '.flags[$n].variants | has($v)' <<<"$LIVE" >/dev/null \
  || { echo "нет флага $NAME или варианта $VALUE" >&2; exit 2; }
SET='.flags[$n].defaultVariant = $v | if .flags[$n].targeting.if then .flags[$n].targeting.if[1] = $v else . end'
jq --arg n "$NAME" --arg v "$VALUE" "$SET" <<<"$LIVE" \
  | $K exec -i deploy/flagd -c flagd-ui -- sh -c "cat > $FILE"  # на месте: rename сломал бы слежение flagd за файлом

CM=$($K get configmap flagd-config -o json)
KEY=$(jq -r '.data | keys[] | select(endswith(".json"))' <<<"$CM")
PATCH=$(jq -c --arg k "$KEY" --arg n "$NAME" --arg v "$VALUE" \
  '{data: {($k): (.data[$k] | fromjson | .flags[$n].defaultVariant = $v
     | if .flags[$n].targeting.if then .flags[$n].targeting.if[1] = $v else . end | tojson)}}' <<<"$CM")
$K patch configmap flagd-config --type merge -p "$PATCH" >/dev/null

ACTUAL=$($K exec deploy/flagd -c flagd-ui -- cat $FILE | jq -r --arg n "$NAME" '.flags[$n].defaultVariant')
echo "{\"flag\":\"$NAME\",\"value\":\"$ACTUAL\",\"at\":\"$(date -u +%Y-%m-%dT%H:%M:%SZ)\"}"

if [ -n "$RESTART" ]; then
  $K rollout restart "deploy/$RESTART" >/dev/null && $K rollout status "deploy/$RESTART" --timeout=180s >/dev/null
  echo "{\"restarted\":\"$RESTART\",\"at\":\"$(date -u +%Y-%m-%dT%H:%M:%SZ)\"}"
fi
