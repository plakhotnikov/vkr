-- Строки в том виде, в каком их записал код спринта 3.
insert into incident (id, source, group_key, t0, t_run, window_start, window_end, baseline_start, baseline_end, last_seen_at)
values ('old', 'manual', null, '2026-12-26T12:00Z', '2026-12-26T12:02Z', '2026-12-26T11:45Z', '2026-12-26T12:02Z', '2026-12-26T10:45Z', '2026-12-26T11:45Z', '2026-12-26T12:02Z');
insert into alert (incident_id, position, name, severity, status, starts_at, labels, annotations)
values ('old', 1, 'ManualInvestigation', 'manual', 'firing', '2026-12-26T12:00Z', '{"service_name": "checkout"}', '{}');
insert into run (id, incident_id, strategy, series, model, prompt_version, limits, disabled_sources, topology, started_at, stop_reason, error, input_tokens, cached_input_tokens, output_tokens, llm_requests, timing, context, missing)
values
 ('old-s5', 'old', 'S5', 'trial', 'gpt-5.4-mini', 's5-v1',
  '{"maxSteps": 12, "maxInputTokens": 120000, "maxTime": "PT5M", "reserveTokens": 12000, "stallSteps": 3, "maxOutputTokens": 4000}',
  '{traces}', 'static', '2026-12-26T12:05Z', 'final_answer', null, 4000, 100, 200, 2,
  '{"llm_seconds": 3.1, "tools_seconds": 0.4, "total_seconds": 3.6}', '{"alert_services": ["checkout"], "signals_total": 3, "prompt": "p"}', '{traces}'),
 ('old-error', 'old', 'S1', 'smoke2', null, null, null, '{xx}', null, '2026-12-26T14:09Z', 'error',
  'IllegalStateException: get_signals: {"error":"IllegalArgumentException: неизвестный источник в [xx]"}', 0, 0, 0, 0,
  '{"llm_seconds": 0, "tools_seconds": 0, "total_seconds": 0.03}', null, null);
insert into run_step (run_id, step, input_tokens, output_tokens, details)
values ('old-s5', 1, 2000, 100, '{"estimated_input_tokens": 1990, "next_check": "logs", "tool_calls": [{"id": "R1", "name": "query_logs", "ok": true}]}'),
       ('old-s5', 2, 2000, 100, '{"estimated_input_tokens": 1990, "tool_calls": [{"name": "final_answer"}]}');
insert into tool_call (run_id, position, ref, step, tool, args, ok, seconds, result, details)
values ('old-s5', 1, 'D1', null, 'get_signals', '{}', true, 0.2, null, '{"chars": 900}'),
       ('old-s5', 2, 'R1', 1, 'query_logs', '{"logql": "{a}"}', true, 0.2, 'payment', '{"chars": 7}');
insert into hypothesis (run_id, step, rank, service, cause_group, subtype, explanation)
values ('old-s5', 1, 1, 'checkout', 'dependency_failure', 's', null), ('old-s5', null, 1, 'payment', 'code_error', 's', 'e');
insert into evaluation (run_id, scenario, split, truth_services, truth_cause, hit_at_1, hit_at_3, truth_rank, cause_at_1, by_step)
values ('old-s5', 'payment-failure-50', 'train', '{payment}', 'code_error', true, true, 1, true, '[{"step": 1, "hit_at_1": false, "hit_at_3": true}]');
