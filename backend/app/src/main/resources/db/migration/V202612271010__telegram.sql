-- The poller's getUpdates offset: one row.
create table telegram_state (
    id            uuid primary key,
    update_offset bigint,
    created_at    timestamptz not null,
    updated_at    timestamptz not null
);
