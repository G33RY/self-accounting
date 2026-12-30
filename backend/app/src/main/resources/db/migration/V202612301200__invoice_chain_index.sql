-- A storno or modifying invoice names its original by number (NAV originalInvoiceNumber). Chains are
-- found by that number normalised as the dedupe key does it (upper case, no whitespace), within one
-- direction; InvoiceRepository.chainCandidates uses exactly these expressions.
create index invoice_original_number_idx
    on invoice (direction, upper(regexp_replace(original_invoice_number, '\s', '', 'g')))
    where original_invoice_number is not null;

create index invoice_number_normalised_idx
    on invoice (direction, upper(regexp_replace(invoice_number, '\s', '', 'g')))
    where invoice_number is not null;
