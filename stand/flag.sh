#!/usr/bin/env bash
# Включить сбой демо через feature flag: ./flag.sh paymentFailure 50%   |   ./flag.sh paymentFailure off
# Правит файл флагов в общем томе flagd (flagd перечитывает его сам). Без аргументов — список флагов.
set -euo pipefail
ns=otel-demo
pod=$(kubectl -n $ns get pod -l app.kubernetes.io/component=flagd -o jsonpath='{.items[0].metadata.name}')
file=/app/data/demo.flagd.json
json=$(kubectl -n $ns exec "$pod" -c flagd-ui -- cat $file)

if [[ $# -eq 0 ]]; then
  python3 -c 'import sys,json
for n,f in json.load(sys.stdin)["flags"].items(): print(n.ljust(32), f["defaultVariant"].ljust(8), list(f["variants"]))' <<<"$json"
  exit 0
fi

flag=$1 variant=$2
new=$(python3 -c 'import sys,json
d=json.load(sys.stdin); f=d["flags"][sys.argv[1]]
assert sys.argv[2] in f["variants"], "варианты: %s" % list(f["variants"])
f["defaultVariant"]=sys.argv[2]; print(json.dumps(d,indent=2))' "$flag" "$variant" <<<"$json")
kubectl -n $ns exec -i "$pod" -c flagd-ui -- sh -c "cat > $file" <<<"$new"
echo "$(date -u +%FT%TZ) $flag=$variant"
