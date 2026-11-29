# Стенд: OpenTelemetry Demo в kind

Спринт 2 (16–29.11.2026): проверка технической реализуемости. Поднимаем демо, проверяем сбор телеметрии и подключаем LLM через MCP.

| Компонент | Где | Что |
| --- | --- | --- |
| kind-кластер `vkr` | Docker | Один узел, [kind-config.yaml](kind-config.yaml) |
| OpenTelemetry Demo 3.1.0 (чарт 0.42.8) | namespace `otel-demo` | Магазин, нагрузка, flagd, Collector |
| Prometheus | в демо | Метрики (OTLP от Collector, span-метрики) |
| Jaeger | в демо | Трассировки, хранение в памяти (теряются при рестарте пода) |
| OpenSearch | в демо | Логи, индекс `otel-logs-*` |
| Grafana | в демо | Источники данных для mcp-grafana |
| LiteLLM | хост, [docker-compose.yaml](docker-compose.yaml) | Общий LLM-прокси к OpenAI, `127.0.0.1:4000` |
| mcp-grafana 2.3.0 | хост, [docker-compose.yaml](docker-compose.yaml) | MCP-сервер, только чтение, `127.0.0.1:8000/mcp` |
| [flag.sh](flag.sh) | хост | Включение сбоев демо: `./stand/flag.sh paymentFailure 50%` |

Отключены AI-компоненты самого магазина (`agent`, `chatbot`, `mcp`) и `telemetry-docs`. Браузерная нагрузка тоже выключена: [demo-values.yaml](demo-values.yaml).

## Запуск

Нужны Docker Desktop, kind, Helm, uv.

```bash
./stand/up.sh
```

`up.sh` заменяет в переменных прокси хоста `127.0.0.1` на `host.docker.internal`. Без этого узел kind не может скачивать образы. Первый запуск занимает 5–10 минут.

Доступ к UI и Grafana для MCP:

```bash
kubectl -n otel-demo port-forward svc/frontend-proxy 8080:8080
```

```bash
kubectl -n otel-demo port-forward --address 0.0.0.0 svc/grafana 3000:80
```

- Магазин: http://localhost:8080
- Jaeger: http://localhost:8080/jaeger/ui
- Grafana: http://localhost:8080/grafana
- Флаги сбоев: http://localhost:8080/feature

LLM-прокси и MCP:

```bash
cp stand/.env.example stand/.env   # вписать OPENAI_API_KEY
```

```bash
LLM_HTTPS_PROXY=http://host.docker.internal:17890 docker compose -f stand/docker-compose.yaml up -d
```

`LLM_HTTPS_PROXY` указывается, только если OpenAI доступен через прокси хоста.

## Проверка LLM ↔ MCP

Если в системе задан `http_proxy`, локальные адреса нужно исключить, иначе запросы к `127.0.0.1` уйдут в прокси: `export NO_PROXY='*'`.

У mcp-grafana нет отдельных инструментов для Jaeger и OpenSearch. Модель обращается к ним через `grafana_api_request`: GET на `/api/datasources/proxy/uid/<uid>/…`. UID источников: `webstore-metrics`, `webstore-traces`, `webstore-logs`.

```bash
uv run stand/smoke/llm_mcp_smoke.py --list-tools
```

```bash
uv run stand/smoke/llm_mcp_smoke.py --model gpt-5-mini
```

Протоколы запусков сохраняются в `stand/smoke/runs/`: шаги, вызовы инструментов, токены из `usage`.

## Остановка

```bash
kind delete cluster --name vkr
```

```bash
docker compose -f stand/docker-compose.yaml down
```
