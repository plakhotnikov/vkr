#!/usr/bin/env python3
"""Сводка запусков из PostgreSQL через REST API платформы (GET /api/runs): AC@1, AC@3, группа причины,
токены, время, запросы, ссылки уровней 1–2, причины остановки. Метрики — docs/4.8, разделы 2–3.

    python3 stand/summarize.py trial              # серия
    python3 stand/summarize.py trial sources      # несколько серий
    APP=http://localhost:8090 python3 stand/summarize.py ...
"""
import json
import os
import statistics
import sys
import urllib.parse
import urllib.request
from collections import Counter, defaultdict

APP = os.environ.get("APP", "http://localhost:8090")
# Прокси хоста не должен перехватывать localhost.
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def runs(series):
    with OPENER.open(f"{APP}/api/runs?series={urllib.parse.quote(series)}", timeout=30) as r:
        return json.load(r)


def frac(xs):
    xs = [x for x in xs if x is not None]
    return f"{sum(map(bool, xs))}/{len(xs)}" if xs else "—"


def med(rs, key):
    xs = [r[key] for r in rs if r.get(key) is not None]
    return statistics.median(xs) if xs else 0


def cond(r):
    """Условия запуска: «−traces, граф: static»; пусто — обычный запуск."""
    parts = []
    if r["disabled_sources"]:
        parts.append("без " + ", ".join(r["disabled_sources"]))
    if r["topology"]:
        parts.append("граф: " + r["topology"])
    return "; ".join(parts)


def cells(rs):
    total = sum(r["refs"] or 0 for r in rs)
    refs = f"{sum(r['refs_exist'] or 0 for r in rs)}/{total} · {sum(r['refs_on_topic'] or 0 for r in rs)}/{total}" if total else "—"
    return (f"{frac(r['hit_at_1'] for r in rs)} | {frac(r['hit_at_3'] for r in rs)} | {frac(r['cause_at_1'] for r in rs)} "
            f"| {med(rs, 'input_tokens'):.0f} | {med(rs, 'llm_requests'):g} | {med(rs, 'seconds'):.1f} | {refs} "
            f"| {sum(1 for r in rs if r['error'])}")


HEAD = "AC@1 | AC@3 | Причина@1 | Вход. токены, медиана | Запросы | Время, с (медиана) | Ссылки: есть · по теме | Ошибки"


def table(title, first, groups, extra=None):
    print(f"\n{title}\n\n| {' | '.join(first)} | {HEAD} |\n|{'---|' * (len(first) + 8)}")
    for key in sorted(groups):
        rs = groups[key]
        lead = [str(k) or "обычные" for k in key] + ([extra(rs)] if extra else [])
        print(f"| {' | '.join(lead)} | {cells(rs)} |")


def main(argv):
    if not argv:
        sys.exit(__doc__)
    # Без карточки сравнивать не с чем.
    rows = [r for s in argv for r in runs(s) if r["scenario"]]
    if not rows:
        sys.exit("нет запусков с карточкой в серии " + ", ".join(argv))
    by_scenario, by_strategy, by_split = defaultdict(list), defaultdict(list), defaultdict(list)
    for r in rows:
        by_scenario[(r["scenario"], cond(r), r["strategy"])].append(r)
        by_strategy[(cond(r), r["strategy"])].append(r)
        by_split[(r["split"] or "", cond(r), r["strategy"])].append(r)

    def top(rs):
        c = Counter((r["services"] or ["—"])[0] for r in rs)
        return ", ".join(s if n == 1 and len(rs) == 1 else f"{s}×{n}" for s, n in c.most_common())

    table("По сценариям:", ["Сценарий", "Условия", "Стратегия", "Ответ (топ-1)"], by_scenario, top)
    table("По стратегиям:", ["Условия", "Стратегия"], by_strategy)
    table("По выборкам:", ["Выборка", "Условия", "Стратегия"], by_split)

    stops = defaultdict(Counter)
    for r in rows:
        if r["strategy"] in ("S5", "S6"):
            stops[r["strategy"]][r["stop_reason"]] += 1
    for s, c in sorted(stops.items()):
        print(f"\nОстановка {s}: " + ", ".join(f"{k} — {n}" for k, n in c.most_common()))

    # Кривая по шагам: AC@1 гипотез после шага k; закончивший раньше держит последнее значение.
    # Только обычные условия: без источников кривая другая.
    curves = [r["by_step"] for r in rows if r["strategy"] == "S5" and r["by_step"] and not cond(r)]
    if curves:
        last = max(c[-1]["step"] for c in curves)
        print("\nКривая S5, AC@1 после шага k: " + ", ".join(
            f"{k}: {frac([p for p in c if p['step'] <= k][-1]['hit_at_1'] for c in curves if c[0]['step'] <= k)}" for k in range(1, last + 1)))


if __name__ == "__main__":
    main(sys.argv[1:])
