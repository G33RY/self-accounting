#!/usr/bin/env bash
# Runs on the server as root: deploy/make-env.sh streams it there and runs it with sudo.
#   install-env.sh NEW_ENV [OWNER_DECISIONS] [BANK_ACCOUNTS]
# The arguments are the files make-env.sh staged in /dev/shm; they are removed whatever happens.
# NEW_ENV becomes /opt/accounting/accounting.env (mode 600, owner accounting), merged with the file
# already there: NEW_ENV's lines win for the keys it writes, except the database passwords and the
# list cursor key, which the existing file keeps (Postgres only takes passwords when its volume is
# first made; a new cursor key would refuse the cursors open pages hold). Every other KEY=value line
# of the existing file stays byte for byte: the NAV credentials set by hand, APP_PREVIOUS_CURSOR_KEY,
# anything added later. Its comments are not kept; NEW_ENV brings its own. The old file is kept as
# accounting.env.previous. The two JSON files go to /opt/accounting/config, readable by the app
# container. Only key names and counts are printed, never a value.
set -eu
umask 077

new=$1
decisions=${2:-}
bank_accounts=${3:-}
target=/opt/accounting/accounting.env
config=/opt/accounting/config
trap 'rm -f "$new" "$new.merged" "$new.kept" ${decisions:+"$decisions"} ${bank_accounts:+"$bank_accounts"}' EXIT
[ -d /opt/accounting ] || {
	echo "/opt/accounting is missing; run provision-server.sh first" >&2
	exit 1
}

if [ -f "$target" ]; then
	install -o accounting -g accounting -m 0600 "$target" "$target.previous"
	# Reads the existing file, then NEW_ENV; prints the merged file and writes the kept keys' names to $new.kept.
	awk -v secrets='^(DB_(ADMIN|OWNER|APP)_PASSWORD|APP_CURSOR_KEY)$' -v names="$new.kept" '
		function key(line) { return match(line, /^[A-Za-z_][A-Za-z0-9_]*=/) ? substr(line, 1, RLENGTH - 1) : "" }
		FNR == NR { k = key($0); if (k != "") { old[++n] = $0; oldkey[n] = k; present[k] = 1 }; next }
		{ k = key($0); if (k != "") written[k] = 1; if (k ~ secrets && (k in present)) next; print }
		END {
			for (i = 1; i <= n; i++) if (oldkey[i] ~ secrets || !(oldkey[i] in written)) kept[++m] = i
			if (m > 0) print "# Kept from the previous file: lines make-env.sh does not write, and the database passwords and cursor key."
			for (j = 1; j <= m; j++) { print old[kept[j]]; print oldkey[kept[j]] > names }
		}
	' "$target" "$new" >"$new.merged"
	mv "$new.merged" "$new"
	if [ -s "$new.kept" ]; then
		echo "kept $(wc -l <"$new.kept" | tr -d ' ') lines of the existing file: $(sort -u "$new.kept" | tr '\n' ' ')"
	fi
	echo "previous file saved as $target.previous"
fi
install -o accounting -g accounting -m 0600 "$new" "$target"
stat -c "%A %U:%G %n" "$target"

# Read by the app container (uid 10001) through the /config mount; /opt/accounting itself is 0750.
install_config() {
	install -d -o accounting -g accounting -m 0755 "$config"
	install -o accounting -g accounting -m 0644 "$1" "$config/$2"
	stat -c "%A %U:%G %n" "$config/$2"
}
if [ -n "$decisions" ]; then install_config "$decisions" owner-decisions.json; fi
if [ -n "$bank_accounts" ]; then install_config "$bank_accounts" bank-accounts.json; fi
