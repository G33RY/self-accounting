-- The owner's settings (GET, PUT /api/settings): one row.
create table settings (
    id                            uuid primary key,
    owner_language                text check (owner_language in ('en', 'hu')),
    -- The first day of the first period the app files; earlier periods are the accountant's.
    managed_from                  date,
    -- Row 86 of the accountant's last VAT return before managed_from, in forints (whole thousands).
    opening_vat_carry_forward_huf numeric,
    created_at                    timestamptz not null,
    updated_at                    timestamptz not null,
    -- The ETag (D6): every update increments it; a write sent with an older one is refused.
    version                       integer     not null default 0
);
