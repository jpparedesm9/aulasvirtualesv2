#!/usr/bin/env bash
# av-deploy-ci.sh: forced command for the GitHub Actions deploy key on the Proxmox host.
#
# The key's authorized_keys entry (script installed on the Proxmox host itself, outside the repo
# clone, because it calls pct exec) looks like
#   command="/usr/local/sbin/av-deploy-ci.sh",restrict ssh-ed25519 AAAA...
# so sshd runs this script for every connection and puts what the runner asked for in
# SSH_ORIGINAL_COMMAND. Only two orders exist:
#
#   start vX.Y.Z [dry-run]      launch deploy.sh in a detached tmux session; prints "iniciado <tag>"
#   poll  vX.Y.Z <offset>       print the log bytes from <offset> (base 0) and report the state
#
# Exit codes: 0 ok / still running, 2 invalid order or arguments, 3 a deploy is already running,
# 4 no log for that tag; for poll also 10 finished with EXIT=0, 11 finished with another code,
# 12 no EXIT= line and the tmux session is gone.
#
# Environment (defaults in parentheses, overridden by the tests): PCT (pct), TMUX (tmux),
# CT_ID (103), DEPLOY_SH (/opt/aulasvirtuales/infra/bin/deploy.sh),
# STATE_DIR (/var/lib/av-deploy-ci; log is <STATE_DIR>/<tag>.log), SESSION (av-deploy).
#
# The file can be sourced (the tests do it): main only runs when it is the main script.

PCT="${PCT:-pct}"
TMUX="${TMUX:-tmux}"
CT_ID="${CT_ID:-103}"
DEPLOY_SH="${DEPLOY_SH:-/opt/aulasvirtuales/infra/bin/deploy.sh}"
STATE_DIR="${STATE_DIR:-/var/lib/av-deploy-ci}"
SESSION="${SESSION:-av-deploy}"

# Function: err
# Prints an error message in Spanish to stderr.
err() {
  printf 'ERROR: %s\n' "$*" >&2
}

# Function: valid_tag
# Returns 0 only for exactly vMAJOR.MINOR.PATCH (digits only). Any other character, including
# a newline, makes it fail. LC_ALL=C: under a UTF-8 locale bash 3.2 would read ranges by locale order.
valid_tag() {
  local LC_ALL=C
  local t="$1" r dots rest a b c
  case "$t" in v*) r="${t#v}" ;; *) return 1 ;; esac
  case "$r" in ''|*[!0-9.]*) return 1 ;; esac
  dots="${r//[!.]/}"
  [ "${#dots}" -eq 2 ] || return 1
  a="${r%%.*}"; rest="${r#*.}"
  b="${rest%%.*}"; c="${rest#*.}"
  [ -n "$a" ] && [ -n "$b" ] && [ -n "$c" ]
}

# Function: valid_offset
# Returns 0 for a non-negative decimal integer of at most 12 digits.
valid_offset() {
  local LC_ALL=C
  case "$1" in ''|*[!0-9]*) return 1 ;; esac
  [ "${#1}" -le 12 ]
}

# Function: exit_status_of
# Prints the code of the last log line that starts with EXIT=, or nothing if there is none.
exit_status_of() {
  local line
  line="$(grep '^EXIT=' "$1" 2>/dev/null | tail -n 1 || true)"
  [ -n "$line" ] || return 0
  printf '%s\n' "${line#EXIT=}"
}

# Function: cmd_start
# Launches deploy.sh for <tag> in a detached tmux session with closed stdin and appends
# its output plus a final EXIT=<code> line to the tag's log.
cmd_start() {
  local tag="$1" mode="${2:-}" flag log cmd
  flag="--yes"
  [ "$mode" = "dry-run" ] && flag="--dry-run"
  if "$TMUX" has-session -t "$SESSION" 2>/dev/null; then
    err "ya hay un despliegue en marcha (sesión $SESSION)"
    return 3
  fi
  ( umask 077; mkdir -p "$STATE_DIR" ) || { err "no se pudo crear $STATE_DIR"; return 1; }
  chmod 700 "$STATE_DIR" || true
  log="$STATE_DIR/$tag.log"
  printf 'INICIO %s %s\n' "$tag" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" > "$log" || { err "no se pudo escribir $log"; return 1; }
  # Only validated values (tag by regex, flag constant) and operator-set constants go in; %q quotes them.
  cmd="$(printf '{ %q exec %q -- %q %q %s </dev/null; printf "\\nEXIT=%%s\\n" "$?"; } >> %q 2>&1' \
    "$PCT" "$CT_ID" "$DEPLOY_SH" "$tag" "$flag" "$log")"
  "$TMUX" new-session -d -s "$SESSION" "$cmd" || { err "no se pudo iniciar la sesión tmux"; return 1; }
  printf 'iniciado %s\n' "$tag"
}

# Function: cmd_poll
# Prints the log bytes from <offset> on and reports the state through the exit code.
# The log is read through a snapshot, so the printed bytes and the state always agree:
# on exit 10/11 the output always includes the EXIT= line.
cmd_poll() {
  local tag="$1" offset="$2" log snap st
  log="$STATE_DIR/$tag.log"
  if [ ! -f "$log" ]; then
    err "no hay registro para $tag"
    return 4
  fi
  snap="$(mktemp "${TMPDIR:-/tmp}/av-deploy-poll.XXXXXX")" || { err "no se pudo crear un archivo temporal"; return 1; }
  cp "$log" "$snap" || { rm -f "$snap"; err "no se pudo leer $log"; return 1; }
  st="$(exit_status_of "$snap")"
  if [ -z "$st" ] && ! "$TMUX" has-session -t "$SESSION" 2>/dev/null; then
    # The session may have just finished: take a fresh snapshot (it holds any new bytes).
    cp "$log" "$snap" || { rm -f "$snap"; err "no se pudo leer $log"; return 1; }
    st="$(exit_status_of "$snap")"
    if [ -z "$st" ]; then
      tail -c +$((10#$offset + 1)) "$snap"
      rm -f "$snap"
      return 12
    fi
  fi
  tail -c +$((10#$offset + 1)) "$snap"
  rm -f "$snap"
  [ -n "$st" ] || return 0
  if [ "$st" = "0" ]; then return 10; fi
  return 11
}

# Function: main
# Parses SSH_ORIGINAL_COMMAND, validates everything and only then runs an order.
main() {
  set -uo pipefail
  set -f
  local raw="${SSH_ORIGINAL_COMMAND:-}" words
  case "$raw" in
    *$'\n'*|*$'\r'*) err "orden no válida"; exit 2 ;;
  esac
  IFS=' ' read -r -a words <<< "$raw" || true
  local n="${#words[@]}"
  if [ "$n" -ge 1 ]; then
    case "${words[0]}" in
      start)
        if [ "$n" -ge 2 ] && [ "$n" -le 3 ] && valid_tag "${words[1]}" \
           && { [ "$n" -eq 2 ] || [ "${words[2]}" = "dry-run" ]; }; then
          cmd_start "${words[1]}" "${words[2]:-}"
          exit $?
        fi ;;
      poll)
        if [ "$n" -eq 3 ] && valid_tag "${words[1]}" && valid_offset "${words[2]}"; then
          cmd_poll "${words[1]}" "${words[2]}"
          exit $?
        fi ;;
    esac
  fi
  err "orden no válida; se espera: start vX.Y.Z [dry-run] | poll vX.Y.Z <desplazamiento>"
  exit 2
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  main "$@"
fi
