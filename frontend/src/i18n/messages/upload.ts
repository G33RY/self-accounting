import type { Catalog } from '../catalog'

/** The upload page, which is also the landing page of the phone's share sheet (/share). */
export const en = {
  title: 'Upload an invoice',
  dropTitle: 'Drop invoices here',
  dropHint: 'PDF, photo or NAV XML, up to 25 MB each.',
  results: 'Uploads',
  allFiles: 'All incoming files',
  inProgress: 'Upload in progress',
  failed: 'The upload failed.',
  unnamed: 'Unnamed file',
  summary: {
    stored: 'one new file saved | {count} new files saved',
    duplicate: 'one was already here | {count} were already here',
    rejected: 'one could not be uploaded | {count} could not be uploaded',
  },
  state: {
    waiting: 'Did not go through',
    uploading: 'Uploading…',
    stored: 'Saved, waiting to be read',
    duplicate: 'Already here',
    rejected: 'Cannot be uploaded',
  },
  share: {
    failed: 'The shared files did not arrive. Choose them here.',
    nothing: 'No shared files left to upload. Choose them here if needed.',
    unreadable: 'The shared files cannot be read: {error}',
  },
  tip: 'On a phone, share files to “{app}”; emailed invoices can simply be forwarded to the invoice address.',
}

export const hu: Catalog<typeof en> = {
  title: 'Számla feltöltése',
  dropTitle: 'Húzd ide a számlákat',
  dropHint: 'PDF, fotó vagy NAV-os XML, fájlonként max. 25 MB.',
  results: 'Feltöltések',
  allFiles: 'Összes beérkezett fájl',
  inProgress: 'Feltöltés folyamatban',
  failed: 'A feltöltés nem sikerült.',
  unnamed: 'Névtelen fájl',
  summary: {
    stored: '{count} új fájl elmentve',
    duplicate: '{count} már megvolt',
    rejected: '{count} nem tölthető fel',
  },
  state: {
    waiting: 'Nem ment át',
    uploading: 'Feltöltés…',
    stored: 'Elmentve, kiolvasásra vár',
    duplicate: 'Már megvolt',
    rejected: 'Nem tölthető fel',
  },
  share: {
    failed: 'A megosztott fájlok nem érkeztek meg. Válaszd ki őket itt.',
    nothing: 'Nincs több feltöltendő megosztott fájl. Ha kell, válaszd ki őket itt.',
    unreadable: 'A megosztott fájlok nem olvashatók: {error}',
  },
  tip: 'Telefonon oszd meg a fájlt az „{app}” appal; e-mailben kapott számlát elég a számla-címre továbbítani.',
}
