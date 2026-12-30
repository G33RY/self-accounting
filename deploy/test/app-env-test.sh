#!/usr/bin/env bash
# Checks that every environment variable the app reads (${NAME} or ${NAME:default} in
# backend/app/src/main/resources/application.yaml) reaches the app container in
# deploy/docker-compose.yml, as compose resolves it. A setting missing there cannot be turned on from
# accounting.env. A name whose app default is not empty must not resolve to empty when the env file
# leaves it out, since an empty variable replaces the app's default. Needs only the docker CLI and
# jq; nothing is started.
#   deploy/test/app-env-test.sh
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
deploy_dir=$(dirname "$here")
compose_file="$deploy_dir/docker-compose.yml"
app_config="$(dirname "$deploy_dir")/backend/app/src/main/resources/application.yaml"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# Names the compose file deliberately leaves to the image, each with its reason.
declare -A set_by_image=(
	[SERVER_PORT]="deploy/Dockerfile fixes 8080; the published port and the health check rely on it"
	[APP_STATIC_DIR]="deploy/Dockerfile sets where it copies the built frontend inside the image"
)

# Only the required values, all invented: every optional setting stays unset, as on a fresh server.
cat >"$work/accounting.env" <<'EOF'
DB_ADMIN_PASSWORD='test-admin'
DB_OWNER_PASSWORD='test-owner'
DB_APP_PASSWORD='test-app'
ACCESS_TEAM_DOMAIN='example.cloudflareaccess.com'
ACCESS_AUD='0000000000000000000000000000000000000000000000000000000000000000'
ACCESS_SERVICE_CLIENT_ID='example.access'
APP_PUBLIC_URL='https://accounting.example.com'
APP_CURSOR_KEY='dGVzdA=='
EOF

app_environment=$(APP_IMAGE_TAG=test docker compose --file "$compose_file" --env-file "$work/accounting.env" \
	config --format json | jq '.services.app.environment')

# One line per reference: NAME, a tab, and the default (empty when there is none).
references=$(grep -oE '\$\{[A-Za-z_][A-Za-z0-9_]*(:[^}]*)?\}' "$app_config" |
	sed -E 's/^\$\{([A-Za-z0-9_]+)(:([^}]*))?\}$/\1\t\3/' | sort -u)
[[ -n $references ]] || {
	echo "FAIL: found no \${NAME} in $app_config" >&2
	exit 1
}

failures=()
while IFS=$'\t' read -r name default; do
	if [[ -n ${set_by_image[$name]:-} ]]; then
		echo "skip $name: ${set_by_image[$name]}"
		continue
	fi
	if ! jq -e --arg name "$name" 'has($name)' <<<"$app_environment" >/dev/null; then
		failures+=("$name is read by the app but not passed to the app service")
		continue
	fi
	value=$(jq -r --arg name "$name" '.[$name] // ""' <<<"$app_environment")
	if [[ -n $default && -z $value ]]; then
		failures+=("$name is passed empty, which replaces the app's default ($default)")
	fi
done <<<"$references"

if ((${#failures[@]} > 0)); then
	printf 'FAIL: %s\n' "${failures[@]}" >&2
	exit 1
fi
echo "PASS: the app service gets every setting application.yaml reads"
