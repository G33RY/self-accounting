-- eÁFA M2M filing of an approved VAT return and its A60 (docs/eafa-m2m.md): one row per return
-- version per document. The app prepares it with NAV on its own (upload, finalize, status: this
-- files nothing); only the owner's recorded command files it (command_* columns). The retried work
-- (preparation steps, status polls) uses the shared attempts / next_attempt_at / last_error columns.
create table eafa_submission (
    id                       uuid        primary key,
    filing_id                uuid        not null references filing (id),
    -- VAT_DECLARATION: the analytics (earData.xsd); A60: the recapitulative statement (statementData.xsd).
    declaration_schema       text        not null check (declaration_schema in ('VAT_DECLARATION', 'A60')),
    method                   text        not null check (method in ('BASE', 'SELF_CHECK', 'CORRECTION')),
    nav_correction           boolean     not null default false,
    -- NAV's bar code when NAV asked for the correction (barCodeReference, 10 digits in the XSD).
    bar_code                 text check (bar_code ~ '^[0-9]{10}$'),
    -- The return this one modifies: its processing ID and this modification's index (from 1).
    reference_processing_id  text,
    reference_index          integer,
    state                    text        not null check (state in (
        'BLOCKED', 'PREPARING', 'PROCESSING', 'READY', 'SUBMITTING', 'SUBMITTED', 'SUBMIT_UNCONFIRMED',
        'PENDING_AUTHORIZATION', 'EBEV_READY', 'ABORTED', 'EXPIRED', 'GAVE_UP', 'SKIPPED')),
    -- Where an undone skip returns to.
    state_before_skip        text,
    nav_version              integer,
    upload_id                text,
    processing_id            text,
    nav_status               text,
    ebev_status              text,
    long_run_warning         text,
    -- When NAV first reported FINISHED; NAV drops a FINISHED return 30 days later (spec p. 153).
    ready_at                 timestamptz,
    issues                   jsonb       not null default '[]',
    messages                 jsonb       not null default '[]',
    -- The invoice of each uploaded analytics line, in line order: NAV's messages point at line numbers.
    line_invoices            jsonb       not null default '[]',
    xml_document_id          uuid references document (id),
    xml_sha3                 text,
    -- The declarationSummary we sent and the one NAV returned on submission, in thousand forints.
    summary                  jsonb,
    nav_summary              jsonb,
    command_actor            text,
    command_channel          text check (command_channel in ('WEB', 'TELEGRAM')),
    command_confirmation     text,
    command_at               timestamptz,
    submitted_at             timestamptz,
    bevfeld_document_id      uuid references document (id),
    attempts                 integer     not null default 0,
    next_attempt_at          timestamptz,
    last_error               text,
    created_at               timestamptz not null,
    updated_at               timestamptz not null,
    unique (filing_id, declaration_schema)
);

create index eafa_submission_next_attempt_idx on eafa_submission (next_attempt_at) where next_attempt_at is not null;

-- The second Telegram button now confirms either a provisional approval or a NAV submission; a
-- token is spent only for the purpose it was issued for. Existing tokens are approvals.
alter table telegram_confirmation
    add column purpose text not null default 'APPROVE_PROVISIONAL' check (purpose in ('APPROVE_PROVISIONAL', 'NAV_SUBMIT'));
