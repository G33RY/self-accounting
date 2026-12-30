-- The owner's decision that a supplier's invoices fall due on their issue date (they pay when it is
-- issued, e.g. a card charged on the invoice): core SupplyDates then takes the issue date as the due
-- date of an invoice that prints none (Áfa tv. 58. § (1a)). Only 'true' is stored; clearing deletes
-- the row. Additive: every value allowed before stays allowed.
alter table partner_decision
    drop constraint partner_decision_field_check,
    add constraint partner_decision_field_check check (field in (
        'VAT_TREATMENT_INBOUND', 'VAT_TREATMENT_OUTBOUND', 'SUPPLY_KIND',
        'DEDUCTIBLE_SHARE', 'BANK_CATEGORY', 'REVENUE_IN_FULL', 'DUE_ON_ISSUE'));
