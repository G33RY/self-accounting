-- The version of seed/owner-decisions.json last loaded into the supplier and bank memory. One row.
create table owner_decisions_seed_state (
    id          uuid primary key,
    version     int,
    created_at  timestamptz not null,
    updated_at  timestamptz not null
);
