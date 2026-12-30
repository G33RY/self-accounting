-- Rows 35, 75 and 77 of the 2665 (Áfa tv. 135–136. §): the owner marks which purchase lines are capital assets
-- (with the month each was first put to use) and which sale lines sell one, and answers each question the app
-- asks: on leaving the VAT scheme (keyed by the first day of the exemption) or on selling a marked asset (keyed
-- by the sale line). The app never computes the amount.
alter table invoice_vat_line
    add column capital_asset             text check (capital_asset in ('ASSET', 'PROPERTY')),
    add column capital_asset_in_use_from date,
    add column sold_asset_invoice_id     uuid references invoice (id) on delete restrict,
    add constraint invoice_vat_line_capital_asset_in_use
        check ((capital_asset is null) = (capital_asset_in_use_from is null));

create table capital_asset_adjustment_answer (
    id               uuid primary key,
    scheme_exit_date date unique,
    sale_invoice_id  uuid references invoice (id) on delete cascade,
    sale_line_no     integer,
    adjustment       text        not null check (adjustment in ('NONE', 'PAYABLE', 'EXTRA_DEDUCTION')),
    base_huf         numeric check (base_huf > 0),
    tax_huf          numeric check (tax_huf > 0),
    version          integer     not null,
    created_at       timestamptz not null,
    updated_at       timestamptz not null,
    unique (sale_invoice_id, sale_line_no),
    check ((scheme_exit_date is null) <> (sale_invoice_id is null)),
    check ((sale_invoice_id is null) = (sale_line_no is null)),
    check ((adjustment = 'PAYABLE') = (base_huf is not null)),
    check ((adjustment = 'NONE') = (tax_huf is null))
);
