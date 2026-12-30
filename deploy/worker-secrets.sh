# shellcheck shell=bash disable=SC2034 # the variables set here are read by the scripts that source it
# Sourced by deploy/deploy-email-worker.sh and deploy/set-worker-secrets.sh: reads the secrets of
# the accounting-email-intake Worker into the shell variables named in WORKER_SECRET_NAMES.
# ACCESS_CLIENT_ID and ACCESS_CLIENT_SECRET come from ~/.config/self-accounting/cf-service-token.json;
# TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID from telegram.env there, and FALLBACK_FORWARD (the owner's
# mailbox, a verified Email Routing destination) from owner.env; a value missing from those files is
# asked for with hidden input. The caller defines die() and unsets the variables when done.

WORKER=accounting-email-intake
WORKER_SECRET_NAMES=(ACCESS_CLIENT_ID ACCESS_CLIENT_SECRET TELEGRAM_BOT_TOKEN TELEGRAM_CHAT_ID FALLBACK_FORWARD)
WORKER_SECRETS_DIR="$HOME/.config/self-accounting"

read_worker_secrets() {
	local token_file="$WORKER_SECRETS_DIR/cf-service-token.json" name
	command -v jq >/dev/null || die "jq is required"
	[[ -r $token_file ]] || die "$token_file is missing"
	# cf may have saved the API result bare or wrapped as {"result": …}; both are read.
	ACCESS_CLIENT_ID=$(jq -er '(if type == "object" and has("result") then .result else . end).client_id | strings | select(length > 0)' "$token_file") ||
		die "no client_id in $token_file"
	ACCESS_CLIENT_SECRET=$(jq -er '(if type == "object" and has("result") then .result else . end).client_secret | strings | select(length > 0)' "$token_file") ||
		die "no client_secret in $token_file"
	TELEGRAM_BOT_TOKEN=$(worker_secret_from_file_or_ask telegram.env TELEGRAM_BOT_TOKEN)
	TELEGRAM_CHAT_ID=$(worker_secret_from_file_or_ask telegram.env TELEGRAM_CHAT_ID)
	FALLBACK_FORWARD=$(worker_secret_from_file_or_ask owner.env FALLBACK_FORWARD)
	[[ $FALLBACK_FORWARD == *@* ]] || die "FALLBACK_FORWARD must be an e-mail address"
	for name in "${WORKER_SECRET_NAMES[@]}"; do
		[[ -n ${!name} ]] || die "$name is empty"
		[[ ${!name} != *$'\n'* ]] || die "$name contains a line break"
	done
}

# worker_secret_from_file_or_ask FILE KEY: the KEY=value line of FILE, or hidden input (prompted on
# stderr, since stdout is the value).
worker_secret_from_file_or_ask() {
	local value=""
	[[ -r $WORKER_SECRETS_DIR/$1 ]] && value=$(sed -n "s/^$2=//p" "$WORKER_SECRETS_DIR/$1" | tail -n 1)
	if [[ -z $value ]]; then
		read -rsp "$2: " value </dev/tty && echo >&2
	fi
	printf '%s' "$value"
}
