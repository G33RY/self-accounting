#!/usr/bin/env bash
# Builds the app image on this machine for the server (linux/amd64), loads it into the server's
# Docker, installs the current docker-compose.yml, update.sh and db-init/ in /opt/accounting, and
# switches the app to the new image there. The server never builds.
#   deploy/ship.sh                 build HEAD, ship, deploy
#   deploy/ship.sh --no-deploy     build and ship only; deploy later with update.sh <tag>
# Environment:
#   SSH_HOST   ssh destination of the server; else SSH_HOST from $DEPLOY_ENV (default
#              ~/.config/self-accounting/deploy.env). Its login user needs Docker access and sudo.
#   FRONTEND   see deploy/build-image.sh.
set -euo pipefail

DEPLOY_ENV=${DEPLOY_ENV:-$HOME/.config/self-accounting/deploy.env}
if [[ -z ${SSH_HOST:-} && -r $DEPLOY_ENV ]]; then
	SSH_HOST=$(sed -n 's/^SSH_HOST=//p' "$DEPLOY_ENV" | tail -n 1)
fi
if [[ -z ${SSH_HOST:-} ]]; then
	echo "ERROR: SSH_HOST is not set (environment or $DEPLOY_ENV)" >&2
	exit 1
fi
deploy=true
case ${1:-} in
"") ;;
--no-deploy) deploy=false ;;
*)
	echo "usage: $0 [--no-deploy]" >&2
	exit 2
	;;
esac

root=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
cd "$root"

if [[ -n $(git status --porcelain) ]]; then
	echo "ERROR: the working tree has uncommitted changes; the image tag must describe exactly what is in it." >&2
	exit 1
fi
tag=$(git rev-parse --short=12 HEAD)
image="accounting-app:$tag"

deploy/build-image.sh "$image"

echo "== shipping $image to $SSH_HOST"
docker save "$image" | gzip -1 | ssh "$SSH_HOST" 'gunzip | docker load'

echo "== installing docker-compose.yml, update.sh and db-init/"
remote_dir=$(ssh "$SSH_HOST" 'mktemp -d /tmp/accounting-ship.XXXXXX')
scp -q deploy/docker-compose.yml deploy/update.sh deploy/db-init/10-roles.sh "$SSH_HOST:$remote_dir/"
install_cmd="sudo install -o accounting -g accounting -m 0644 $remote_dir/docker-compose.yml /opt/accounting/docker-compose.yml"
install_cmd+=" && sudo install -o accounting -g accounting -m 0755 $remote_dir/update.sh /opt/accounting/update.sh"
# The database container runs the roles script once, when its volume is first created.
install_cmd+=" && sudo install -d -o accounting -g accounting -m 0755 /opt/accounting/db-init"
install_cmd+=" && sudo install -o accounting -g accounting -m 0755 $remote_dir/10-roles.sh /opt/accounting/db-init/10-roles.sh"
if $deploy; then
	install_cmd+=" && sudo -u accounting /opt/accounting/update.sh $tag"
fi
# -t: sudo may ask for the password. The temporary copies are removed whatever happens.
ssh -t "$SSH_HOST" "$install_cmd; status=\$?; rm -rf $remote_dir; exit \$status"

if $deploy; then
	echo "== $image is live on $SSH_HOST"
else
	echo "== $image is loaded on $SSH_HOST; deploy with: ssh -t $SSH_HOST sudo -u accounting /opt/accounting/update.sh $tag"
fi
