-- The owner's own adószám as entered on the Settings page (12345678-1-42). NAV_TAX_NUMBER on the
-- server wins over it; with neither, invoices wait for it (OWN_TAX_NUMBER_NOT_SET).
alter table settings add column own_tax_number text;
