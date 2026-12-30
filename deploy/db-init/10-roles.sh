#!/bin/sh
# Creates the app's two database roles when the data volume is first created: the Postgres image
# runs /docker-entrypoint-initdb.d once, as POSTGRES_USER, in POSTGRES_DB. Production
# (deploy/docker-compose.yml), the local databases (backend/compose.yaml) and the integration tests
# (IntegrationTest) all use this script (docs/spring-platform-adoption.md §3.3).
#   app_owner  owns the database and its schema, and runs the migrations;
#   app_rw     the running app's login: rows only, granted by the first migration.
set -eu
: "${DB_OWNER_PASSWORD:?DB_OWNER_PASSWORD is not set}"
: "${DB_APP_PASSWORD:?DB_APP_PASSWORD is not set}"
psql --no-psqlrc --set ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
	--set owner_password="$DB_OWNER_PASSWORD" --set app_password="$DB_APP_PASSWORD" --set db="$POSTGRES_DB" <<'SQL'
create role app_owner login password :'owner_password';
create role app_rw login password :'app_password';
alter database :"db" owner to app_owner;
alter schema public owner to app_owner;
SQL
