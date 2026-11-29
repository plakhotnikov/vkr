# /// script
# requires-python = ">=3.11"
# dependencies = ["openai>=1.60,<3", "mcp>=2.3,<3"]
# ///
"""Проверка цепочки LLM ↔ MCP ↔ телеметрия стенда (спринт 2, проверка реализуемости).

Модель (через LiteLLM-прокси) получает инструменты mcp-grafana и вопрос об инциденте,
сама вызывает инструменты и отвечает. Протокол (шаги, вызовы, токены из usage)
сохраняется в JSON — заготовка протокола запуска из 4.4.

Запуск:  uv run stand/smoke/llm_mcp_smoke.py --model gpt-5-mini "вопрос"
"""

import argparse
import asyncio
import json
import os
import time
from datetime import datetime, timezone
from pathlib import Path

from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client
from openai import OpenAI

SYSTEM = (
    "Ты инженер SRE и расследуешь инцидент в микросервисном приложении OpenTelemetry Demo. "
    "Данные доступны только через инструменты Grafana: метрики в Prometheus, трассировки в Jaeger, "
    "логи в OpenSearch. Сначала найди источники данных (datasources), потом запрашивай данные. "
    "Для Prometheus есть отдельные инструменты. Jaeger и OpenSearch запрашивай через grafana_api_request "
    "(только GET) по пути /api/datasources/proxy/uid/<uid источника>/...: для Jaeger — его HTTP API "
    "(/api/services, /api/traces?service=..., /api/dependencies?endTs=...&lookback=...), для OpenSearch — "
    "/otel-logs-*/_search?q=...&size=... . Ответы большие: сужай параметр jq. "
    "Схема данных стенда: jq применяется к телу ответа источника; у Jaeger тело {\"data\": [трассы]}, "
    "трасса = {traceID, spans[{operationName, processID, tags[{key,value}]}], processes{pID: {serviceName}}}, "
    "ошибка спана — тег error=true. Prometheus: метка сервиса service_name; span-метрики "
    "traces_span_metrics_calls_total{service_name, span_name, status_code=\"STATUS_CODE_ERROR\"|...} и "
    "traces_span_metrics_duration_milliseconds_bucket. OpenSearch: поля resource.service.name, "
    "severity.text (info|warn|error, нижний регистр), body, traceId, @timestamp. "
    "Не выдумывай: опирайся на полученные данные и указывай, на какие именно. "
    "Ответь списком до 3 гипотез: сервис, причина, на чём основано, что проверить."
)

# Слишком длинные ответы инструментов обрезаем, иначе контекст взрывается.
MAX_TOOL_CHARS = 12_000


def mcp_tool_to_openai(tool) -> dict:
    return {
        "type": "function",
        "function": {
            "name": tool.name,
            "description": (tool.description or "")[:1024],
            "parameters": tool.input_schema or {"type": "object", "properties": {}},
        },
    }


def tool_result_text(result) -> str:
    parts = [c.text for c in result.content if getattr(c, "type", "") == "text"]
    text = "\n".join(parts) or json.dumps(result.model_dump(), ensure_ascii=False)[:MAX_TOOL_CHARS]
    if len(text) > MAX_TOOL_CHARS:
        text = text[:MAX_TOOL_CHARS] + f"\n…[обрезано, всего {len(text)} символов]"
    return text


async def run(args) -> None:
    llm = OpenAI(base_url=args.llm_url, api_key=os.environ.get("LITELLM_MASTER_KEY", "sk-vkr-local"))
    log = {
        "started_at": datetime.now(timezone.utc).isoformat(),
        "model": args.model,
        "question": args.question,
        "steps": [],
    }
    t0 = time.monotonic()

    async with streamable_http_client(args.mcp_url) as (read, write):
        async with ClientSession(read, write) as mcp:
            await mcp.initialize()
            tools = (await mcp.list_tools()).tools
            print(f"MCP: {len(tools)} инструментов: {', '.join(t.name for t in tools)}\n")
            if args.list_tools:
                return
            oa_tools = [mcp_tool_to_openai(t) for t in tools]

            messages = [{"role": "system", "content": SYSTEM}, {"role": "user", "content": args.question}]
            for step in range(1, args.max_steps + 1):
                resp = llm.chat.completions.create(model=args.model, messages=messages, tools=oa_tools)
                msg = resp.choices[0].message
                usage = resp.usage.model_dump() if resp.usage else {}
                entry = {"step": step, "usage": usage, "tool_calls": []}
                messages.append(msg.model_dump(exclude_none=True))

                if not msg.tool_calls:
                    entry["answer"] = msg.content
                    log["steps"].append(entry)
                    print(f"── ответ (шаг {step}) ──\n{msg.content}")
                    break

                for call in msg.tool_calls:
                    name, raw = call.function.name, call.function.arguments or "{}"
                    print(f"[{step}] {name}({raw[:200]})")
                    try:
                        result = await mcp.call_tool(name, json.loads(raw))
                        text = tool_result_text(result)
                    except Exception as e:  # ошибка инструмента — тоже данные для модели
                        text = f"Ошибка инструмента: {e}"
                    entry["tool_calls"].append({"name": name, "arguments": raw, "result_chars": len(text),
                                                "result_head": text[:500]})
                    messages.append({"role": "tool", "tool_call_id": call.id, "content": text})
                log["steps"].append(entry)
            else:
                print(f"Лимит шагов {args.max_steps} исчерпан без ответа")
                log["stop_reason"] = "max_steps"

    log["elapsed_s"] = round(time.monotonic() - t0, 1)
    log["prompt_tokens_total"] = sum(s["usage"].get("prompt_tokens", 0) for s in log["steps"])
    log["completion_tokens_total"] = sum(s["usage"].get("completion_tokens", 0) for s in log["steps"])
    out = Path(args.out_dir) / f"run-{datetime.now():%Y%m%d-%H%M%S}.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(log, ensure_ascii=False, indent=2))
    print(f"\nШагов: {len(log['steps'])}, время: {log['elapsed_s']} с, "
          f"токены: вход {log['prompt_tokens_total']}, выход {log['completion_tokens_total']}\nПротокол: {out}")


def main() -> None:
    p = argparse.ArgumentParser()
    p.add_argument("question", nargs="?", default=(
        "Пришёл алерт: растёт доля ошибок на frontend за последние 15 минут. Найди причину."))
    p.add_argument("--model", default="gpt-5-mini")
    p.add_argument("--llm-url", default="http://127.0.0.1:4000/v1")
    p.add_argument("--mcp-url", default="http://127.0.0.1:8000/mcp")
    p.add_argument("--max-steps", type=int, default=15)
    p.add_argument("--out-dir", default=str(Path(__file__).parent / "runs"))
    p.add_argument("--list-tools", action="store_true", help="только показать инструменты MCP")
    asyncio.run(run(p.parse_args()))


if __name__ == "__main__":
    main()
