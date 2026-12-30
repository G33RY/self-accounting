create table document (
    id                  uuid primary key,
    sha256              char(64)    not null unique,
    source              text        not null check (source in ('EMAIL', 'UPLOAD', 'NAV')),
    file_name           text,
    mime_type           text        not null,
    size_bytes          bigint      not null,
    storage_key         text        not null,
    email_from          text,
    email_subject       text,
    email_message_id    text,
    status              text        not null
        check (status in ('RECEIVED', 'EXTRACTED', 'NEEDS_REVIEW', 'LINKED', 'IGNORED', 'EXTRACTION_FAILED')),
    -- Extraction as retried work (docs/spring-platform-adoption.md §5.4): failed attempts, when the
    -- next is due (null: nothing due) and the last error.
    attempts            integer     not null default 0,
    next_attempt_at     timestamptz,
    last_error          text,
    received_at         timestamptz not null,
    created_at          timestamptz not null,
    updated_at          timestamptz not null
);
create index document_status_idx on document (status);
-- The list's order and its keyset (D5, §4.5).
create index document_received_idx on document (received_at desc, id desc);
create index document_next_attempt_idx on document (next_attempt_at) where next_attempt_at is not null;

-- How far the daily storage check got: the last document id it reached. One row; no foreign key,
-- the cursor only orders the next batch.
create table storage_check_state (
    id         uuid primary key,
    cursor_id  uuid,
    created_at timestamptz not null,
    updated_at timestamptz not null
);
