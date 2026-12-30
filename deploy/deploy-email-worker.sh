#!/usr/bin/env bash
# Deploys the accounting-email-intake Worker with cf, for your app URL and intake address.
#   deploy/deploy-email-worker.sh
# Settings (KEY=value lines in $DEPLOY_ENV, default ~/.config/self-accounting/deploy.env; read, never
# sourced; an environment variable of the same name wins):
#   APP_PUBLIC_URL   the app's public URL, e.g. https://accounting.example.com
#   INTAKE_ADDRESS   the address invoices are mailed to, e.g. invoices@example.com; deploying creates
#                    its Email Routing rule, so deploy only after approving that change to the domain
# The Worker's secrets (deploy/worker-secrets.sh) go with the deploy, because cf refuses to create
# the Worker without them; deploy/set-worker-secrets.sh rotates them later.
# Environment: CLOUDFLARE_ACCOUNT_ID if cf sees more than one account.
set -euo pipefail

DEPLOY_ENV=${DEPLOY_ENV:-$HOME/.config/self-accounting/deploy.env}

die() {
	printf 'ERROR: %s\n' "$*" >&2
	exit 1
}

# setting NAME: the environment variable NAME if set, else NAME from $DEPLOY_ENV, else empty.
setting() {
	local value=${!1:-}
	if [[ -z $value && -r $DEPLOY_ENV ]]; then
		value=$(sed -n "s/^$1=//p" "$DEPLOY_ENV" | tail -n 1)
	fi
	printf -v "$1" '%s' "$value"
}
setting APP_PUBLIC_URL
setting INTAKE_ADDRESS
[[ $APP_PUBLIC_URL =~ ^https://[^/]+$ ]] || die "APP_PUBLIC_URL must be https://<host> (environment or $DEPLOY_ENV)"
[[ $INTAKE_ADDRESS =~ ^[^@[:space:]]+@[^@[:space:]]+$ ]] || die "INTAKE_ADDRESS must be an e-mail address (environment or $DEPLOY_ENV)"

root=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
# shellcheck source=deploy/worker-secrets.sh
source "$root/deploy/worker-secrets.sh"
read_worker_secrets

# The secrets file lives only for the deploy: private (mode 600) and removed whatever happens.
secrets_file=$(umask 077 && mktemp "${TMPDIR:-/tmp}/worker-secrets.XXXXXX")
trap 'rm -f "$secrets_file"' EXIT
for name in "${WORKER_SECRET_NAMES[@]}"; do
	printf '%s=%s\n' "$name" "${!name}"
done >"$secrets_file"
unset "${WORKER_SECRET_NAMES[@]}"

cd "$root/edge/email-intake"
# cloudflare.config.ts reads these; a deploy without them fails there.
EMAIL_INTAKE_APP_URL=$APP_PUBLIC_URL EMAIL_INTAKE_ADDRESS=$INTAKE_ADDRESS npx --no-install cf deploy --secrets-file "$secrets_file"
