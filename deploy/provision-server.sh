#!/usr/bin/env bash
# Prepares the server for the accounting stack. Idempotent: safe to run again; it never touches an
# existing env file, release state or dumps. From your machine:
#   scp deploy/provision-server.sh <host>:/tmp/ && ssh -t <host> sudo bash /tmp/provision-server.sh
# The server never builds or holds a checkout. Its whole footprint:
#   /opt/accounting/docker-compose.yml   installed by deploy/ship.sh
#   /opt/accounting/update.sh            installed by deploy/ship.sh
#   /opt/accounting/db-init/10-roles.sh  installed by deploy/ship.sh
#   /opt/accounting/accounting.env       written by deploy/make-env.sh (mode 600)
#   /opt/accounting/config/              the owner decisions file, written by deploy/make-env.sh
#   /opt/accounting/state/               current and previous image tag
#   /opt/accounting/dumps/               database dumps taken before each update (last 5)
#   Docker volumes accounting_pgdata, accounting_appdata
# The app is reached through the host's cloudflared (a Cloudflare Tunnel), whose ingress rule
# forwards the app's hostname to localhost:8090; the app publishes 127.0.0.1:8090 only.
# Environment: DB_BACKUP_CONF, the settings file of deploy/db-backup.sh (default /etc/db-backup.conf).
set -euo pipefail

APP_USER=accounting
BASE=/opt/accounting

say() { printf '\n== %s\n' "$*"; }
die() {
	printf 'ERROR: %s\n' "$*" >&2
	exit 1
}

[[ $(id -u) -eq 0 ]] || die "run as root (sudo)"

say "Operating system"
# shellcheck source=/dev/null
. /etc/os-release
echo "$PRETTY_NAME ($(uname -m))"
[[ $(uname -m) == x86_64 ]] || echo "WARNING: ship.sh builds linux/amd64 images; this host is $(uname -m)."
[[ ${PRETTY_NAME:-} == *LTS* ]] || echo "WARNING: not an LTS release; check that it still gets security updates."

say "Memory"
free -m
available_mb=$(awk '/MemAvailable/ {print int($2 / 1024)}' /proc/meminfo)
if ((available_mb < 1200)); then
	echo "WARNING: only ${available_mb} MB available; the stack may use up to about 1.2 GB (limits: app 768M, db 384M)."
fi

say "Docker"
command -v docker >/dev/null || die "docker is not installed; install Docker Engine from Docker's apt repository first"
docker compose version >/dev/null 2>&1 || die "the docker compose plugin is missing (apt install docker-compose-plugin)"
docker version --format 'Engine {{.Server.Version}}'
docker compose version
systemctl is-enabled --quiet docker || die "docker.service is not enabled; containers would not come back after a reboot"
command -v curl >/dev/null || die "curl is missing (apt install curl); update.sh checks the app with it"

say "Tunnel and port"
if systemctl is-active --quiet cloudflared; then
	echo "cloudflared.service is active (its ingress must send the app's hostname to localhost:8090)"
else
	echo "WARNING: cloudflared.service is not active; the app will not be reachable from outside"
fi
listeners=$(ss -Htlnp 'sport = :8090' || true)
if [[ -z $listeners ]]; then
	echo "port 8090 is free"
elif [[ $listeners == *docker* ]]; then
	echo "port 8090 is held by Docker (the accounting app, once deployed): $listeners"
else
	echo "WARNING: port 8090 is used by something else; the app cannot publish 127.0.0.1:8090:"
	echo "$listeners"
fi

say "System user $APP_USER"
if id "$APP_USER" >/dev/null 2>&1; then
	echo "exists"
else
	useradd --system --home-dir "$BASE" --no-create-home --shell /usr/sbin/nologin "$APP_USER"
	echo "created"
fi
# Membership of the docker group is root-equivalent; this account runs only this stack.
if id -nG "$APP_USER" | tr ' ' '\n' | grep -qx docker; then
	echo "already in group docker"
else
	usermod --append --groups docker "$APP_USER"
	echo "added to group docker"
fi

say "Layout under $BASE"
install -d -m 0750 -o "$APP_USER" -g "$APP_USER" "$BASE"
install -d -m 0750 -o "$APP_USER" -g "$APP_USER" "$BASE/state"
install -d -m 0700 -o "$APP_USER" -g "$APP_USER" "$BASE/dumps"
# Mounted read-only into the app container (uid 10001), so it is world-readable; $BASE is 0750.
install -d -m 0755 -o "$APP_USER" -g "$APP_USER" "$BASE/config"
ls -la "$BASE"
if [[ -f $BASE/accounting.env ]]; then
	chown "$APP_USER:$APP_USER" "$BASE/accounting.env"
	chmod 0600 "$BASE/accounting.env"
	stat -c '%A %U:%G %n' "$BASE/accounting.env"
else
	echo "accounting.env is missing: run deploy/make-env.sh on your machine"
fi

say "Nightly database backup"
# deploy/db-backup.sh dumps every container listed in DBS to off-site storage.
backup_conf=${DB_BACKUP_CONF:-/etc/db-backup.conf}
if [[ -f "$backup_conf" ]]; then
	if ! grep -q 'accounting:accounting-db-1' "$backup_conf"; then
		sed -i 's/^DBS="\(.*\)"/DBS="\1 accounting:accounting-db-1"/' "$backup_conf"
	fi
	grep '^DBS=' "$backup_conf"
else
	echo "WARNING: $backup_conf is missing: install deploy/db-backup.sh first (docs/deploy.md, Backups)"
fi

say "Done"
cat <<EOF
Next, on your machine (docs/deploy.md, "First boot"):
  deploy/make-env.sh     writes $BASE/accounting.env
  deploy/ship.sh         builds, ships and starts the app
Restart behaviour: every service has restart: unless-stopped and docker.service is enabled, so the
stack comes back after a reboot without a separate systemd unit.
Backups: accounting-db-1 is in the nightly db-backup run if $backup_conf exists (docs/deploy.md, "Backups").
EOF
