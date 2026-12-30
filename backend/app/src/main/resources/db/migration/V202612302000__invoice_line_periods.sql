-- Each line item's billed period as the document prints it (description, amount, first and last day),
-- read for period-billed invoices whose lines bill different periods (Áfa tv. 58. §). Empty for every
-- invoice read before, and for NAV and typed-in invoices, which carry no such reading.
alter table invoice add column line_periods jsonb not null default '[]';
