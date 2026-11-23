#!/usr/bin/env bash
# Tests for infra/bin/lib/pg-ssh.sh and for how lib/common.sh picks PG_EXEC. They need neither network nor a
# real database host: a fake `ssh` prints the arguments it receives.
#   bash infra/bin/test/pg-ssh_test.sh
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LIB="$(dirname "$HERE")/lib"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

PASS=0
FAILS=0
t() { # t "description" command...
  local desc="$1"; shift
  if "$@" >/dev/null 2>&1; then
    echo "PASS: $desc"; PASS=$((PASS + 1))
  else
    echo "FAIL: $desc"; FAILS=$((FAILS + 1))
  fi
}

# Fake ssh: one argument per line, so the test can see exactly what would travel.
cat > "$TMP/ssh" <<'STUB'
#!/usr/bin/env bash
for a in "$@"; do printf '%s\n' "$a"; done
STUB
chmod +x "$TMP/ssh"
printf 'PG_SSH_TARGET=root@10.100.0.2\nPG_SSH_KEY=/k/id\nPG_SSH_KNOWN_HOSTS=/k/known_hosts\n' > "$TMP/db-ssh.env"
export DB_SSH_CONF="$TMP/db-ssh.env" SSH_BIN="$TMP/ssh"

OUT="$TMP/out"
"$LIB/pg-ssh.sh" sh -c "umask 077; cat > '/tmp/x y'" > "$OUT"

t "connects to the configured target"            grep -qx 'root@10.100.0.2' "$OUT"
t "uses the dedicated key"                       grep -qx '/k/id' "$OUT"
t "pins the host key (strict checking)"          grep -qx 'StrictHostKeyChecking=yes' "$OUT"
t "uses the pinned known_hosts file"             grep -qx 'UserKnownHostsFile=/k/known_hosts' "$OUT"
t "never prompts (BatchMode)"                    grep -qx 'BatchMode=yes' "$OUT"
# The remote shell re-parses the line: the script must survive as ONE quoted word.
t "keeps the sh -c script as one quoted word"    grep -qxF " sh -c umask\\ 077\\;\\ cat\\ \\>\\ \\'/tmp/x\\ y\\'" "$OUT"
t "fails without a command"                      bash -c "! '$LIB/pg-ssh.sh'"
t "fails without the configuration file"         bash -c "! DB_SSH_CONF='$TMP/missing' '$LIB/pg-ssh.sh' psql"
printf 'PG_SSH_TARGET=root@10.100.0.2\n' > "$TMP/partial.env"
t "fails with an incomplete configuration"       bash -c "! DB_SSH_CONF='$TMP/partial.env' '$LIB/pg-ssh.sh' psql"

# PG_EXEC selection in common.sh: prints the value the library ends up with.
pick() { # pick <DB_SSH_CONF> [PG_EXEC]
  DB_SSH_CONF="$1" PG_EXEC="${2:-}" bash -c "source '$LIB/common.sh'; printf '%s' \"\$PG_EXEC\""
}
t "with the config file PG_EXEC is pg-ssh.sh"    test "$(pick "$TMP/db-ssh.env")" = "$LIB/pg-ssh.sh"
t "without the config file it is docker compose" bash -c "[[ \"\$(DB_SSH_CONF='$TMP/missing' PG_EXEC= bash -c \"source '$LIB/common.sh'; printf '%s' \\\"\\\$PG_EXEC\\\"\")\" == *'exec -T postgres' ]]"
t "an explicit PG_EXEC always wins"              test "$(pick "$TMP/db-ssh.env" 'echo hi')" = 'echo hi'

echo
echo "Passed: $PASS  Failed: $FAILS"
[ "$FAILS" -eq 0 ]
