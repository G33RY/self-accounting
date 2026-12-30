#!/usr/bin/env bash
# Sets the secrets of the accounting-email-intake Worker with the cf CLI, for rotating them on a
# Worker that exists (the first deploy, deploy/deploy-email-worker.sh, sets them already). Values
# are never echoed.
#   deploy/set-worker-secrets.sh
# Where each value comes from: deploy/worker-secrets.sh.
# Environment: CLOUDFLARE_ACCOUNT_ID if cf sees more than one account.
set -euo pipefail

die() {
	printf 'ERROR: %s\n' "$*" >&2
	exit 1
}

root=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
# shellcheck source=deploy/worker-secrets.sh
source "$root/deploy/worker-secrets.sh"

# The value travels as a command-line argument to the local cf process only; cf's output (the
# API response, which names the secret but does not contain it) is discarded.
put_secret() {
	local name=$1
	if (cd "$root/edge/email-intake" && npx --no-install cf workers secrets update "$name" \
		--worker "$WORKER" --type secret_text --text "${!name}" >/dev/null); then
		echo "set $name"
	else
		die "setting $name failed (rerun with the cf output: the value is not part of it)"
	fi
}

read_worker_secrets
for name in "${WORKER_SECRET_NAMES[@]}"; do
	put_secret "$name"
done
unset "${WORKER_SECRET_NAMES[@]}"
echo "Done. Check the names (values are not shown): npx cf workers secrets list --worker $WORKER"
