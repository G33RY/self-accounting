-- Money the owner received in cash for a sales invoice. Átalány revenue is what was received
-- ("befolyt", Szja tv. 9. § (2) a)), so it counts on its day as a bank credit paying the invoice does.
-- In the invoice's currency; removing a payment deletes the row (the audit log keeps both actions).
create table invoice_cash_payment (
    id          uuid        primary key,
    invoice_id  uuid        not null references invoice (id) on delete cascade,
    paid_on     date        not null,
    amount      numeric     not null check (amount > 0),
    currency    char(3)     not null,
    recorded_by text        not null,
    created_at  timestamptz not null
);
create index invoice_cash_payment_invoice_idx on invoice_cash_payment (invoice_id);
