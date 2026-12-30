/** Row ids are UUIDs (UUIDv7 for new rows, so they sort in creation order as text). */
export const ID_PATTERN = '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}'

const ID = new RegExp(`^${ID_PATTERN}$`)

/** True for a well-formed id; ids from a URL or a message param are checked before use. */
export function isId(value: unknown): value is string {
  return typeof value === 'string' && ID.test(value)
}
