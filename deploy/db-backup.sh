#!/usr/bin/env bash
# Nightly logical backup of the server's Postgres containers to off-site storage with rclone
# (e.g. Backblaze B2).
#
# Installed as /usr/local/sbin/db-backup, run from /etc/cron.d/db-backup.
# Settings live in /etc/db-backup.conf (root, 600; DB_BACKUP_CONF names another file):
#   DBS="accounting:accounting-db-1 other:other-db-1"   name:container pairs
#   REMOTE=s3:<bucket>/db                              an rclone remote and path (required)
#   TELEGRAM_BOT_TOKEN=... TELEGRAM_CHAT_ID=...         (optional; failure alerts)
# Each database is dumped with pg_dump -Fc inside its own container (local socket, the
# image's POSTGRES_USER), checked with pg_restore --list, kept locally for 14 days and copied to
# REMOTE: daily/ for 35 days, monthly/ (first of the month) for about 8 years.
# A listed container that is missing or fails counts as a failure: the script exits non-zero
# and sends a Telegram alert when configured. Restore: see docs/deploy.md.
set -Eeuo pipefail

CONF=${DB_BACKUP_CONF:-/etc/db-backup.conf}
LOCAL_DIR=/var/backups/db
KEEP_LOCAL_DAYS=14
KEEP_DAILY_DAYS=35
KEEP_MONTHLY_DAYS=2950

DBS=""
REMOTE=""
TELEGRAM_BOT_TOKEN=""
TELEGRAM_CHAT_ID=""
# shellcheck source=/dev/null
[[ -r "$CONF" ]] && source "$CONF"

log() { printf '%s %s\n' "$(date -Is)" "$*"; }

alert() {
	log "ALERT: $1"
	[[ -n "$TELEGRAM_BOT_TOKEN" && -n "$TELEGRAM_CHAT_ID" ]] || return 0
	curl -fsS --max-time 20 -o /dev/null \
		--data-urlencode "chat_id=$TELEGRAM_CHAT_ID" \
		--data-urlencode "text=$(hostname) backup FAILED: $1" \
		"https://api.telegram.org/bot$TELEGRAM_BOT_TOKEN/sendMessage" ||
		log "telegram alert could not be sent"
}

[[ -n "$DBS" ]] || {
	alert "no databases configured in $CONF"
	exit 1
}
[[ -n "$REMOTE" ]] || {
	alert "no REMOTE configured in $CONF"
	exit 1
}

umask 077
mkdir -p "$LOCAL_DIR"
stamp=$(date +%Y-%m-%d)
month=$(date +%Y-%m)
failed=()

for entry in $DBS; do
	name=${entry%%:*}
	container=${entry#*:}
	file="$LOCAL_DIR/$name/$name-$stamp.dump"
	mkdir -p "$LOCAL_DIR/$name"
	log "$name: dumping from $container"
	if ! docker inspect -f '{{.State.Running}}' "$container" 2>/dev/null | grep -qx true; then
		failed+=("$name (container $container not running)")
		continue
	fi
	# shellcheck disable=SC2016 # expanded inside the container
	if ! docker exec "$container" sh -c 'pg_dump -U "$POSTGRES_USER" -d "${POSTGRES_DB:-$POSTGRES_USER}" -Fc' >"$file.partial"; then
		rm -f "$file.partial"
		failed+=("$name (pg_dump failed)")
		continue
	fi
	if ! docker exec -i "$container" pg_restore --list >/dev/null <"$file.partial"; then
		rm -f "$file.partial"
		failed+=("$name (dump is not readable)")
		continue
	fi
	mv "$file.partial" "$file"
	log "$name: $(du -h "$file" | cut -f1) written"
	if ! rclone copyto --retries 3 "$file" "$REMOTE/daily/$name/$(basename "$file")"; then
		failed+=("$name (upload failed)")
		continue
	fi
	if [[ "$(date +%d)" == "01" ]]; then
		rclone copyto --retries 3 "$file" "$REMOTE/monthly/$name/$name-$month.dump" ||
			failed+=("$name (monthly upload failed)")
	fi
done

find "$LOCAL_DIR" -name '*.dump' -mtime +"$KEEP_LOCAL_DAYS" -delete
rclone delete --b2-hard-delete --min-age "${KEEP_DAILY_DAYS}d" "$REMOTE/daily" ||
	failed+=("daily retention cleanup")
rclone delete --b2-hard-delete --min-age "${KEEP_MONTHLY_DAYS}d" "$REMOTE/monthly" ||
	failed+=("monthly retention cleanup")

if ((${#failed[@]})); then
	alert "${failed[*]}"
	exit 1
fi
date -Is >"$LOCAL_DIR/last-success"
log "all done"
