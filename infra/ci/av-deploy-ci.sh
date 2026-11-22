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
# 4 no log for that tag, 5 (start only, never a dry run) the tag is OLDER than the version running
# in the container (going back is done by hand with rollback.sh); for poll also 10 finished with
# AV_DEPLOY_CI_EXIT=0, 11 finished with another code, 12 no AV_DEPLOY_CI_EXIT= line and the tmux
# session is gone. The log always ends with the unique marker line AV_DEPLOY_CI_EXIT=<n>; plain
# "EXIT=" lines in the deploy's own output mean nothing.
#
# Environment (defaults in parentheses, overridden by the tests): PCT (pct), TMUX_BIN (tmux),
# CT_ID (103), DEPLOY_SH (/opt/aulasvirtuales/infra/bin/deploy.sh),
# STATE_DIR (/var/lib/av-deploy-ci; log is <STATE_DIR>/<tag>.log), SESSION (av-deploy).
# Every tmux call uses its own private server (-L av-deploy-ci -f /dev/null), so the operator's
# own tmux sessions and ~/.tmux.conf never interfere, and addresses the session with an exact
# match (-t =<SESSION>).
#
# The file can be sourced (the tests do it): main only runs when it is the main script.

PCT="${PCT:-pct}"
TMUX_BIN="${TMUX_BIN:-tmux}"
CT_ID="${CT_ID:-103}"
DEPLOY_SH="${DEPLOY_SH:-/opt/aulasvirtuales/infra/bin/deploy.sh}"
STATE_DIR="${STATE_DIR:-/var/lib/av-deploy-ci}"
SESSION="${SESSION:-av-deploy}"
TMUX_SERVER="av-deploy-ci"
ENV_FILE="/opt/aulasvirtuales-env/.env"

# Function: av_tmux
# Runs tmux on the private av-deploy-ci server without reading any config file.
av_tmux() {
  "$TMUX_BIN" -L "$TMUX_SERVER" -f /dev/null "$@"
}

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
# Prints the code of the last log line that starts with AV_DEPLOY_CI_EXIT=, or nothing if there is none.
exit_status_of() {
  local line
  line="$(grep '^AV_DEPLOY_CI_EXIT=' "$1" 2>/dev/null | tail -n 1 || true)"
  [ -n "$line" ] || return 0
  printf '%s\n' "${line#AV_DEPLOY_CI_EXIT=}"
}

# Function: version_lt
# Returns 0 when vA.B.C ($1) sorts strictly before vD.E.F ($2) by numeric components. Both must
# already be valid tags. Pure bash on purpose: GNU "sort -V" does not exist on BSD/macOS. A
# component longer than 9 digits makes it return 1 (not older), which skips the guard.
version_lt() {
  local LC_ALL=C a b a1 a2 a3 b1 b2 b3 x y
  a="${1#v}"; b="${2#v}"
  IFS=. read -r a1 a2 a3 <<< "$a"
  IFS=. read -r b1 b2 b3 <<< "$b"
  for x in "$a1" "$a2" "$a3" "$b1" "$b2" "$b3"; do
    [ "${#x}" -le 9 ] || return 1
  done
  for x in "$a1:$b1" "$a2:$b2" "$a3:$b3"; do
    y="${x#*:}"; x="${x%%:*}"
    [ $((10#$x)) -lt $((10#$y)) ] && return 0
    [ $((10#$x)) -gt $((10#$y)) ] && return 1
  done
  return 1
}

# Function: running_version
# Prints the APP_VERSION of the container's .env, or nothing if it cannot be read.
running_version() {
  "$PCT" exec "$CT_ID" -- sed -n 's/^APP_VERSION=//p' "$ENV_FILE" </dev/null 2>/dev/null || true
}

# Function: cmd_start
# Launches deploy.sh for <tag> in a detached tmux session with closed stdin and appends
# its output plus a final AV_DEPLOY_CI_EXIT=<code> line to the tag's log.
# A real (non dry-run) start first refuses to go back: when the container runs a vX.Y.Z
# version newer than <tag> it returns 5 before touching the log or tmux. Equal is allowed
# (redeploy after a failed run). The check is skipped when the running version is "latest"
# (first deploy), empty, unparseable, or cannot be read: it is a guard against mistakes,
# not a gate that may block a deployment because of a read problem.
cmd_start() {
  local tag="$1" mode="${2:-}" flag log cmd running
  flag="--yes"
  [ "$mode" = "dry-run" ] && flag="--dry-run"
  if [ "$mode" != "dry-run" ]; then
    running="$(running_version)"
    if valid_tag "$running" && version_lt "$tag" "$running"; then
      err "la etiqueta $tag es anterior a la versión en producción ($running); volver atrás se hace a mano con rollback.sh"
      return 5
    fi
  fi
  if av_tmux has-session -t "=$SESSION" 2>/dev/null; then
    err "ya hay un despliegue en marcha (sesión $SESSION)"
    return 3
  fi
  ( umask 077; mkdir -p "$STATE_DIR" ) || { err "no se pudo crear $STATE_DIR"; return 1; }
  chmod 700 "$STATE_DIR" || true
  log="$STATE_DIR/$tag.log"
  printf 'INICIO %s %s\n' "$tag" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" > "$log" || { err "no se pudo escribir $log"; return 1; }
  # Only validated values (tag by regex, flag constant) and operator-set constants go in; %q quotes them.
  cmd="$(printf '{ %q exec %q -- %q %q %s </dev/null; printf "\\nAV_DEPLOY_CI_EXIT=%%s\\n" "$?"; } >> %q 2>&1' \
    "$PCT" "$CT_ID" "$DEPLOY_SH" "$tag" "$flag" "$log")"
  av_tmux new-session -d -s "$SESSION" "$cmd" || { err "no se pudo iniciar la sesión tmux"; return 1; }
  printf 'iniciado %s\n' "$tag"
}

# Function: cmd_poll
# Prints the log bytes from <offset> on and reports the state through the exit code.
# The log is read through a snapshot, so the printed bytes and the state always agree:
# on exit 10/11 the output always includes the AV_DEPLOY_CI_EXIT= line.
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
  if [ -z "$st" ] && ! av_tmux has-session -t "=$SESSION" 2>/dev/null; then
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
