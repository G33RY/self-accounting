#!/bin/sh
# Runs a command next to a throwaway Postgres for the build's jOOQ codegen, then stops it:
# deploy/Dockerfile wraps the backend build in it, because BuildKit cannot attach a database service
# to a build (docs/spring-platform-adoption.md §8, option A). It matches the compose `codegen`
# service the build uses on a workstation: port 5433, database, user and password `codegen`, and
# production's roles from db-init/10-roles.sh. The data lives in $CODEGEN_PGDATA (a tmpfs mount).
#   CODEGEN_PGDATA=/codegen-db deploy/with-codegen-db.sh ./gradlew :app:bootJar
set -eu
data=${CODEGEN_PGDATA:?CODEGEN_PGDATA is not set}
bin=$(find /usr/lib/postgresql -mindepth 2 -maxdepth 2 -name bin | sort | tail -n 1)
roles=$(dirname "$0")/db-init/10-roles.sh

as_postgres() { runuser --user postgres -- "$@"; }
install -d -o postgres -g postgres -m 0700 "$data"
as_postgres "$bin/initdb" --pgdata="$data/cluster" --username=codegen --auth=trust --no-sync >/dev/null
as_postgres "$bin/pg_ctl" --pgdata="$data/cluster" --wait --silent \
	--options="-c port=5433 -c listen_addresses=localhost -c unix_socket_directories=$data -c fsync=off" start
trap 'as_postgres "$bin/pg_ctl" --pgdata="$data/cluster" --mode=fast --wait --silent stop' EXIT

export PGHOST="$data" PGPORT=5433
psql --no-psqlrc --quiet --username=codegen --dbname=postgres --command='create database codegen'
POSTGRES_USER=codegen POSTGRES_DB=codegen DB_OWNER_PASSWORD=codegen DB_APP_PASSWORD=codegen sh "$roles"
unset PGHOST PGPORT
"$@"
