#!/usr/bin/env bash
# Test of deploy/make-env.sh and deploy/install-env.sh against a stand-in server: a container with the
# accounting user and /opt/accounting, reached through an `ssh` on PATH that runs the command in it.
# HOME is a temporary directory with invented settings and secrets, so nothing of yours is read.
#   deploy/test/install-env-test.sh            needs docker, jq and openssl; starts no app
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
deploy_dir=$(dirname "$here")
run_id="envtest-$(date +%s)-$$"
host="accounting-host-$run_id"
work=$(mktemp -d)

cleanup() {
	docker rm --force "$host" >/dev/null 2>&1 || true
	rm -rf "$work"
}
trap cleanup EXIT

fail() {
	echo "FAIL: $*" >&2
	exit 1
}
on_host() {
	docker exec "$host" bash -c "$1"
}

echo "== starting the stand-in server"
docker run --detach --name "$host" --entrypoint sleep ubuntu:26.04 infinity >/dev/null
on_host 'useradd --system --home-dir /opt/accounting accounting && install -d -m 0750 -o accounting -g accounting /opt/accounting &&
	printf "#!/bin/sh\nexec \"\$@\"\n" >/usr/local/bin/sudo && chmod 755 /usr/local/bin/sudo'

# ssh [-t] HOST COMMAND: COMMAND in the stand-in, as the remote login shell would run it.
mkdir -p "$work/bin"
cat >"$work/bin/ssh" <<EOF
#!/usr/bin/env bash
[[ \$1 == -t ]] && shift
shift
exec docker exec --interactive "$host" bash -c "\$*"
EOF
chmod 755 "$work/bin/ssh"

# Invented settings and secrets in a private HOME.
secrets="$work/home/.config/self-accounting"
mkdir -p "$secrets"
deploy_env() {
	cat >"$secrets/deploy.env" <<EOF
SSH_HOST=stand-in
APP_PUBLIC_URL=https://accounting.example.com
ACCESS_TEAM_DOMAIN=example.cloudflareaccess.com
ACCESS_AUD=0000000000000000000000000000000000000000000000000000000000000000
BANK_ACCOUNTS_SOURCE=$1
EAFA_BASE_URL=${2:-}
EOF
}
echo '{"client_id": "example-client.access"}' >"$secrets/cf-service-token.json"
echo '{"access_key_id": "example-r2-key-id", "secret_access_key": "example-r2-secret"}' >"$secrets/r2-app-token.json"
printf 'TELEGRAM_BOT_TOKEN=example-bot-token\nTELEGRAM_CHAT_ID=example-new-chat\n' >"$secrets/telegram.env"
printf 'ANTHROPIC_API_KEY=example-anthropic-key\n' >"$secrets/anthropic.env"
printf 'OWNER_TAX_ID=example-tax-id\nOWN_EU_VAT_NUMBER=example-eu-vat\n' >"$secrets/owner.env"

make_env() {
	env -i HOME="$work/home" PATH="$work/bin:$PATH" DOCKER_HOST="${DOCKER_HOST:-}" \
		CLOUDFLARE_ACCOUNT_ID=00000000000000000000000000000000 "$deploy_dir/make-env.sh" </dev/null >"$work/out" 2>&1
}

# The server's file before the run: lines the owner added by hand, and lines make-env.sh writes.
hand_lines=(
	"NAV_LOGIN='example-nav-login'"
	"NAV_PASSWORD='example-nav-p@ss \$word'"
	"NAV_SIGN_KEY='example-sign-key'"
	"NAV_EXCHANGE_KEY='example-exchange-key'"
	"NAV_TAX_NUMBER='00000000'"
	"NAV_BASE_URL='https://api-test.example.invalid/invoiceService/v3'"
	"APP_PREVIOUS_CURSOR_KEY='example-previous-cursor'"
	"SOMETHING_ELSE=unquoted   value"
)
kept_lines=(
	"DB_ADMIN_PASSWORD='example-old-admin'"
	"DB_OWNER_PASSWORD='example-old-owner'"
	"DB_APP_PASSWORD='example-old-app'"
	"APP_CURSOR_KEY='example-old-cursor'"
)
{
	echo "# Written by deploy/make-env.sh on 2026-01-01T00:00Z. Mode 600, owner accounting."
	printf '%s\n' "${kept_lines[@]}"
	echo "TELEGRAM_CHAT_ID='example-old-chat'"
	printf '%s\n' "${hand_lines[@]}"
} | docker exec --interactive "$host" bash -c 'cat >/opt/accounting/accounting.env && chown accounting:accounting /opt/accounting/accounting.env && chmod 600 /opt/accounting/accounting.env'

values_never_printed=(example-nav-login 'example-nav-p@ss' example-sign-key example-exchange-key example-previous-cursor
	example-old-admin example-old-owner example-old-app example-old-cursor example-old-chat example-new-chat example-bot-token
	example-anthropic-key example-r2-secret example-tax-id example-eu-vat 'unquoted   value')

check_install() {
	local env_file output
	env_file=$(on_host 'cat /opt/accounting/accounting.env')
	output=$(cat "$work/out")
	for line in "${hand_lines[@]}" "${kept_lines[@]}"; do
		grep -qxF -- "$line" <<<"$env_file" || fail "$1: the line of ${line%%=*} is not kept byte for byte"
	done
	for key in $(sed -n 's/^\([A-Z0-9_]*\)=.*/\1/p' <<<"$env_file" | sort | uniq -d); do
		fail "$1: $key is written twice"
	done
	grep -qxF "TELEGRAM_CHAT_ID='example-new-chat'" <<<"$env_file" || fail "$1: a key make-env.sh writes did not take the new value"
	[[ $(on_host 'stat -c "%a %U:%G" /opt/accounting/accounting.env') == "600 accounting:accounting" ]] || fail "$1: env file mode or owner"
	for value in "${values_never_printed[@]}"; do
		! grep -qF -- "$value" <<<"$output" || fail "$1: the output shows a value ($value)"
	done
}

echo "== check 6: BANK_ACCOUNTS_SOURCE installs the account list and points the app at it"
deploy_env "$deploy_dir/bank-accounts.example.json"
make_env || { cat "$work/out"; fail "make-env.sh failed"; }
check_install "first run"
on_host 'cat /opt/accounting/accounting.env' | grep -qxF "BANK_ACCOUNTS_FILE='/config/bank-accounts.json'" ||
	fail "BANK_ACCOUNTS_FILE is not /config/bank-accounts.json"
[[ $(on_host 'cat /opt/accounting/config/bank-accounts.json') == "$(cat "$deploy_dir/bank-accounts.example.json")" ]] ||
	fail "the installed account list differs from BANK_ACCOUNTS_SOURCE"
[[ $(on_host 'stat -c "%a %U:%G" /opt/accounting/config/bank-accounts.json') == "644 accounting:accounting" ]] ||
	fail "bank-accounts.json mode or owner"

echo "== check 7: a rerun keeps every line it does not write, byte for byte, and prints no value"
make_env || { cat "$work/out"; fail "make-env.sh failed on the rerun"; }
check_install "rerun"

echo "== without BANK_ACCOUNTS_SOURCE the setting is empty"
deploy_env ""
make_env || { cat "$work/out"; fail "make-env.sh failed without a source"; }
check_install "no source"
on_host 'cat /opt/accounting/accounting.env' | grep -qxF "BANK_ACCOUNTS_FILE=''" || fail "BANK_ACCOUNTS_FILE is not empty without a source"

echo "== EAFA_BASE_URL from deploy.env reaches the env file, and a rerun without it leaves NAV submission off"
deploy_env "" "https://api-test.example.invalid/analyticsService/v2"
make_env || { cat "$work/out"; fail "make-env.sh failed with EAFA_BASE_URL"; }
check_install "with EAFA_BASE_URL"
on_host 'cat /opt/accounting/accounting.env' | grep -qxF "EAFA_BASE_URL='https://api-test.example.invalid/analyticsService/v2'" ||
	fail "EAFA_BASE_URL from deploy.env is not in the env file"
deploy_env ""
make_env || { cat "$work/out"; fail "make-env.sh failed without EAFA_BASE_URL"; }
on_host 'cat /opt/accounting/accounting.env' | grep -qxF "EAFA_BASE_URL=''" || fail "EAFA_BASE_URL is not empty when deploy.env leaves it out"

echo "== a source that is not an account list stops before the server is touched"
echo '{"accounts": {}}' >"$work/not-a-list.json"
deploy_env "$work/not-a-list.json"
before=$(on_host 'cat /opt/accounting/accounting.env')
! make_env || fail "make-env.sh accepted a file without an accounts list"
grep -qF "BANK_ACCOUNTS_SOURCE" "$work/out" || fail "the refusal does not name BANK_ACCOUNTS_SOURCE"
[[ $(on_host 'cat /opt/accounting/accounting.env') == "$before" ]] || fail "the refused run changed the server's env file"

echo "PASS: install-env-test"
