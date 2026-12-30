/**
 * The If-Match header of a conditional write (D6): the version the change is based on, as the
 * ETag the server sent with it. Every resource the owner edits carries its `version` (a filing its
 * `rowVersion`), so a list row can be written without reading it again.
 */
export function ifMatch(version: number | string): { 'If-Match': string } {
  return { 'If-Match': `"${version}"` }
}

/** The server refused a write because the data changed since the page read it: reload, then apply again. */
export const VERSION_MISMATCH = 'web.etag.version_mismatch'
