-- The VAT asset register (tárgyi eszköz, Áfa tv. 259. § 21.) and rows 35, 75 and 77 of the 2665 (Áfa tv. 135–136. §).
-- An asset is made of purchase lines (invoice_vat_line.asset_id); a sale line names the asset it sells
-- (sold_asset_id). A goods purchase line the owner says is no asset carries not_asset. The owner answers each
-- question the app asks: on leaving the VAT scheme (keyed by the first day of the exemption) or on selling an
-- asset (keyed by the asset and the sale invoice). The app never computes the amount.
create table asset (
    id          uuid primary key,
    name        text        not null check (length(name) between 1 and 200),
    kind        text        not null check (kind in ('ASSET', 'PROPERTY')),
    in_use_from date        not null check (extract(day from in_use_from) = 1),
    disposed_on date,
    version     integer     not null,
    created_at  timestamptz not null,
    updated_at  timestamptz not null
);

alter table invoice_vat_line
    add column asset_id      uuid references asset (id) on delete restrict,
    add column sold_asset_id uuid references asset (id) on delete restrict,
    add column not_asset     boolean not null default false,
    add constraint invoice_vat_line_one_asset_link check (asset_id is null or sold_asset_id is null),
    add constraint invoice_vat_line_not_asset_unlinked check (not not_asset or (asset_id is null and sold_asset_id is null));

create index invoice_vat_line_asset on invoice_vat_line (asset_id) where asset_id is not null;
create index invoice_vat_line_sold_asset on invoice_vat_line (sold_asset_id) where sold_asset_id is not null;

-- A link a NAV re-read could not carry to any of NAV's lines: the asset waits for the owner to link it again.
create table asset_lost_link (
    asset_id    uuid        not null references asset (id) on delete cascade,
    invoice_id  uuid        not null references invoice (id) on delete cascade,
    direction   text        not null check (direction in ('PURCHASE', 'SALE')),
    recorded_at timestamptz not null,
    primary key (asset_id, invoice_id, direction)
);

create table capital_asset_adjustment_answer (
    id               uuid primary key,
    scheme_exit_date date unique,
    asset_id         uuid references asset (id) on delete restrict,
    sale_invoice_id  uuid references invoice (id) on delete cascade,
    -- What the question showed when it was answered: a different question asks again.
    question_hash    text        not null,
    adjustment       text        not null check (adjustment in ('NONE', 'PAYABLE', 'EXTRA_DEDUCTION')),
    base_huf         numeric check (base_huf > 0),
    tax_huf          numeric check (tax_huf > 0),
    version          integer     not null,
    created_at       timestamptz not null,
    updated_at       timestamptz not null,
    unique (asset_id, sale_invoice_id),
    check ((scheme_exit_date is null) <> (asset_id is null)),
    check ((asset_id is null) = (sale_invoice_id is null)),
    check ((adjustment = 'PAYABLE') = (base_huf is not null)),
    check ((adjustment = 'NONE') = (tax_huf is null))
);
