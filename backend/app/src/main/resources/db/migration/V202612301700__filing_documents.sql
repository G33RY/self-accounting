-- A tax return's documents (a by-hand receipt, the accountant's return, the XML the app sent to NAV
-- through eÁFA and NAV's receipt for it) get their own status. They were stored as LINKED, the
-- status of a document read into an invoice, so their page said "Linked to an invoice" and they
-- were listed among the incoming files. Only the documents the filing
-- tables point to are reclassified; every other document keeps its status.
alter table document drop constraint if exists document_status_check;
alter table document add constraint document_status_check
    check (status in ('RECEIVED', 'EXTRACTED', 'NEEDS_REVIEW', 'LINKED', 'IGNORED', 'EXTRACTION_FAILED', 'FILING'));

update document
set status = 'FILING', updated_at = now()
where status = 'LINKED'
  and (id in (select receipt_document_id from filing where receipt_document_id is not null)
    or id in (select document_id from filing_accountant_figures where document_id is not null)
    or id in (select xml_document_id from eafa_submission where xml_document_id is not null)
    or id in (select bevfeld_document_id from eafa_submission where bevfeld_document_id is not null));
