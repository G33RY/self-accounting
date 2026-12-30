-- The partner module (backend/app/README.md, Partners): the legal or natural persons the owner deals
-- with, every identity each is known by, the owner's decisions about them, the addresses they were
-- seen with, and the owner's "keep separate" answers.

create table partner (
    id               uuid primary key,
    display_name     text        not null,
    -- core NameKey of display_name: the list's order and search.
    name_key         text        not null,
    name_source      text        not null check (name_source in ('NAV_TAXPAYER', 'NAV', 'CLAUDE', 'OWNER', 'SEED', 'BANK')),
    name_as_of       date,
    kind             text        not null default 'BUSINESS'
                     check (kind in ('BUSINESS', 'PRIVATE_PERSON', 'OWN_ACCOUNT', 'UNKNOWN')),
    country          char(2),
    -- The current address ({countryCode, postalCode, city, street}); every reading is in partner_address.
    address          jsonb,
    address_source   text check (address_source in ('NAV_TAXPAYER', 'NAV', 'CLAUDE', 'OWNER', 'SEED', 'BANK')),
    address_as_of    date,
    note             text,
    -- Created from a Claude reading nobody confirmed: removed again once nothing refers to it.
    provisional      boolean     not null default false,
    -- A merged partner stays as a tombstone so old links and addresses still resolve.
    merged_into      uuid references partner (id),
    merged_at        timestamptz,
    merged_by        text,
    -- The NAV taxpayer lookup of a Hungarian tax number, a retried work item (attempts, next_attempt_at, last_error).
    taxpayer_lookup  text check (taxpayer_lookup in ('PENDING', 'FOUND', 'INVALID', 'GAVE_UP')),
    taxpayer_checked_at timestamptz,
    attempts         integer     not null default 0,
    next_attempt_at  timestamptz,
    last_error       text,
    created_at       timestamptz not null,
    updated_at       timestamptz not null,
    -- The ETag: every change increments it.
    version          integer     not null default 0
);
create index partner_list_idx on partner (name_key, id) where merged_into is null;
create index partner_lookup_due_idx on partner (next_attempt_at) where next_attempt_at is not null;
-- One system partner for private customers NAV does not name (customerVatStatus PRIVATE_PERSON).
create unique index partner_private_person_uq on partner (kind) where kind = 'PRIVATE_PERSON' and merged_into is null;

-- Every identity a partner is known by, with when it was seen: the name history lives here too.
create table partner_identifier (
    id           uuid primary key,
    partner_id   uuid        not null references partner (id),
    kind         text        not null check (kind in ('HU_TAX', 'HU_VAT_GROUP', 'EU_VAT', 'FOREIGN_TAX', 'NAME')),
    -- As first seen, for display.
    value        text        not null,
    -- core PartnerIdentity's normal form.
    normalised   text        not null,
    origin       text        not null check (origin in ('NAV_TAXPAYER', 'NAV', 'CLAUDE', 'OWNER', 'SEED', 'BANK')),
    first_seen   date,
    last_seen    date,
    created_at   timestamptz not null,
    updated_at   timestamptz not null,
    unique (partner_id, kind, normalised)
);
-- A strong identifier names exactly one partner; names and VAT group numbers are shared.
create unique index partner_identifier_strong_uq on partner_identifier (kind, normalised)
    where kind in ('HU_TAX', 'EU_VAT', 'FOREIGN_TAX');
create index partner_identifier_lookup_idx on partner_identifier (kind, normalised);

-- The owner's decisions about a partner, one row per decided field, each with who decided it.
create table partner_decision (
    id           uuid primary key,
    partner_id   uuid        not null references partner (id),
    field        text        not null check (field in (
                     'VAT_TREATMENT_INBOUND', 'VAT_TREATMENT_OUTBOUND', 'SUPPLY_KIND',
                     'DEDUCTIBLE_SHARE', 'BANK_CATEGORY', 'REVENUE_IN_FULL')),
    -- An enum name, a decimal, or 'true' / 'false'.
    value        text        not null,
    note         text,
    -- 'seed:owner-decisions v3', 'telegram:<chat>', the owner's e-mail.
    decided_by   text        not null,
    decided_at   timestamptz not null,
    created_at   timestamptz not null,
    updated_at   timestamptz not null,
    unique (partner_id, field)
);

-- Every address a partner was seen with (an invoice, the NAV taxpayer register, the owner).
create table partner_address (
    id           uuid primary key,
    partner_id   uuid        not null references partner (id),
    address      jsonb       not null,
    source       text        not null check (source in ('NAV_TAXPAYER', 'NAV', 'CLAUDE', 'OWNER', 'SEED', 'BANK')),
    as_of        date,
    created_at   timestamptz not null
);
create index partner_address_partner_idx on partner_address (partner_id, as_of desc nulls last);

-- "Keep separate": the owner said these two are different partners, so the question is not asked again.
create table partner_merge_refusal (
    partner_a    uuid        not null references partner (id),
    partner_b    uuid        not null references partner (id),
    refused_by   text        not null,
    refused_at   timestamptz not null,
    primary key (partner_a, partner_b),
    check (partner_a < partner_b)
);

-- When the old supplier_memory rows were turned into partners: they are converted once, never again.
create table partner_state (
    id                   uuid primary key,
    memory_converted_at  timestamptz,
    created_at           timestamptz not null,
    updated_at           timestamptz not null
);
