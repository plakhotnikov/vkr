#!/usr/bin/env python3
"""Сводка тестирования по инцидентам: runs/scenarios/<сценарий>-<время>/<стратегия>-<повтор>.json.

Таблица Markdown по паре (сценарий, стратегия): AC@1, AC@3, группа причины, токены, время, запросы,
ссылки (уровни 1–2). Метрики — docs/4.8, раздел 2–3. Пример:

    python3 stand/summarize.py                      # все серии
    python3 stand/summarize.py runs/scenarios/payment-failure-50-2026*
"""
import glob
import json
import os
import statistics
import sys
from collections import defaultdict

ORDER = ["S1", "S3", "S4", "S5"]


def load(dirs):
    rows = []
    for d in dirs:
        card_path = os.path.join(d, "card.json")
        if not os.path.exists(card_path):
            continue
        scenario = json.load(open(card_path))["id"]
        for f in sorted(glob.glob(os.path.join(d, "S*-*.json"))):
            name = os.path.basename(f)[:-5]
            strategy, rep = name.split("-", 1)
            try:
                r = json.load(open(f))
            except json.JSONDecodeError:
                continue
            rows.append((scenario, strategy, rep, r, d))
    return rows


def frac(xs):
    xs = [x for x in xs if x is not None]
    return f"{sum(1 for x in xs if x)}/{len(xs)}" if xs else "—"


def refs(r):
    marks = r.get("ref_check") or []
    total = sum(m["refs"] for m in marks)
    exist = sum(m["exist"] for m in marks)
    topic = sum(m["on_topic"] for m in marks)
    return total, exist, topic


def main(argv):
    dirs = argv or sorted(glob.glob("runs/scenarios/*"))
    rows = load(dirs)
    if not rows:
        print("нет запусков")
        return
    groups = defaultdict(list)
    for scenario, strategy, rep, r, d in rows:
        groups[(scenario, strategy)].append(r)

    print("| Сценарий | Стратегия | Ответ (топ-1) | AC@1 | AC@3 | Причина@1 | Вход. токены, медиана | Запросы | Время, с (медиана) | Ссылки: есть / по теме | Ошибки |")
    print("|---|---|---|---|---|---|---|---|---|---|---|")
    scenarios = sorted({k[0] for k in groups})
    for sc in scenarios:
        for st in ORDER:
            rs = groups.get((sc, st))
            if not rs:
                continue
            ev = [r.get("evaluation") or {} for r in rs]
            tops = [(e.get("answer_services") or ["—"])[0] for e in ev]
            top = ", ".join(f"{t}×{tops.count(t)}" for t in sorted(set(tops), key=tops.index))
            tok = [r["usage"]["input_tokens"] for r in rs if r.get("usage")]
            req = [r["usage"]["llm_requests"] for r in rs if r.get("usage")]
            sec = [r["timing"]["total_seconds"] for r in rs if r.get("timing")]
            rt = [refs(r) for r in rs]
            total = sum(x[0] for x in rt)
            ref = f"{sum(x[1] for x in rt)}/{total} · {sum(x[2] for x in rt)}/{total}" if total else "—"
            errs = sum(1 for r in rs if r.get("error"))
            print(f"| {sc} | {st} | {top} | {frac([e.get('hit_at_1') for e in ev])} | {frac([e.get('hit_at_3') for e in ev])} "
                  f"| {frac([e.get('cause_at_1') for e in ev])} | {int(statistics.median(tok)) if tok else 0} "
                  f"| {statistics.median(req) if req else 0:g} | {statistics.median(sec) if sec else 0:.1f} | {ref} | {errs} |")

    print("\nИтого по стратегиям:\n")
    print("| Стратегия | Запусков | AC@1 | AC@3 | Причина@1 | Вход. токены, медиана | Время, с (медиана) |")
    print("|---|---|---|---|---|---|---|")
    for st in ORDER:
        rs = [r for (sc, s), lst in groups.items() if s == st for r in lst]
        if not rs:
            continue
        ev = [r.get("evaluation") or {} for r in rs]
        tok = [r["usage"]["input_tokens"] for r in rs]
        sec = [r["timing"]["total_seconds"] for r in rs]
        print(f"| {st} | {len(rs)} | {frac([e.get('hit_at_1') for e in ev])} | {frac([e.get('hit_at_3') for e in ev])} "
              f"| {frac([e.get('cause_at_1') for e in ev])} | {int(statistics.median(tok))} | {statistics.median(sec):.1f} |")


if __name__ == "__main__":
    main(sys.argv[1:])
