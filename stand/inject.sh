#!/usr/bin/env bash
# Включает или выключает поломку по карточке (JSON): stand/inject.sh card.json on|off
#   flag       — флаг OpenTelemetry Demo (stand/flag.sh)
#   chaos-mesh — манифест scenarios/chaos/<name>.yaml
#   kubectl    — команды карточки apply / revert в namespace otel-demo
set -euo pipefail
CARD=${1:?card.json}; MODE=${2:?on|off}
cd "$(dirname "$0")/.."
f() { jq -r ".inject.$1 // empty" "$CARD"; }
K="kubectl --context kind-vkr"
case "$(f kind)" in
  flag)
    if [ "$MODE" = on ]; then stand/flag.sh "$(f name)" "$(f value)" $(f restart); else stand/flag.sh "$(f name)" off; fi ;;
  chaos-mesh)
    M=scenarios/chaos/$(f name).yaml
    if [ "$MODE" = on ]; then
      $K apply -f "$M"
      $K wait -f "$M" --for=condition=AllInjected --timeout=90s
    else
      $K delete -f "$M" --ignore-not-found --timeout=120s
    fi ;;
  kubectl)
    if [ "$MODE" = on ]; then ARGS=$(f apply); else ARGS=$(f revert); fi
    [ -n "$ARGS" ] || { echo "в карточке нет команды для $MODE" >&2; exit 2; }
    $K -n otel-demo $ARGS ;;   # без кавычек: в карточке — строка аргументов
  *) echo "неизвестный inject.kind: $(f kind)" >&2; exit 2 ;;
esac
