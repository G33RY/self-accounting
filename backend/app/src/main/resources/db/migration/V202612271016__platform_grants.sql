-- platform-web migrates its own tables before this app's Flyway runs (its initializer is ordered
-- first, and the codegen build runs the library schemas first too), so on a fresh database they
-- exist before the default privileges of V202612270900__roles.sql do. The same grants by hand: rows
-- of the idempotency keys, and a read-only history, enough to validate the schema at start.
grant select, insert, update, delete on idempotency_keys to app_rw;
grant select on platform_web_schema_history to app_rw;
