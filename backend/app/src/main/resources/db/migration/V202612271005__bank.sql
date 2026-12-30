create table bank_account (
    id          uuid primary key,
    code        text        not null unique,
    bank        text        not null,
    name        text        not null,
    currency    char(3)     not null,
    iban        text,
    created_at  timestamptz not null,
    updated_at  timestamptz not null
);

create table bank_import (
    id               uuid primary key,
    bank_account_id  uuid        not null references bank_account (id),
    file_name        text,
    sha256           char(64)    not null,
    document_key     text,
    status           text        not null check (status in ('IMPORTED', 'BLOCKED')),
    rows_new         integer     not null default 0,
    rows_duplicate   integer     not null default 0,
    skipped          jsonb       not null default '[]',
    issues           jsonb       not null default '[]',
    first_booked_at  timestamp,
    last_booked_at   timestamp,
    imported_by      text        not null,
    imported_at      timestamptz not null,
    created_at       timestamptz not null,
    updated_at       timestamptz not null
);

create table bank_transaction (
    id                      uuid primary key,
    bank_account_id         uuid        not null references bank_account (id),
    bank_import_id          uuid        not null references bank_import (id),
    bank                    text        not null,
    product                 text        not null,
    type                    text        not null,
    started_at              timestamp   not null,
    booked_at               timestamp   not null,
    description             text        not null,
    counterparty            text,
    amount                  numeric     not null,
    fee                     numeric     not null,
    currency                char(3)     not null,
    balance                 numeric,
    dedupe_key              text        not null,
    category                text check (category in ('REVENUE', 'OWN_TRANSFER', 'TAX_PAYMENT', 'BUSINESS_EXPENSE', 'BANK_FEE', 'CASHBACK', 'PRIVATE', 'UNKNOWN')),
    tax_type                text check (tax_type in ('VAT', 'SZJA', 'TB', 'SZOCHO', 'HIPA')),
    invoice_id              uuid references invoice (id),
    classification_status   text        not null check (classification_status in ('UNCLASSIFIED', 'NEEDS_REVIEW', 'CLASSIFIED', 'CONFIRMED')),
    classification_reasons  jsonb       not null default '[]',
    note                    text,
    -- The owner's explanation of a revenue credit no invoice matches (e.g. an advance before the invoice).
    explained_net_huf       numeric,
    explanation             text,
    created_at              timestamptz not null,
    updated_at              timestamptz not null,
    -- The ETag (D6): every update increments it; a write sent with an older one is refused.
    version                 integer     not null default 0,
    -- core's fingerprint: importing an overlapping statement again adds no row.
    unique (bank_account_id, dedupe_key)
);
-- The list's order and its keyset (D5, §4.5).
create index bank_transaction_booked_idx on bank_transaction (booked_at desc, id desc);
