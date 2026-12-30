create table profile_version (
    id          uuid primary key,
    version     integer     not null unique,
    profile     jsonb       not null,
    reason      text        not null,
    created_by  text        not null,
    created_at  timestamptz not null,
    updated_at  timestamptz not null
);
