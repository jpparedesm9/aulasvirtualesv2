#!/usr/bin/env bash
# File: pg-ssh.sh
# Runs a command inside the dedicated database container (CT 117 `av-db`, reachable at 10.100.0.2 over the
# internal bridge) as root, exactly like `docker compose exec -T postgres <cmd...>` did when Postgres lived in
# this host's compose. common.sh uses it as PG_EXEC when /etc/aulasvirtuales/db-ssh.env exists.
#
# Usage: pg-ssh.sh <cmd> [args...]     (stdin and stdout pass through; the exit code is the remote command's)
#
# The remote side re-parses the command line, so every argument is quoted with printf %q first: `pg sh -c
# "umask 077; cat > '/tmp/x'"` must arrive as ONE script argument, not as separate words.
#
# Configuration file (DB_SSH_CONF, default /etc/aulasvirtuales/db-ssh.env), KEY=value lines:
#   PG_SSH_TARGET        user@host of the database container (root@10.100.0.2)
#   PG_SSH_KEY           private key used only for this purpose
#   PG_SSH_KNOWN_HOSTS   known_hosts file that pins the host key (StrictHostKeyChecking=yes)
set -euo pipefail

CONF="${DB_SSH_CONF:-/etc/aulasvirtuales/db-ssh.env}"
SSH_BIN="${SSH_BIN:-ssh}"
[ -r "$CONF" ] || { echo "pg-ssh: cannot read $CONF" >&2; exit 1; }
# shellcheck disable=SC1090
. "$CONF"
: "${PG_SSH_TARGET:?PG_SSH_TARGET missing in $CONF}" "${PG_SSH_KEY:?PG_SSH_KEY missing in $CONF}" "${PG_SSH_KNOWN_HOSTS:?PG_SSH_KNOWN_HOSTS missing in $CONF}"
[ "$#" -ge 1 ] || { echo "pg-ssh: no command given" >&2; exit 2; }

remote=""
for arg in "$@"; do
  remote+=" $(printf '%q' "$arg")"
done

exec "$SSH_BIN" -T -i "$PG_SSH_KEY" \
  -o BatchMode=yes -o ConnectTimeout=10 -o IdentitiesOnly=yes \
  -o StrictHostKeyChecking=yes -o UserKnownHostsFile="$PG_SSH_KNOWN_HOSTS" \
  "$PG_SSH_TARGET" "$remote"
