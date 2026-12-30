-- One attempt per invoice of the nav-invoice-remap job: invoices stored before NAV lines without line
-- VAT took their share of the per-rate summary VAT are read again from their stored NAV XML. A row
-- here, whatever its outcome, keeps the invoice out of every later batch, so repeat runs change nothing.
create table invoice_nav_remap (
    invoice_id   uuid primary key references invoice (id) on delete cascade,
    attempted_at timestamptz not null,
    -- REMAPPED: lines or NAV's values corrected; UNCHANGED: the XML gave the same lines;
    -- XML_MISSING: the stored XML is gone; FAILED: the XML could not be read or matched (last_error).
    outcome      text        not null check (outcome in ('REMAPPED', 'UNCHANGED', 'XML_MISSING', 'FAILED')),
    last_error   text
);
