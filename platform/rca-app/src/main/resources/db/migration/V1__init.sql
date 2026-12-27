-- Хранение расследований (п. 4.3): инцидент → алерты → запуски → шаги, вызовы, гипотезы, ссылки,
-- рекомендации; автооценка по карточке и оценка инженера. ER-диаграмма — docs/4.3-storage.md.

create table incident (
    id             text primary key,
    source         text        not null check (source in ('alertmanager', 'manual')),
    group_key      text,                          -- группа Alertmanager; null — ручной запуск
    t0             timestamptz not null,          -- начало самого раннего алерта
    t_run          timestamptz not null,          -- момент приёма: окна зафиксированы
    window_start   timestamptz not null,
    window_end     timestamptz not null,
    baseline_start timestamptz not null,
    baseline_end   timestamptz not null,
    last_seen_at   timestamptz not null,          -- последнее уведомление по группе
    resolved_at    timestamptz,
    check (baseline_start < baseline_end and window_start < window_end)
);
create index incident_t_run on incident (t_run);
-- Открытый инцидент у группы один: повторная доставка webhook не создаёт второй.
create unique index incident_open_group on incident (group_key) where resolved_at is null and group_key is not null;

create table alert (
    id          bigint generated always as identity primary key,
    incident_id text        not null references incident on delete cascade,
    position    int         not null,
    name        text        not null,
    severity    text,
    status      text        not null,
    starts_at   timestamptz not null,
    labels      jsonb       not null,
    annotations jsonb       not null,
    late        boolean     not null default false, -- пришёл после создания инцидента: в диагностику не входит
    unique (incident_id, position)
);

create table run (
    id                  text primary key,
    incident_id         text        not null references incident on delete cascade,
    strategy            text        not null,
    series              text,                      -- серия экспериментов
    model               text,
    prompt_version      text,
    limits              jsonb,
    disabled_sources    text[]      not null default '{}', -- условие запуска: недоступные источники
    topology            text,                      -- источник графа; null — по умолчанию
    started_at          timestamptz not null,
    stop_reason         text,
    error               text,
    input_tokens        bigint      not null default 0,
    cached_input_tokens bigint      not null default 0,
    output_tokens       bigint      not null default 0,
    llm_requests        int         not null default 0,
    timing              jsonb       not null default '{}', -- секунды: llm, tools, total
    context             jsonb,                     -- подозреваемые, упаковка, запрос, снимок настроек
    missing             text[],                    -- чего не хватило по мнению модели; null — ответа нет
    created_at          timestamptz not null default now()
);
create index run_incident on run (incident_id);
create index run_series on run (series, strategy);

create table run_step (
    run_id        text   not null references run on delete cascade,
    step          int    not null,
    input_tokens  bigint not null default 0,
    output_tokens bigint not null default 0,
    details       jsonb  not null,
    primary key (run_id, step)
);

create table tool_call (
    run_id   text    not null references run on delete cascade,
    position int     not null,
    ref      text    not null,                     -- номер для ссылок: R1, R2, … (D1 — сбор платформой)
    step     int,
    tool     text    not null,
    args     jsonb,
    ok       boolean not null,
    seconds  double precision,
    result   text,
    details  jsonb   not null default '{}',
    primary key (run_id, position)
);

create table hypothesis (
    id          bigint generated always as identity primary key,
    run_id      text not null references run on delete cascade,
    step        int,                               -- null — итоговый ответ, иначе гипотеза после шага k
    rank        int  not null check (rank >= 1),
    service     text not null,
    cause_group text,
    subtype     text,
    explanation text,
    unique nulls not distinct (run_id, step, rank)
);

create table recommendation (
    id            bigint generated always as identity primary key,
    hypothesis_id bigint not null references hypothesis on delete cascade,
    position      int    not null,
    kind          text   not null check (kind in ('check', 'fix')),
    action        text   not null,
    unique (hypothesis_id, position)
);

-- Ссылки гипотезы и её рекомендаций на сигналы (S7) и вызовы (R3); уровни 1–2 проверяет платформа.
create table evidence (
    id                bigint generated always as identity primary key,
    hypothesis_id     bigint not null references hypothesis on delete cascade,
    recommendation_id bigint references recommendation on delete cascade, -- null — ссылка самой гипотезы
    position          int    not null,
    ref               text   not null,
    ref_exists        boolean,                     -- null — не проверялась (гипотезы промежуточных шагов)
    on_topic          boolean
);
create index evidence_hypothesis on evidence (hypothesis_id);

-- Автоматическое сравнение с карточкой сценария (docs/4.8, раздел 2).
create table evaluation (
    run_id         text primary key references run on delete cascade,
    scenario       text    not null,
    split          text,
    truth_services text[]  not null,
    truth_cause    text,
    hit_at_1       boolean not null,
    hit_at_3       boolean not null,
    truth_rank     int,
    cause_at_1     boolean,                        -- null — стратегия причину не даёт
    by_step        jsonb                           -- кривая по шагам S5
);
create index evaluation_scenario on evaluation (scenario);

-- Оценка инженера: причина, поддерживают ли данные вывод (уровень 3), польза рекомендаций 0–1–2.
create table review (
    id                   bigint generated always as identity primary key,
    hypothesis_id        bigint      not null references hypothesis on delete cascade,
    engineer             text        not null,
    cause_correct        boolean,
    evidence_supports    boolean,
    recommendation_score smallint check (recommendation_score between 0 and 2),
    comment              text,
    created_at           timestamptz not null default now(),
    unique (hypothesis_id, engineer)
);

create table webhook_event (
    id          bigint generated always as identity primary key,
    received_at timestamptz not null,
    group_key   text,
    status      text,
    incident_id text references incident on delete set null,
    payload     jsonb not null
);
