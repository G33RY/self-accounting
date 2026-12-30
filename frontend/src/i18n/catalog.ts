/**
 * The shape every catalog follows. Each area file under `messages/` exports its English messages as
 * `en` and its Hungarian ones as `hu: Catalog<typeof en>`, so a key missing from either language, or
 * one only Hungarian has, fails the typecheck.
 */
export type Catalog<T> = { [K in keyof T]: T[K] extends string ? string : Catalog<T[K]> }

/** Every dotted path to a message: `common.retry`, `labels.filingState.DRAFT`. */
export type Leaves<T, Prefix extends string = ''> = {
  [K in keyof T & string]: T[K] extends string ? `${Prefix}${K}` : Leaves<T[K], `${Prefix}${K}.`>
}[keyof T & string]
