-- Owner-facing texts are stored as a catalog key plus language-neutral parameters, next to their
-- English rendering (message / text), and rendered in the reader's language.

create table alert (
    id              uuid primary key,
    code            text        not null,
    severity        text        not null check (severity in ('INFO', 'WARNING', 'CRITICAL')),
    message         text        not null,
    message_key     text,
    message_params  jsonb       not null default '{}',
    -- Further texts listed under the message (e.g. the problems that block a filing).
    details         jsonb       not null default '[]',
    subject_type    text,
    subject_id      uuid,
    dedupe_key      text        not null unique,
    acked_at        timestamptz,
    acked_by        text,
    created_at      timestamptz not null,
    updated_at      timestamptz not null
);
-- The list's order and its keyset (D5, §4.5).
create index alert_created_idx on alert (created_at desc, id desc);

create table question (
    id            uuid primary key,
    kind          text        not null,
    subject_type  text,
    subject_id    uuid,
    text          text        not null,
    text_key      text,
    text_params   jsonb       not null default '{}',
    details       jsonb       not null default '[]',
    -- Each option is {value, label: {key, params, english}}.
    options       jsonb       not null default '[]',
    status        text        not null check (status in ('OPEN', 'ANSWERED', 'CANCELLED')),
    answer        text,
    answered_via  text,
    answered_by   text,
    answered_at   timestamptz,
    dedupe_key    text unique,
    created_at    timestamptz not null,
    updated_at    timestamptz not null
);

create table notification (
    id          uuid primary key,
    dedupe_key  text        not null unique,
    channel     text        not null check (channel in ('TELEGRAM', 'WEB')),
    text        text        not null,
    buttons     jsonb       not null default '[]',
    status      text        not null check (status in ('PENDING', 'SENT', 'FAILED', 'WEB_ONLY')),
    -- Sending as retried work (docs/spring-platform-adoption.md §5.4).
    attempts         integer     not null default 0,
    next_attempt_at  timestamptz,
    last_error       text,
    sent_at     timestamptz,
    created_at  timestamptz not null,
    updated_at  timestamptz not null
);
create index notification_next_attempt_idx on notification (next_attempt_at) where next_attempt_at is not null;
