"""Колбэк LiteLLM: каждая удачная LLM-операция -> строка JSONL с токенами и временем.

Метка запуска берётся из поля ``user`` запроса (платформа и ask.sh для HolmesGPT
передают туда run id), так затраты разных стратегий считаются одинаково (решения 20–21).
"""

import json
import os
from pathlib import Path

from litellm.integrations.custom_logger import CustomLogger

LOG = Path(os.environ.get("VKR_LLM_USAGE_LOG", Path(__file__).resolve().parents[2] / "runs" / "llm-usage.jsonl"))


class UsageLogger(CustomLogger):
    async def async_log_success_event(self, kwargs, response_obj, start_time, end_time):
        usage = getattr(response_obj, "usage", None)
        details = getattr(usage, "prompt_tokens_details", None)
        rec = {
            "t": start_time.isoformat(),
            "seconds": round((end_time - start_time).total_seconds(), 3),
            "model": kwargs.get("model"),
            "user": (kwargs.get("litellm_params") or {}).get("proxy_server_request", {}).get("body", {}).get("user")
            or kwargs.get("user"),
            "input_tokens": getattr(usage, "prompt_tokens", None),
            "cached_input_tokens": getattr(details, "cached_tokens", None) if details else None,
            "output_tokens": getattr(usage, "completion_tokens", None),
            "cost_usd": kwargs.get("response_cost"),
            "tool_calls": len(getattr(response_obj.choices[0].message, "tool_calls", None) or []),
        }
        LOG.parent.mkdir(parents=True, exist_ok=True)
        with LOG.open("a") as f:
            f.write(json.dumps(rec) + "\n")


logger = UsageLogger()
