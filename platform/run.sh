#!/usr/bin/env bash
# Сборка и запуск платформы: telemetry-mcp (:8091) и rca-app (:8090).
# Нужны JDK 21, Docker (база — compose.yaml) и проброшенные порты стенда (stand/port-forward.sh). Ключ LLM — из ../.env.
# Через общий LLM-прокси (stand/litellm/up.sh): VKR_LLM_VIA_PROXY=1 ./run.sh
set -euo pipefail
cd "$(dirname "$0")"
export MAVEN_SKIP_RC=true JAVA_HOME=${JAVA_HOME_21:-$(/usr/libexec/java_home -v 21)}
set -a; [ -f ../.env ] && . ../.env; set +a
unset HTTP_PROXY HTTPS_PROXY http_proxy https_proxy ALL_PROXY all_proxy
if [ "${VKR_LLM_VIA_PROXY:-0}" = 1 ]; then
  export VKR_LLM_BASE_URL=http://localhost:4000/v1 VKR_LLM_API_KEY=$LITELLM_MASTER_KEY
fi
# clean: iCloud-синхронизация рабочего стола оставляет в target/ дубликаты «X 2.class»
mvn -q -B -DskipTests clean package
mkdir -p ../runs
docker compose -f compose.yaml up -d --wait db
"$JAVA_HOME/bin/java" -jar telemetry-mcp/target/telemetry-mcp-0.1.0.jar > ../runs/telemetry-mcp.log 2>&1 &
MCP=$!
trap 'kill $MCP 2>/dev/null' EXIT
until nc -z localhost 8091 2>/dev/null; do kill -0 $MCP 2>/dev/null || { echo "telemetry-mcp упал, см. runs/telemetry-mcp.log" >&2; exit 1; }; sleep 1; done
"$JAVA_HOME/bin/java" -jar rca-app/target/rca-app-0.1.0.jar
