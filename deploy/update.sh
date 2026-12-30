#!/usr/bin/env bash
# Switches the running app on the server to an image that deploy/ship.sh already loaded. Nothing is
# built here. Run as the accounting user (ship.sh does this for you):
#   sudo -u accounting /opt/accounting/update.sh <tag>        start accounting-app:<tag>
#   sudo -u accounting /opt/accounting/update.sh --rollback   go back to the previous tag
#   sudo -u accounting /opt/accounting/update.sh --reapply    current tag again, after an env change
#   sudo -u accounting /opt/accounting/update.sh --status     show the current and previous tag
# Before switching, the database is dumped to /opt/accounting/dumps (the last 5 are kept), then the
# release's one-off `migrate` service applies its Flyway migrations as the schema owner; the app
# itself only validates the schema and refuses to start while a migration is missing. Migrations
# only go forward, so a rollback across a schema change needs that dump (docs/deploy.md, "Rollback").
set -euo pipefail

BASE=/opt/accounting
COMPOSE_FILE=$BASE/docker-compose.yml
ENV_FILE=$BASE/accounting.env
STATE=$BASE/state
DUMPS=$BASE/dumps
KEEP_DUMPS=5
HEALTH_WAIT_SECONDS=${HEALTH_WAIT_SECONDS:-300}

say() { printf '\n== %s\n' "$*"; }
die() {
	printf 'ERROR: %s\n' "$*" >&2
	exit 1
}

# docker-compose.yml requires APP_IMAGE_TAG for every command, not only `up`: use the tag being
# started when there is one, otherwise the current release (ps, logs and exec ignore it).
compose() {
	APP_IMAGE_TAG=${APP_IMAGE_TAG:-${current_tag:-none}} \
		docker compose --file "$COMPOSE_FILE" --env-file "$ENV_FILE" "$@"
}

[[ $(id -un) == accounting ]] || die "run as the accounting user: sudo -u accounting $0 $*"
# docker compose reads the current directory, and sudo keeps the caller's, which this user may not
# be able to read (ship.sh's ssh session starts in the login user's home).
cd "$BASE"
[[ $# -eq 1 ]] || die "usage: $0 <tag> | --rollback | --reapply | --status"
[[ -r $ENV_FILE ]] || die "$ENV_FILE is missing; create it with deploy/make-env.sh"
[[ -r $COMPOSE_FILE ]] || die "$COMPOSE_FILE is missing; deploy/ship.sh installs it"
command -v curl >/dev/null || die "curl is required (apt install curl)"

current_tag=$(cat "$STATE/current-tag" 2>/dev/null || true)
previous_tag=$(cat "$STATE/previous-tag" 2>/dev/null || true)

# The address the host's cloudflared forwards the app's hostname to (APP_HOST_PORT only for
# deploy/test/update-test.sh, as in docker-compose.yml).
APP_URL=http://127.0.0.1:${APP_HOST_PORT:-8090}/api/v1/health

# HTTP status of the app on the published loopback port, as cloudflared reaches it. The health
# status is public: 200 once the app is up and its checks pass, 503 while one fails.
host_port_status() {
	curl --silent --output /dev/null --max-time 5 --write-out '%{http_code}' "$APP_URL" || true
}

# Waits until the app container reports healthy and answers on the host's loopback port; fails on
# unhealthy or after the timeout.
wait_for_app() {
	local deadline=$((SECONDS + HEALTH_WAIT_SECONDS))
	local container status code
	while ((SECONDS < deadline)); do
		container=$(compose ps --quiet app)
		status=$(docker inspect --format '{{.State.Health.Status}}' "$container" 2>/dev/null || echo missing)
		case $status in
		healthy)
			code=$(host_port_status)
			if [[ $code == 200 ]]; then
				echo "healthy; $APP_URL answers $code"
				return 0
			fi
			;;
		unhealthy) return 1 ;;
		esac
		sleep 5
	done
	echo "gave up after ${HEALTH_WAIT_SECONDS}s (container: ${status:-missing}, $APP_URL: ${code:-not tried})"
	return 1
}

start_tag() {
	APP_IMAGE_TAG=$1 compose up --detach --remove-orphans
}

# Applies the release's migrations and upserts its configured rows, as app_owner; starts the
# database if it is not running yet. A migration that fails is rolled back by Postgres.
migrate_to() {
	APP_IMAGE_TAG=$1 compose run --rm migrate
}

dump_database() {
	if ! compose ps --services --status running | grep -qx db; then
		echo "database not running yet (first deploy); no dump"
		return 0
	fi
	install -d -m 0700 "$DUMPS"
	local file
	file="$DUMPS/before-$1-$(date -u +%Y%m%dT%H%M%SZ).sql.gz"
	# shellcheck disable=SC2016 # expanded by the shell inside the db container
	compose exec -T db sh -c 'pg_dump --username="$POSTGRES_USER" --dbname="$POSTGRES_DB"' | gzip >"$file.partial"
	mv "$file.partial" "$file"
	chmod 0600 "$file"
	echo "dumped to $file ($(du -h "$file" | cut -f1))"
	# Keep the newest KEEP_DUMPS dumps.
	find "$DUMPS" -maxdepth 1 -name 'before-*.sql.gz' -printf '%T@ %p\n' | sort -rn |
		tail -n +$((KEEP_DUMPS + 1)) | cut -d' ' -f2- | xargs -r rm -f --
}

case $1 in
--status)
	echo "current:  ${current_tag:-none}"
	echo "previous: ${previous_tag:-none}"
	compose ps
	exit 0
	;;
--rollback)
	[[ -n $previous_tag ]] || die "no previous release recorded"
	target=$previous_tag
	;;
--reapply)
	[[ -n $current_tag ]] || die "no current release recorded"
	target=$current_tag
	;;
*)
	target=$1
	;;
esac

[[ $target =~ ^[A-Za-z0-9_.-]+$ ]] || die "not a valid image tag: $target"
docker image inspect "accounting-app:$target" >/dev/null 2>&1 ||
	die "image accounting-app:$target is not loaded on this host; run deploy/ship.sh on your machine"
install -d -m 0750 "$STATE"

if [[ $target == "$current_tag" ]]; then
	say "accounting-app:$target is already the current release; recreating changed services only"
else
	say "Database dump before switching ${current_tag:-none} → $target"
	dump_database "$target" || die "database dump failed; not switching"
fi

say "Migrating the database with accounting-app:$target"
migrate_to "$target" || die "migration failed; ${current_tag:-nothing} keeps running unchanged"

say "Starting accounting-app:$target, then waiting up to ${HEALTH_WAIT_SECONDS}s for it to become healthy"
if start_tag "$target" && wait_for_app; then
	if [[ $target != "$current_tag" ]]; then
		[[ -n $current_tag ]] && echo "$current_tag" >"$STATE/previous-tag"
		echo "$target" >"$STATE/current-tag"
	fi
	compose ps
	say "accounting-app:$target is live"
	exit 0
fi

echo "accounting-app:$target did not become healthy. Last log lines:"
compose logs --tail 80 app || true
if [[ -n $current_tag && $current_tag != "$target" ]]; then
	say "Restarting the previous release $current_tag"
	if start_tag "$current_tag" && wait_for_app; then
		echo "previous release is healthy again"
	else
		echo "previous release is NOT healthy either"
	fi
	echo "If $target ran a Flyway migration that $current_tag cannot use, restore the dump taken"
	echo "above (docs/deploy.md, 'Rollback')."
fi
exit 1
