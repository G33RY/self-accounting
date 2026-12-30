-- How often an account's statement is due: the monthly upload (Revolut) or the quarterly export (BinX).
alter table bank_account
    add column statements text not null default 'MONTHLY' check (statements in ('MONTHLY', 'QUARTERLY'));

-- What a bank prints beyond the Revolut columns (BinX): the other party's account and the bank's own id
-- of the movement. Null for Revolut, whose export has neither.
alter table bank_transaction
    add column counterparty_account text,
    add column bank_reference       text;

-- The days an export says it covers (BinX names them in its header); null when the file does not say (Revolut).
alter table bank_import
    add column period_start date,
    add column period_end   date,
    add constraint bank_import_period_check check ((period_start is null) = (period_end is null) and period_start <= period_end);
