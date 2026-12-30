-- The running app logs in as app_rw, which reads and writes rows but cannot change the schema
-- (docs/spring-platform-adoption.md §3.3). app_owner runs these migrations, so every table it
-- creates from here on grants app_rw DML only. The Flyway history stays read-only for app_rw: enough
-- to validate the schema at start. deploy/db-init/10-roles.sh creates both roles.
grant usage on schema public to app_rw;
alter default privileges in schema public grant select, insert, update, delete on tables to app_rw;
grant select on flyway_schema_history to app_rw;
