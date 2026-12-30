-- ev-konyveles schema baseline, one migration per module (docs/spring-platform-adoption.md §3.1).
-- Every row has a uuid key the app assigns: a UUIDv7 in creation order (rows are read back "order by
-- id" in that order), or, where nothing depends on that order, a deterministic id of the row's natural
-- key. Natural keys from outside (invoice and bank dedupe keys) stay unique, so a re-import adds no
-- row. The app writes created_at / updated_at from its clock, never default now(), so tests
-- control them. Money is numeric at full precision; enum-like columns are text with CHECK
-- constraints so a new value is a deliberate migration.

-- Append-only record of approvals, submissions, profile changes, imports and other decisions.
create table audit_log (
    id            uuid primary key,
    actor         text        not null,
    action        text        not null,
    subject_type  text,
    subject_id    uuid,
    details       jsonb       not null default '{}',
    created_at    timestamptz not null,
    updated_at    timestamptz not null
);
