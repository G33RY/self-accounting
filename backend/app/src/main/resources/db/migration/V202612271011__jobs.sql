-- One row per job (platform/jobs, docs/spring-platform-adoption.md §5.2): where its schedule stands,
-- the claim that keeps two runs of it from overlapping, its retry state and pending requests.
create table scheduled_job (
    id               uuid primary key,
    name             text        not null unique,
    state            text        not null check (state in ('IDLE', 'RUNNING', 'RETRY_PENDING', 'GAVE_UP')),
    -- The run holding the claim, until claimed_until; a claim past it is abandoned or stuck.
    run_id           uuid,
    claimed_until    timestamptz,
    -- Failed attempts since the last success.
    attempts         integer     not null default 0,
    next_attempt_at  timestamptz,
    -- The last cron fire handled (run, caught up or missed); for an interval job, its last start.
    last_fire_at     timestamptz not null,
    last_success_at  timestamptz,
    -- The last time a sweep looked for work, found or not.
    last_checked_at  timestamptz,
    requested_at     timestamptz,
    -- Why the pending request was made: catalog texts ({key, params, english}), merged into one run.
    request_causes   jsonb       not null default '[]',
    created_at       timestamptz not null,
    updated_at       timestamptz not null
);

-- The journal: one row per run, and one per missed cron fire. Never pruned.
create table job_run (
    id               uuid primary key,
    job              text        not null,
    trigger          text        not null check (trigger in ('SCHEDULED', 'CATCH_UP', 'RETRY', 'REQUESTED', 'MANUAL', 'STARTUP')),
    scheduled_for    timestamptz,
    attempt          integer     not null,
    started_at       timestamptz not null,
    finished_at      timestamptz,
    outcome          text        not null
        check (outcome in ('RUNNING', 'SUCCEEDED', 'IDLE', 'FAILED', 'TIMED_OUT', 'ABANDONED', 'MISSED')),
    summary          text,
    error            text,
    next_attempt_at  timestamptz,
    created_at       timestamptz not null,
    updated_at       timestamptz not null
);
create index job_run_job_idx on job_run (job, id desc);
