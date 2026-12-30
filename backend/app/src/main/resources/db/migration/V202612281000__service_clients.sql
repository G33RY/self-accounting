-- The machine callers platform-security knows (docs/spring-platform-adoption.md §4.2, D2): a
-- Cloudflare Access service token's client id (its `common_name` claim) and the roles it holds. The
-- deploy's migrate run upserts the one configured client (ACCESS_SERVICE_CLIENT_ID); the serving app
-- only reads them.
create table service_clients (
    client_id   text primary key,
    description text    not null,
    enabled     boolean not null default true
);

create table service_client_roles (
    client_id text not null references service_clients (client_id) on delete cascade,
    role_name text not null references roles (name),
    primary key (client_id, role_name)
);

revoke insert, update, delete on service_clients, service_client_roles from app_rw;

-- platform-security migrates its tables before this app's Flyway runs (as platform-web does, see
-- V202612271016__platform_grants.sql), so the default privileges do not reach them: the serving app
-- reads the roles and validates the history.
grant select on roles, role_permissions, user_roles to app_rw;
grant select on platform_security_schema_history to app_rw;
