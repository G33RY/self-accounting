-- Obligations from core ObligationCalendar marked done, by Obligation.key. Filing-backed obligations
-- are done by their filing's state and are not stored here.
create table obligation_done (
    -- Deterministic from obligation_key.
    id              uuid primary key,
    obligation_key  text        not null unique,
    done_by         text        not null,
    reason          text        not null,
    done_at         timestamptz not null,
    created_at      timestamptz not null,
    updated_at      timestamptz not null
);
