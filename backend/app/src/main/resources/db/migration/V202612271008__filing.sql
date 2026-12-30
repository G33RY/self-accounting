create table filing (
    id                   uuid primary key,
    kind                 text        not null check (kind in ('VAT_RETURN', 'CONTRIBUTIONS_2658', 'HIPA')),
    period_start         date        not null,
    period_end           date        not null,
    version              integer     not null,
    -- EXTERNAL: a period before the app took over (setting managedFrom), filed by the accountant. Its
    -- stored figures are the app's own computation, kept only for comparison; it is never a task.
    state                text        not null check (state in ('DRAFT', 'BLOCKED', 'AWAITING_APPROVAL', 'APPROVED', 'SUBMITTED', 'ACCEPTED', 'REJECTED', 'SUPERSEDED', 'EXTERNAL')),
    required             boolean     not null,
    result               jsonb       not null,
    inputs_hash          char(64)    not null,
    -- Hash of the computed result and issues: a submitted period is only revised when this changes.
    result_hash          char(64)    not null,
    issues               jsonb       not null default '[]',
    provisional_inputs   jsonb       not null default '[]',
    deadline             date,
    payable_huf          numeric,
    -- Each payment line's label is a text {key, params, english}.
    payments             jsonb       not null default '[]',
    -- The invoices this version was computed from, so its page can list the unverified ones.
    input_invoice_ids    jsonb       not null default '[]',
    -- Set when this version recomputes a period that was already submitted (önellenőrzés).
    revises_filing_id    uuid references filing (id),
    approved_at          timestamptz,
    approved_via         text,
    approved_by          text,
    submitted_at         timestamptz,
    submission_ref       text,
    -- The receipt (nyugta / igazolás) NAV gave for a filing submitted by hand, as a stored document.
    receipt_document_id  uuid references document (id),
    paid_at              timestamptz,
    paid_amount          numeric,
    created_at           timestamptz not null,
    updated_at           timestamptz not null,
    -- The ETag (D6); `version` is the return's version number. Every update increments it.
    row_version          integer     not null default 0,
    unique (kind, period_start, version)
);

-- A bank debit matched to one payment line of a filing (core NavPaymentMatcher), named by its tax
-- type. A filing is paid when every payment line has a match.
create table filing_payment_match (
    id                   uuid primary key,
    filing_id            uuid        not null references filing (id),
    tax_type             text        not null,
    bank_transaction_id  uuid        not null unique references bank_transaction (id),
    amount               numeric     not null,
    difference           numeric     not null,
    late                 boolean     not null,
    -- The matcher's reason, a text {key, params, english}.
    reason               jsonb       not null,
    matched_at           timestamptz not null,
    created_at           timestamptz not null,
    updated_at           timestamptz not null,
    constraint filing_payment_match_line unique (filing_id, tax_type)
);

-- What the accountant filed for a period before the app took over (EXTERNAL), to compare with the
-- app's shadow calculation. One row per return and period, kept across the shadow's versions.
create table filing_accountant_figures (
    -- Deterministic from (kind, period_start).
    id              uuid primary key,
    kind            text        not null,
    period_start    date        not null,
    period_end      date        not null,
    -- Figure key → amount as a decimal string, e.g. {"84.tax": "12"} for VAT (thousand forints),
    -- {"TB": "51480"} for 2658 (forints). See ReturnFigures.
    figures         jsonb       not null default '{}',
    verification    text        not null check (verification in ('AI_UNVERIFIED', 'OWNER_ENTERED')),
    document_id     uuid references document (id),
    submission_ref  text,
    -- Claude's last reading of the attached document: what it found and its problems.
    reading         jsonb,
    recorded_by     text        not null,
    recorded_at     timestamptz not null,
    created_at      timestamptz not null,
    updated_at      timestamptz not null,
    -- The ETag (D6): how many times the figures were written. A period with no row is at 0, so its
    -- first write inserts 1 and a page that saw "nothing recorded" cannot overwrite a recording.
    version         integer     not null,
    unique (kind, period_start)
);

-- The HIPA advance the owner paid for a year (Htv. 39/A. § (9)), in forints.
create table hipa_advance_paid (
    id         uuid primary key,
    year       int         not null unique,
    amount_huf numeric     not null,
    created_at timestamptz not null,
    updated_at timestamptz not null,
    -- The ETag (D6): how many times the year's advance was written; a year with no row is at 0.
    version    integer     not null
);

-- The second Telegram step for approving a filing that rests on provisional inputs.
create table telegram_confirmation (
    id          uuid primary key,
    token       text        not null unique,
    filing_id   uuid        not null references filing (id),
    expires_at  timestamptz not null,
    used_at     timestamptz,
    created_at  timestamptz not null,
    updated_at  timestamptz not null
);
