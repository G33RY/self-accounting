-- The partner a bank row is with: from its settled invoice, chosen by the owner, or by the one partner
-- that has the counterparty's name. A bank row never creates a partner by itself.
alter table bank_transaction
    add column partner_id          uuid references partner (id),
    add column partner_link        text check (partner_link in ('INVOICE', 'NAME', 'OWNER')),
    add column partner_linked_by   text,
    add column partner_linked_at   timestamptz,
    -- When the link was last worked out; null rows are what the partner backfill still has to do.
    add column partner_resolved_at timestamptz;

create index bank_transaction_partner_idx on bank_transaction (partner_id, booked_at desc, id desc);
create index bank_transaction_partner_unresolved_idx on bank_transaction (id) where partner_resolved_at is null;
