-- The NAV Online Számla sync: how far it got and when it last finished. One row.
create table nav_sync_state (
    id           uuid primary key,
    synced_until date,
    last_sync_at timestamptz,
    created_at   timestamptz not null,
    updated_at   timestamptz not null
);
