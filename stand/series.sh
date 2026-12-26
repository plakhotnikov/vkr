#!/usr/bin/env bash
# Серия сценариев подряд. Сбой одного сценария не останавливает остальные.
#   SERIES=trial stand/series.sh                       # все карточки
#   SERIES=main REPEATS=5 stand/series.sh ad-failure cart-failure
set -uo pipefail
cd "$(dirname "$0")/.."
export SERIES=${SERIES:-trial}
[ $# -gt 0 ] || set -- $(cd scenarios && ls *.yaml | sed 's/\.yaml$//')
for id in "$@"; do
  echo "=== $id"
  stand/scenario.sh "$id"; code=$?
  [ $code -eq 0 ] || echo "!!! $id: код $code (3 — фоновые алерты, 4 — нет алерта)"
done
echo "=== серия $SERIES закончена"
