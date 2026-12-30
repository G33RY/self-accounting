-- The partner an invoice is with, and printed party data the app dropped until now. The printed
-- supplier_* / customer_* columns stay the record of the paper: a partner's data never rewrites them.
alter table invoice
    add column partner_id          uuid references partner (id),
    -- How the link was made: by a printed identifier, by the name alone, or chosen by the owner.
    add column partner_link        text check (partner_link in ('IDENTIFIER', 'NAME', 'OWNER')),
    add column partner_linked_by   text,
    add column partner_linked_at   timestamptz,
    -- When the link was last worked out; null rows are what the partner backfill still has to do.
    add column partner_resolved_at timestamptz,
    add column supplier_address    jsonb,
    add column customer_address    jsonb,
    add column supplier_bank_account text,
    -- NAV groupMemberTaxNumber: the member's own adószám when the tax number is its VAT group's.
    add column supplier_group_member_tax_number text,
    add column customer_group_member_tax_number text;

create index invoice_partner_idx on invoice (partner_id, issue_date desc nulls last, id desc);
create index invoice_partner_unresolved_idx on invoice (id) where partner_resolved_at is null;
