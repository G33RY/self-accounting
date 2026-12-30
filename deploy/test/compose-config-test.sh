#!/usr/bin/env bash
# Checks deploy/docker-compose.yml as compose resolves it: BANK_ACCOUNTS_FILE reaches the app and the
# migrate run, and both mount the config directory the file is in (the migrate run checks the bank
# account list before a release switches). Needs only the docker CLI; nothing is started.
#   deploy/test/compose-config-test.sh
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
compose_file="$(dirname "$here")/docker-compose.yml"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

fail() {
	echo "FAIL: $*" >&2
	exit 1
}

# Invented values: only their presence matters to compose.
cat >"$work/accounting.env" <<'EOF'
DB_ADMIN_PASSWORD='test-admin'
DB_OWNER_PASSWORD='test-owner'
DB_APP_PASSWORD='test-app'
ACCESS_TEAM_DOMAIN='example.cloudflareaccess.com'
ACCESS_AUD='0000000000000000000000000000000000000000000000000000000000000000'
ACCESS_SERVICE_CLIENT_ID='example.access'
APP_PUBLIC_URL='https://accounting.example.com'
APP_CURSOR_KEY='dGVzdA=='
BANK_ACCOUNTS_FILE='/config/bank-accounts.json'
EOF

config=$(APP_IMAGE_TAG=test APP_CONFIG_DIR="$work/config" docker compose --file "$compose_file" --env-file "$work/accounting.env" \
	--profile migrate config --format json)

for service in app migrate; do
	value=$(jq -r --arg s "$service" '.services[$s].environment.BANK_ACCOUNTS_FILE // "(missing)"' <<<"$config")
	[[ $value == /config/bank-accounts.json ]] || fail "$service: BANK_ACCOUNTS_FILE is $value"
	mount=$(jq -c --arg s "$service" '[.services[$s].volumes[] | select(.target == "/config") | {source, read_only}]' <<<"$config")
	[[ $mount == "[{\"source\":\"$work/config\",\"read_only\":true}]" ]] || fail "$service: /config mount is $mount"
done
echo "PASS: app and migrate get BANK_ACCOUNTS_FILE and mount /config read-only"
