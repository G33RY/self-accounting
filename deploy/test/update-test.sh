#!/usr/bin/env bash
# End-to-end test of deploy/update.sh against the real compose file and app image.
# A container stands in for the server: it has the accounting user, /opt/accounting laid out as
# provision-server.sh and ship.sh leave it, and the host's Docker socket. Everything runs
# under a unique compose project name and is removed on exit.
#   deploy/test/update-test.sh <app image>      e.g. accounting-app:<sha> built by ship.sh's command
#   deploy/test/update-test.sh --jar <app.jar>  the image's runtime stage around a jar already built
#                                               (backend's `./gradlew build` runs it this way)
# Takes several minutes: the app starts six times (under emulation on an arm64 machine).
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
deploy_dir=$(dirname "$here")
run_id="updtest-$(date +%s)-$$"
project="accounting-$run_id"
host="accounting-host-$run_id"
host_image="accounting-host:$run_id"
tag_a="$run_id-a"
tag_b="$run_id-b"
tag_broken="$run_id-broken"
tag_unstartable="$run_id-unstartable"

usage="usage: $0 <app image, e.g. accounting-app:abc123> | --jar <path of app.jar>"
jar_image=""
# The image ship.sh builds is amd64; an image made here from a jar is for this machine, so the app
# does not start under emulation (which outlasts the health wait on an arm64 machine).
app_platform=linux/amd64
case ${1:?$usage} in
--jar)
	jar=${2:?$usage}
	[[ -f $jar ]] || {
		echo "FAIL: no jar at $jar" >&2
		exit 1
	}
	jar_image="accounting-app:$run_id-jar"
	app_platform=$(docker version --format '{{.Server.Os}}/{{.Server.Arch}}')
	source_image=$jar_image
	;;
*) source_image=$1 ;;
esac

# A free loopback port for the app, so this run does not depend on 8090 being free on this machine.
free_port() {
	local port
	for _ in {1..50}; do
		port=$((20000 + RANDOM % 20000))
		if ! (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
			echo "$port"
			return 0
		fi
	done
	echo "FAIL: found no free port" >&2
	exit 1
}
app_port=$(free_port)

# docker compose on the stand-in host, for inspection, restore and cleanup (the tag only satisfies
# the file). --interactive forwards stdin, which the restore pipes the dump through.
host_compose() {
	docker exec --interactive --env APP_IMAGE_TAG=inspect --env APP_HOST_PORT="$app_port" --env APP_PLATFORM="$app_platform" "$host" docker compose --project-name "$project" \
		--file /opt/accounting/docker-compose.yml --env-file /opt/accounting/accounting.env "$@"
}

cleanup() {
	host_compose down --volumes --remove-orphans --timeout 5 >/dev/null 2>&1 || true
	docker rm --force "$host" >/dev/null 2>&1 || true
	docker image rm "accounting-app:$tag_a" "accounting-app:$tag_b" "accounting-app:$tag_broken" \
		"accounting-app:$tag_unstartable" "$host_image" ${jar_image:+"$jar_image"} >/dev/null 2>&1 || true
}
trap cleanup EXIT

fail() {
	echo "FAIL: $*" >&2
	exit 1
}

# Runs update.sh on the stand-in host as the accounting user, from a directory that user cannot
# read, as ship.sh does: its ssh session starts in the login user's home.
update() {
	docker exec --user accounting --workdir /root --env COMPOSE_PROJECT_NAME="$project" --env HEALTH_WAIT_SECONDS=240 \
		--env APP_HOST_PORT="$app_port" --env APP_PLATFORM="$app_platform" \
		"$host" /opt/accounting/update.sh "$@"
}
state() {
	docker exec "$host" cat "/opt/accounting/state/$1" 2>/dev/null || true
}
running_image() {
	docker inspect --format '{{.Config.Image}}' "$(host_compose ps --quiet app)"
}

echo "== preparing images"
if [[ -n $jar_image ]]; then
	# The Dockerfile's runtime stage, with the jar standing in for its backend stage's output (/app.jar)
	# and the placeholder frontend: what update.sh is tested on is how the image starts, not its build.
	docker buildx build --quiet --platform "$app_platform" --file "$deploy_dir/Dockerfile" --target runtime \
		--build-context backend="$(cd "$(dirname "$jar")" && pwd)" --build-arg FRONTEND=none \
		--tag "$jar_image" --load "$(dirname "$deploy_dir")" >/dev/null
fi
docker tag "$source_image" "accounting-app:$tag_a"
docker tag "$source_image" "accounting-app:$tag_b"
# A release that cannot even start: no java in it.
docker pull --quiet alpine:3.25 >/dev/null
docker tag alpine:3.25 "accounting-app:$tag_broken"
# A release whose migrate run succeeds but whose app never starts.
docker build --quiet --tag "accounting-app:$tag_unstartable" - >/dev/null <<'DOCKERFILE'
FROM alpine:3.25
ENTRYPOINT ["sh", "-c", "case \"$*\" in *--app.migrate-only=true*) exit 0 ;; *) exit 1 ;; esac", "release"]
DOCKERFILE
socket_gid=$(docker run --rm --volume /var/run/docker.sock:/docker.sock alpine:3.25 stat -c %g /docker.sock)
docker build --quiet --tag "$host_image" - >/dev/null <<EOF
FROM docker:29-cli
RUN apk add --no-cache bash coreutils curl findutils gzip \\
 && (getent group $socket_gid >/dev/null || addgroup -g $socket_gid dockersock) \\
 && adduser -D -H -h /opt/accounting -s /bin/bash accounting \\
 && addgroup accounting "\$(getent group $socket_gid | cut -d: -f1)" \\
 && install -d -m 0750 -o accounting -g accounting /opt/accounting /opt/accounting/state \\
 && install -d -m 0700 -o accounting -g accounting /opt/accounting/dumps
EOF

echo "== starting the stand-in host"
# Host networking: like the server, the stand-in reaches the app on its published loopback port.
docker run --detach --name "$host" --network host --volume /var/run/docker.sock:/var/run/docker.sock \
	--entrypoint sleep "$host_image" infinity >/dev/null
docker cp "$deploy_dir/docker-compose.yml" "$host:/opt/accounting/docker-compose.yml"
docker cp "$deploy_dir/update.sh" "$host:/opt/accounting/update.sh"
# The host's Docker daemon mounts db-init/, so it comes from this checkout, not the stand-in.
{
	# NAV, the owner's tax ids, decisions and bank account files, switchover date and previous cursor key stay
	# empty, as make-env.sh can leave them: the app validates their format. The cursor key must be
	# base64 of 32 random bytes, as make-env.sh makes it.
	sed -E -e "/^(NAV_|OWN|MANAGED_FROM|APP_PREVIOUS_CURSOR_KEY|BANK_ACCOUNTS_FILE)/!s/=''/='dummy'/" -e "s/^STORAGE_KIND=.*/STORAGE_KIND='local'/" \
		-e "s|^APP_CURSOR_KEY=.*|APP_CURSOR_KEY='$(head -c 32 /dev/urandom | base64)'|" "$deploy_dir/accounting.env.example"
	echo "DB_INIT_DIR='$deploy_dir/db-init'"
	# Any directory the host's daemon can see; the files under /config are unset, so nothing in it is read.
	echo "APP_CONFIG_DIR='$deploy_dir/db-init'"
} | docker exec --interactive "$host" sh -c 'cat >/opt/accounting/accounting.env'
docker exec "$host" sh -c 'chown -R accounting:accounting /opt/accounting && chmod 600 /opt/accounting/accounting.env'

echo "== refuses an image that is not loaded"
if update "$run_id-missing" >/dev/null 2>&1; then
	fail "update.sh accepted a tag that is not loaded"
fi

echo "== first deploy"
update "$tag_a" | tail -n 1
[[ $(state current-tag) == "$tag_a" && -z $(state previous-tag) ]] || fail "state after first deploy"
[[ $(docker exec "$host" sh -c 'ls /opt/accounting/dumps | wc -l') == 0 ]] || fail "first deploy should not dump"

echo "== the migrate service made the schema as app_owner; the app runs as app_rw"
[[ $(host_compose exec -T db psql -U postgres -d accounting -Atc "select tableowner from pg_tables where tablename = 'invoice'") == app_owner ]] ||
	fail "the schema is not owned by app_owner"
[[ $(host_compose exec -T db psql -U postgres -d accounting -Atc "select distinct usename from pg_stat_activity where datname = 'accounting' and usename like 'app_%'") == app_rw ]] ||
	fail "the running app is not logged in as app_rw only"

echo "== update to a new release dumps the database first"
update "$tag_b" | tail -n 1
[[ $(state current-tag) == "$tag_b" && $(state previous-tag) == "$tag_a" ]] || fail "state after update"
[[ $(running_image) == "accounting-app:$tag_b" ]] || fail "app is not running $tag_b"
dump=$(docker exec "$host" sh -c 'ls /opt/accounting/dumps')
[[ $dump == before-$tag_b-*.sql.gz ]] || fail "no dump before the update: '$dump'"
docker exec "$host" sh -c "gunzip -c /opt/accounting/dumps/$dump | grep -q 'flyway_schema_history'" ||
	fail "the dump does not contain the schema"

echo "== the update-time dump restores into an empty database"
host_compose exec -T db createdb -U postgres restore_check
docker exec "$host" sh -c "gunzip -c /opt/accounting/dumps/$dump" |
	host_compose exec -T db psql -U postgres -d restore_check --quiet --set ON_ERROR_STOP=1 --single-transaction >/dev/null
migrations=$(host_compose exec -T db psql -U postgres -d restore_check -Atc 'select count(*) from flyway_schema_history')
[[ $migrations -ge 1 ]] || fail "restored database has no Flyway history"

echo "== rollback"
update --rollback | tail -n 1
[[ $(state current-tag) == "$tag_a" && $(state previous-tag) == "$tag_b" ]] || fail "state after rollback"
[[ $(running_image) == "accounting-app:$tag_a" ]] || fail "app is not running $tag_a after rollback"

echo "== reapply keeps the current release and takes no dump"
dumps_before=$(docker exec "$host" sh -c 'ls /opt/accounting/dumps | wc -l')
update --reapply | tail -n 1
[[ $(state current-tag) == "$tag_a" && $(state previous-tag) == "$tag_b" ]] || fail "state after reapply"
[[ $(docker exec "$host" sh -c 'ls /opt/accounting/dumps | wc -l') == "$dumps_before" ]] || fail "reapply took a dump"

echo "== a release whose migration run fails leaves the running one untouched"
if update "$tag_broken" >/dev/null 2>&1; then
	fail "update.sh reported success for a broken image"
fi
[[ $(state current-tag) == "$tag_a" ]] || fail "a failed update changed the recorded release"
[[ $(running_image) == "accounting-app:$tag_a" ]] || fail "app did not fall back to $tag_a"
health=$(docker inspect --format '{{.State.Health.Status}}' "$(host_compose ps --quiet app)")
[[ $health == healthy ]] || fail "app is $health after the migration failure"

echo "== a release that migrates but cannot start falls back to the running one"
if update "$tag_unstartable" >/dev/null 2>&1; then
	fail "update.sh reported success for an image that cannot start"
fi
[[ $(state current-tag) == "$tag_a" ]] || fail "a failed start changed the recorded release"
[[ $(running_image) == "accounting-app:$tag_a" ]] || fail "app did not fall back to $tag_a"
health=$(docker inspect --format '{{.State.Health.Status}}' "$(host_compose ps --quiet app)")
[[ $health == healthy ]] || fail "app is $health after the fallback"

echo "PASS: update, dump, migrate, rollback and automatic fallback work"
