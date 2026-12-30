-- What an invoice bills, which decides the supply date of a foreign supplier's invoice
-- (Áfa tv. 55–59. §, core SupplyDates): a one-off supply, a period (58. §) or a prepayment (59. §).
-- Null while nobody read or set it.
alter table invoice
    add column billing_kind         text check (billing_kind in ('ONE_OFF', 'PERIODIC', 'PREPAYMENT')),
    -- The period a periodic invoice bills, both days included.
    add column billing_period_start date,
    add column billing_period_end   date,
    -- The day the invoice was paid, as printed on it or set by the owner.
    add column paid_date            date;
