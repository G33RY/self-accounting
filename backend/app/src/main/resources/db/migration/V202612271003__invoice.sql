create table invoice (
    id                       uuid primary key,
    direction                text        not null check (direction in ('OUTBOUND', 'INBOUND')),
    source                   text        not null check (source in ('NAV', 'EMAIL', 'UPLOAD', 'MANUAL')),
    document_id              uuid references document (id),
    invoice_number           text,
    nav_invoice_number       text,
    supplier_name            text,
    supplier_tax_number      text,
    supplier_eu_vat_number   text,
    supplier_country         text,
    customer_name            text,
    customer_tax_number      text,
    customer_eu_vat_number   text,
    customer_country         text,
    issue_date               date,
    delivery_date            date,
    payment_due_date         date,
    currency                 char(3),
    net_amount               numeric,
    vat_amount               numeric,
    gross_amount             numeric,
    net_huf                  numeric,
    vat_huf                  numeric,
    gross_huf                numeric,
    fx_rate                  numeric,
    fx_rate_date             date,
    fx_rate_source           text,
    goods_or_services        text check (goods_or_services in ('GOODS', 'SERVICES', 'MIXED')),
    reverse_charge_text      text,
    status                   text        not null check (status in ('NEEDS_REVIEW', 'CONFIRMED', 'CANCELLED')),
    classification_status    text        not null check (classification_status in ('UNCLASSIFIED', 'NEEDS_REVIEW', 'CLASSIFIED', 'CONFIRMED')),
    -- Why the invoice is classified as it is: a list of texts, each {key, params, english}.
    classification_reasons   jsonb       not null default '[]',
    -- The Claude extraction as received.
    extraction               jsonb,
    -- Direction, issuer tax number (or name) and invoice number: the same invoice from NAV and
    -- from an e-mail attachment must end up as one row.
    dedupe_key               text unique,
    -- What NAV Online Számla reported, kept for audit: the transaction, the operation and the raw XML.
    nav_transaction_id       text,
    nav_operation            text check (nav_operation in ('CREATE', 'MODIFY', 'STORNO')),
    original_invoice_number  text,
    modification_index       integer,
    nav_xml_key              text,
    customer_vat_status      text check (customer_vat_status in ('DOMESTIC', 'OTHER', 'PRIVATE_PERSON')),
    periodic_settlement      boolean     not null default false,
    -- Blocking problems found while mapping the source (e.g. a NAV VAT marker the classifier cannot take).
    source_issues            jsonb       not null default '[]',
    -- The Claude extraction and the NAV data normalised to the invoice's fields; written once.
    claude_values            jsonb,
    nav_values               jsonb,
    -- Claude's confidence per field and the fields it could not read, by invoice field name.
    extraction_meta          jsonb,
    -- Field name -> CLAUDE | NAV | OWNER: who set the current value.
    field_sources            jsonb       not null default '{}',
    verification             text        not null default 'AI_UNVERIFIED' check (verification in ('AI_UNVERIFIED', 'NAV_VERIFIED', 'OWNER_VERIFIED', 'MANUAL')),
    verified_at              timestamptz,
    verified_by              text,
    created_at               timestamptz not null,
    updated_at               timestamptz not null,
    -- The ETag (D6): every update increments it; a write sent with an older one is refused.
    version                  integer     not null default 0
);
create index invoice_dates_idx on invoice (delivery_date, issue_date);
-- The order of the invoice list (docs/spring-platform-adoption.md §4.5).
create index invoice_list_idx on invoice (issue_date desc nulls last, id desc);
create index invoice_verification_idx on invoice (verification);

create table invoice_vat_line (
    id                       uuid primary key,
    invoice_id               uuid    not null references invoice (id) on delete cascade,
    line_no                  integer not null,
    description              text,
    vat_rate                 numeric,
    net_amount               numeric,
    vat_amount               numeric,
    gross_amount             numeric,
    net_huf                  numeric,
    vat_huf                  numeric,
    -- core VatTreatment name; null means not classified yet, which blocks the period.
    vat_treatment            text,
    deductible_share         numeric not null default 1,
    tax_point                date,
    vat_exemption_case       text,
    vat_out_of_scope_case    text,
    domestic_reverse_charge  boolean not null default false,
    supply_kind              text check (supply_kind in ('SERVICE', 'GOODS', 'UNKNOWN')),
    advance                  boolean not null default false,
    -- True when net_huf/vat_huf are printed on the invoice (NAV HUF amounts), not converted by the app.
    huf_printed              boolean not null default false,
    -- The rule (or owner decision) that set vat_treatment, shown to the owner: {key, params, english}.
    treatment_basis          jsonb,
    created_at               timestamptz not null,
    updated_at               timestamptz not null,
    unique (invoice_id, line_no)
);

-- A re-extraction's proposal, until the owner accepts it (in full or per field).
create table invoice_proposal (
    id           uuid primary key,
    invoice_id   uuid        not null references invoice (id) on delete cascade,
    hint         text,
    extraction   jsonb       not null,
    values       jsonb       not null,
    accepted_at  timestamptz,
    accepted_by  text,
    created_at   timestamptz not null,
    updated_at   timestamptz not null
);

-- The owner's decisions per partner (core SupplierDecision), under core PartnerKeys.
create table supplier_memory (
    id                uuid primary key,
    -- Normalised tax number, EU VAT number or counterparty name.
    partner_key       text    not null unique,
    partner_name      text,
    bank_category     text check (bank_category in ('REVENUE', 'OWN_TRANSFER', 'TAX_PAYMENT', 'BUSINESS_EXPENSE', 'BANK_FEE', 'CASHBACK', 'PRIVATE', 'UNKNOWN')),
    vat_treatment     text,
    supply_kind       text check (supply_kind in ('SERVICE', 'GOODS', 'UNKNOWN')),
    deductible_share  numeric check (deductible_share between 0 and 1),
    alias_of          text,
    note              text,
    -- A bank partner whose every credit is revenue in its full amount with no invoice (Revolut
    -- cashback): a forint credit is then explained by itself instead of waiting for the owner.
    revenue_in_full   boolean not null default false,
    decided_by        text        not null,
    decided_at        timestamptz not null,
    created_at        timestamptz not null,
    updated_at        timestamptz not null
);
