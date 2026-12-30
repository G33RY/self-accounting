-- MNB's central bank base rate (jegybanki alapkamat) as last fetched: each rate from the day it takes
-- effect. The rule book's confirmed history stays the floor; these rows extend it (fx BaseRateService).
create table base_rate (
    effective_from date        primary key,
    -- A fraction: 0.0550 for 5.50%.
    rate           numeric     not null,
    fetched_at     timestamptz not null,
    created_at     timestamptz not null,
    updated_at     timestamptz not null
);

-- The day and time of the last fetch whose answer was used: the base rate is known up to that day. One row.
create table base_rate_check_state (
    id              uuid primary key,
    last_checked_on date,
    last_checked_at timestamptz,
    created_at      timestamptz not null,
    updated_at      timestamptz not null
);
