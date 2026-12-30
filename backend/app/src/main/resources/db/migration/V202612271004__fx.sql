create table fx_rate (
    -- Deterministic from (currency, rate_date, source).
    id          uuid primary key,
    currency    char(3)     not null,
    rate_date   date        not null,
    -- Forints per [unit] units of the currency, as MNB publishes it (e.g. JPY per 100).
    rate        numeric     not null,
    unit        integer     not null,
    source      text        not null,
    fetched_at  timestamptz not null,
    created_at  timestamptz not null,
    updated_at  timestamptz not null,
    unique (currency, rate_date, source)
);

-- When the MNB rates were last fetched (health): one row.
create table mnb_fetch_state (
    id            uuid primary key,
    last_fetch_at timestamptz,
    created_at    timestamptz not null,
    updated_at    timestamptz not null
);
