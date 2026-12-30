-- A mail the e-mail Worker delivered: stored before it is processed, so a processing failure is
-- retried here instead of by the Worker (docs/spring-platform-adoption.md §5.4, §7.2). The id is
-- derived from the Worker's intake key, so a re-delivery is the same row.
create table intake_mail (
    id               uuid primary key,
    raw              bytea       not null,
    envelope_from    text,
    envelope_to      text,
    -- Who delivered it (the service token's identity), the actor of everything processing does.
    delivered_by     text        not null,
    status           text        not null check (status in ('RECEIVED', 'PROCESSED', 'FAILED')),
    attempts         integer     not null default 0,
    next_attempt_at  timestamptz,
    last_error       text,
    created_at       timestamptz not null,
    updated_at       timestamptz not null
);
create index intake_mail_next_attempt_idx on intake_mail (next_attempt_at) where next_attempt_at is not null;
