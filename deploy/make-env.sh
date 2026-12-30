#!/usr/bin/env bash
# Builds the server's /opt/accounting/accounting.env on this machine and streams it to the server
# (mode 600, owner accounting). Values are never printed and never written inside the repository.
#   deploy/make-env.sh
# Deployment settings (KEY=value lines in $DEPLOY_ENV, default ~/.config/self-accounting/deploy.env,
# mode 600; read, never sourced; an environment variable of the same name wins):
#   SSH_HOST              ssh destination of the server (required)
#   APP_PUBLIC_URL        the app's public URL, e.g. https://accounting.example.com (required)
#   ACCESS_TEAM_DOMAIN    Cloudflare Access team domain, <team>.cloudflareaccess.com (required)
#   ACCESS_AUD            the Access application's AUD tag, 64 hex characters (required)
#   MANAGED_FROM          the switchover date, YYYY-MM-01; empty leaves it to the Settings page
#   OWNER_DECISIONS_SOURCE  path of your owner decisions JSON on this machine (format:
#                         deploy/owner-decisions.example.json); installed as
#                         /opt/accounting/config/owner-decisions.json; empty: none
#   BANK_ACCOUNTS_SOURCE  path of your bank account list on this machine (format:
#                         deploy/bank-accounts.example.json); installed as
#                         /opt/accounting/config/bank-accounts.json; empty: the built-in Revolut account
#   NAV_SOFTWARE_ID, NAV_SOFTWARE_DEV_TAX_NUMBER, NAV_REQUEST_ID_PREFIX
#                         the NAV software block (backend/app/README.md); needed once NAV is on
#   EAFA_BASE_URL         eÁFA M2M up to /analyticsService/v2: NAV submission of the VAT return and
#                         the A60 with the same NAV user (docs/deploy.md); empty: off
#   CLOUDFLARE_ACCOUNT_ID skips the account lookup
# Secrets, from ~/.config/self-accounting/:
#   cf-service-token.json   client_id of the accounting-edge service token
#   r2-app-token.json       R2 S3 credentials for bucket "accounting"; created here on the first run
#   telegram.env            TELEGRAM_BOT_TOKEN, TELEGRAM_CHAT_ID
#   anthropic.env           ANTHROPIC_API_KEY
#   owner.env               OWNER_TAX_ID, OWN_EU_VAT_NUMBER
#   (KEY=value lines, mode 600; read, never sourced. A value missing from these files is asked
#   for with hidden input; empty = that feature stays off.)
# The NAV credentials (NAV_BASE_URL, NAV_LOGIN, NAV_PASSWORD, NAV_SIGN_KEY, NAV_EXCHANGE_KEY,
# NAV_TAX_NUMBER) are not written here: set them on the server by hand; without them NAV stays off.
# nav-test.env in the same directory holds TEST credentials and is deliberately never read.
#
# The database passwords (DB_ADMIN_PASSWORD, DB_OWNER_PASSWORD, DB_APP_PASSWORD) and the list cursor
# key (APP_CURSOR_KEY) are generated on the first run. If the server already has an env file,
# deploy/install-env.sh keeps them and every line this script does not write, byte for byte (see
# there), and keeps the old file as accounting.env.previous.
#
# cf prints JSON when its output is not a terminal, which is how it is used here.
set -euo pipefail

SECRETS_DIR="$HOME/.config/self-accounting"
DEPLOY_ENV=${DEPLOY_ENV:-$SECRETS_DIR/deploy.env}
SERVICE_TOKEN_FILE="$SECRETS_DIR/cf-service-token.json"
R2_TOKEN_FILE="$SECRETS_DIR/r2-app-token.json"
R2_BUCKET=accounting
R2_TOKEN_NAME=accounting-app-r2

# cf may print the API result bare or wrapped as {"result": …}; unwrap handles both.
UNWRAP='def unwrap: if type == "object" and has("result") then .result else . end;'

die() {
	printf 'ERROR: %s\n' "$*" >&2
	exit 1
}

root=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
command -v jq >/dev/null || die "jq is required"
command -v openssl >/dev/null || die "openssl is required"
[[ -r $SERVICE_TOKEN_FILE ]] || die "$SERVICE_TOKEN_FILE is missing"

cf() {
	(cd "$root/edge" && npx --no-install cf "$@")
}

# Reads one non-empty string field from a JSON file, at the top level or inside "result".
json_value() {
	jq -er --arg key "$2" "$UNWRAP"'unwrap[$key] | strings | select(length > 0)' "$1"
}

# kv_value FILE KEY prints the value of a KEY=value line, or nothing.
kv_value() {
	[[ -r $1 ]] || return 0
	sed -n "s/^$2=//p" "$1" | tail -n 1
}

# setting NAME: the environment variable NAME if set, else NAME from $DEPLOY_ENV, else empty.
setting() {
	local value=${!1:-}
	[[ -n $value ]] || value=$(kv_value "$DEPLOY_ENV" "$1")
	printf -v "$1" '%s' "$value"
}
for name in SSH_HOST APP_PUBLIC_URL ACCESS_TEAM_DOMAIN ACCESS_AUD MANAGED_FROM OWNER_DECISIONS_SOURCE BANK_ACCOUNTS_SOURCE \
	NAV_SOFTWARE_ID NAV_SOFTWARE_DEV_TAX_NUMBER NAV_REQUEST_ID_PREFIX EAFA_BASE_URL; do
	setting "$name"
done
[[ -n $SSH_HOST ]] || die "SSH_HOST is not set (environment or $DEPLOY_ENV)"
[[ $APP_PUBLIC_URL =~ ^https://[^/]+$ ]] || die "APP_PUBLIC_URL must be https://<host> (environment or $DEPLOY_ENV)"
[[ $ACCESS_TEAM_DOMAIN =~ ^[a-z0-9-]+\.cloudflareaccess\.com$ ]] ||
	die "ACCESS_TEAM_DOMAIN must be <team>.cloudflareaccess.com (environment or $DEPLOY_ENV)"
[[ $ACCESS_AUD =~ ^[0-9a-f]{64}$ ]] || die "ACCESS_AUD must be the 64-hex-character AUD tag (environment or $DEPLOY_ENV)"
[[ -z $MANAGED_FROM || $MANAGED_FROM =~ ^[0-9]{4}-[0-9]{2}-01$ ]] ||
	die "MANAGED_FROM must be the first day of a month (YYYY-MM-01) or empty"
if [[ -n $OWNER_DECISIONS_SOURCE ]]; then
	[[ -r $OWNER_DECISIONS_SOURCE ]] || die "OWNER_DECISIONS_SOURCE $OWNER_DECISIONS_SOURCE is not readable"
	jq -e '(.version | numbers) and (.suppliers | arrays) and (.bank | arrays)' "$OWNER_DECISIONS_SOURCE" >/dev/null ||
		die "OWNER_DECISIONS_SOURCE is not an owner decisions file (deploy/owner-decisions.example.json)"
fi
# The app checks every account when it starts (and the update's migrate run before the release switches).
if [[ -n $BANK_ACCOUNTS_SOURCE ]]; then
	[[ -r $BANK_ACCOUNTS_SOURCE ]] || die "BANK_ACCOUNTS_SOURCE $BANK_ACCOUNTS_SOURCE is not readable"
	jq -e '.accounts | arrays' "$BANK_ACCOUNTS_SOURCE" >/dev/null ||
		die "BANK_ACCOUNTS_SOURCE is not a bank account list (deploy/bank-accounts.example.json)"
fi

ACCESS_SERVICE_CLIENT_ID=$(json_value "$SERVICE_TOKEN_FILE" client_id) ||
	die "no client_id in $SERVICE_TOKEN_FILE"

# --- Cloudflare account -------------------------------------------------------------------------
if [[ -z ${CLOUDFLARE_ACCOUNT_ID:-} ]]; then
	accounts=$(cf accounts list) || die "cf accounts list failed; is cf logged in (npx cf auth login)?"
	count=$(jq "$UNWRAP"'unwrap | length' <<<"$accounts")
	[[ $count == 1 ]] || die "cf sees $count accounts; set CLOUDFLARE_ACCOUNT_ID"
	CLOUDFLARE_ACCOUNT_ID=$(jq -r "$UNWRAP"'unwrap[0].id' <<<"$accounts")
fi
[[ $CLOUDFLARE_ACCOUNT_ID =~ ^[0-9a-f]{32}$ ]] || die "unexpected account id format"
export CLOUDFLARE_ACCOUNT_ID
R2_ENDPOINT="https://$CLOUDFLARE_ACCOUNT_ID.r2.cloudflarestorage.com"

# --- R2 credentials for the app -----------------------------------------------------------------
# An R2 S3 credential is an account API token: access key id = token id,
# secret access key = SHA-256 of the token value. The token gets object read and write on bucket
# "accounting" only (default jurisdiction).
create_r2_token() {
	local groups policies token token_id token_value
	groups=$(for name in "Workers R2 Storage Bucket Item Write" "Workers R2 Storage Bucket Item Read"; do
		cf accounts tokens permission-groups list --name "$name" |
			jq -c --arg name "$name" "$UNWRAP"'[unwrap[] | select(.name == $name)][0] | {id}'
	done | jq -cs '.') || return 1
	[[ $(jq 'map(select(.id != null)) | length' <<<"$groups") == 2 ]] || return 1
	policies=$(jq -cn --argjson groups "$groups" \
		--arg resource "com.cloudflare.edge.r2.bucket.${CLOUDFLARE_ACCOUNT_ID}_default_$R2_BUCKET" \
		'[{effect: "allow", permission_groups: $groups, resources: {($resource): "*"}}]')
	token=$(cf accounts tokens create --name "$R2_TOKEN_NAME" --policies "$policies") || return 1
	token_id=$(jq -er "$UNWRAP"'unwrap.id' <<<"$token") || return 1
	token_value=$(jq -er "$UNWRAP"'unwrap.value' <<<"$token") || return 1
	(
		umask 077
		jq -n --arg id "$token_id" --arg secret "$(printf %s "$token_value" | shasum -a 256 | cut -d' ' -f1)" \
			'{token_id: $id, access_key_id: $id, secret_access_key: $secret}' >"$R2_TOKEN_FILE"
	)
}

if [[ ! -s $R2_TOKEN_FILE ]]; then
	echo "Creating the R2 API token \"$R2_TOKEN_NAME\" (bucket $R2_BUCKET, object read & write)…"
	if ! create_r2_token; then
		cat <<EOF
The cf login could not create the token. Create it in the dashboard instead:
  R2 → Manage API tokens → Create Account API token: name $R2_TOKEN_NAME, permission
  "Object Read & Write", "Apply to specific buckets only" → $R2_BUCKET.
Then paste the S3 credentials it shows.
EOF
		read -rsp "R2 Access Key ID: " key_id && echo
		read -rsp "R2 Secret Access Key: " key_secret && echo
		[[ -n $key_id && -n $key_secret ]] || die "both R2 values are required"
		(
			umask 077
			jq -n --arg id "$key_id" --arg secret "$key_secret" \
				'{access_key_id: $id, secret_access_key: $secret}' >"$R2_TOKEN_FILE"
		)
		unset key_id key_secret
	fi
	echo "Saved to $R2_TOKEN_FILE (mode 600)."
fi
R2_ACCESS_KEY_ID=$(json_value "$R2_TOKEN_FILE" access_key_id) || die "no access_key_id in $R2_TOKEN_FILE"
R2_SECRET_ACCESS_KEY=$(json_value "$R2_TOKEN_FILE" secret_access_key) || die "no secret_access_key in $R2_TOKEN_FILE"

# --- Optional secrets ---------------------------------------------------------------------------
optional() {
	local name=$1 file=$2 value
	value=$(kv_value "$SECRETS_DIR/$file" "$name")
	if [[ -z $value ]]; then
		read -rsp "$name (not in $file; Enter = off): " value && echo
	fi
	printf -v "$name" '%s' "$value"
}
optional TELEGRAM_BOT_TOKEN telegram.env
optional TELEGRAM_CHAT_ID telegram.env
optional ANTHROPIC_API_KEY anthropic.env
optional OWN_EU_VAT_NUMBER owner.env
optional OWNER_TAX_ID owner.env

DB_ADMIN_PASSWORD=$(openssl rand -hex 32)
DB_OWNER_PASSWORD=$(openssl rand -hex 32)
DB_APP_PASSWORD=$(openssl rand -hex 32)
APP_CURSOR_KEY=$(openssl rand -base64 32)

# --- The env file -------------------------------------------------------------------------------
# Single-quoted values are taken literally by docker compose; a value cannot contain a quote or a
# line break.
emit() {
	local name=$1 value=$2
	if [[ $value == *"'"* || $value == *$'\n'* ]]; then
		die "$name contains a quote or a line break"
	fi
	printf "%s='%s'\n" "$name" "$value"
}

render_env() {
	echo "# Written by deploy/make-env.sh on $(date -u +%Y-%m-%dT%H:%MZ). Mode 600, owner accounting."
	emit DB_NAME accounting
	emit DB_ADMIN_PASSWORD "$DB_ADMIN_PASSWORD"
	emit DB_OWNER_PASSWORD "$DB_OWNER_PASSWORD"
	emit DB_APP_PASSWORD "$DB_APP_PASSWORD"
	emit STORAGE_KIND r2
	emit R2_ENDPOINT "$R2_ENDPOINT"
	emit R2_BUCKET "$R2_BUCKET"
	emit R2_ACCESS_KEY_ID "$R2_ACCESS_KEY_ID"
	emit R2_SECRET_ACCESS_KEY "$R2_SECRET_ACCESS_KEY"
	emit ACCESS_TEAM_DOMAIN "$ACCESS_TEAM_DOMAIN"
	emit ACCESS_AUD "$ACCESS_AUD"
	emit ACCESS_SERVICE_CLIENT_ID "$ACCESS_SERVICE_CLIENT_ID"
	emit TELEGRAM_BOT_TOKEN "$TELEGRAM_BOT_TOKEN"
	emit TELEGRAM_CHAT_ID "$TELEGRAM_CHAT_ID"
	emit ANTHROPIC_API_KEY "$ANTHROPIC_API_KEY"
	emit NAV_SOFTWARE_ID "$NAV_SOFTWARE_ID"
	emit NAV_SOFTWARE_DEV_TAX_NUMBER "$NAV_SOFTWARE_DEV_TAX_NUMBER"
	emit NAV_REQUEST_ID_PREFIX "$NAV_REQUEST_ID_PREFIX"
	emit EAFA_BASE_URL "$EAFA_BASE_URL"
	emit OWN_EU_VAT_NUMBER "$OWN_EU_VAT_NUMBER"
	emit OWNER_TAX_ID "$OWNER_TAX_ID"
	emit MANAGED_FROM "$MANAGED_FROM"
	# The path inside the app container; docker-compose.yml mounts /opt/accounting/config there.
	if [[ -n $OWNER_DECISIONS_SOURCE ]]; then
		emit OWNER_DECISIONS_FILE /config/owner-decisions.json
	else
		emit OWNER_DECISIONS_FILE ""
	fi
	if [[ -n $BANK_ACCOUNTS_SOURCE ]]; then
		emit BANK_ACCOUNTS_FILE /config/bank-accounts.json
	else
		emit BANK_ACCOUNTS_FILE ""
	fi
	emit APP_PUBLIC_URL "$APP_PUBLIC_URL"
	emit APP_CURSOR_KEY "$APP_CURSOR_KEY"
}

env_content=$(render_env)

# --- Stream it to the server --------------------------------------------------------------------
# Step 1 (no tty, stdin is the file): into a private file in /dev/shm, which is RAM, not disk; the
# owner decisions and bank account files likewise. Step 2 (tty, sudo may ask for the password):
# deploy/install-env.sh installs them, and removes the temporary files whatever happens.
stage() {
	ssh "$SSH_HOST" 'umask 077; f=$(mktemp /dev/shm/accounting-env.XXXXXX) && cat >"$f" && echo "$f"'
}
echo "Sending the env file to ${SSH_HOST}…"
staged=$(printf '%s\n' "$env_content" | stage)
unset env_content DB_ADMIN_PASSWORD DB_OWNER_PASSWORD DB_APP_PASSWORD APP_CURSOR_KEY R2_SECRET_ACCESS_KEY TELEGRAM_BOT_TOKEN ANTHROPIC_API_KEY
[[ $staged == /dev/shm/accounting-env.* ]] || die "staging on $SSH_HOST failed"
staged_decisions=""
if [[ -n $OWNER_DECISIONS_SOURCE ]]; then
	staged_decisions=$(stage <"$OWNER_DECISIONS_SOURCE")
	[[ $staged_decisions == /dev/shm/accounting-env.* ]] || die "staging the owner decisions on $SSH_HOST failed"
fi

staged_bank_accounts=""
if [[ -n $BANK_ACCOUNTS_SOURCE ]]; then
	staged_bank_accounts=$(stage <"$BANK_ACCOUNTS_SOURCE")
	[[ $staged_bank_accounts == /dev/shm/accounting-env.* ]] || die "staging the bank accounts on $SSH_HOST failed"
fi

install_script=$(cat "$root/deploy/install-env.sh")
ssh -t "$SSH_HOST" "sudo bash -c $(printf %q "$install_script") install-env $(printf %q "$staged") $(printf %q "$staged_decisions") $(printf %q "$staged_bank_accounts")"
echo "Done. If the app is already running, apply it with: ssh -t $SSH_HOST sudo -u accounting /opt/accounting/update.sh --reapply"
