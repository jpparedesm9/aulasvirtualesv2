#!/usr/bin/env bash
# av-deploy-ci.sh: forced command for the GitHub Actions deploy key on the Proxmox host.
#
# The key's authorized_keys entry (script installed on the Proxmox host itself, outside the repo
# clone, because it calls pct exec) looks like
#   command="/usr/local/sbin/av-deploy-ci.sh",restrict ssh-ed25519 AAAA...
# so sshd runs this script for every connection and puts what the runner asked for in
# SSH_ORIGINAL_COMMAND. Only two orders exist for the key:
#
#   start vX.Y.Z [dry-run]      launch deploy.sh in a detached tmux session; prints "iniciado <tag>"
#   poll  vX.Y.Z <offset>       print the log bytes from <offset> (base 0) and report the state
#
# A real start (not a dry run) also needs a one-use approval that the operator creates from an
# interactive session on the host, by hand (admin mode, command-line arguments only):
#
#   /usr/local/sbin/av-deploy-ci.sh approve vX.Y.Z [minutes]
#
# Admin mode exists only when SSH_ORIGINAL_COMMAND is UNDEFINED and there is at least one
# argument; when it is defined (even empty) the arguments are ignored, so the CI key, whose
# command= is fixed and carries no arguments, can never create an approval. In admin mode only
# "approve" is accepted; anything else exits 2. The approval is the file
# <APPROVALS_DIR>/<tag> (directory 700, file 600) holding one line: the expiry as Unix seconds.
# minutes is an integer from 1 to 240 (default 60). It is deleted only after the tmux session was
# created, so a rejected start (5, 3, 1) never burns it.
#
# Exit codes: 0 ok / still running, 2 invalid order or arguments, 3 a deploy is already running,
# 4 no log for that tag, 5 (start only, never a dry run) the tag is OLDER than the version running
# in the container (going back is done by hand with rollback.sh), 6 (start only, never a dry run)
# there is no valid approval for that tag (missing, expired or malformed); for poll also 10
# finished with AV_DEPLOY_CI_EXIT=0, 11 finished with another code, 12 no AV_DEPLOY_CI_EXIT= line
# and the tmux session is gone. The log always ends with the unique marker line
# AV_DEPLOY_CI_EXIT=<n>; plain "EXIT=" lines in the deploy's own output mean nothing.
#
# Environment (defaults in parentheses, overridden by the tests): PCT (pct), TMUX_BIN (tmux),
# CT_ID (103), DEPLOY_SH (/opt/aulasvirtuales/infra/bin/deploy.sh),
# STATE_DIR (/var/lib/av-deploy-ci; log is <STATE_DIR>/<tag>.log), SESSION (av-deploy),
# APPROVALS_DIR (<STATE_DIR>/approvals).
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
APPROVALS_DIR="${APPROVALS_DIR:-$STATE_DIR/approvals}"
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

# Function: valid_minutes
# Returns 0 for an integer from 1 to 240 written with 1 to 4 digits and nothing else (no sign,
# no spaces, no newline).
valid_minutes() {
  local LC_ALL=C
  case "$1" in ''|*[!0-9]*) return 1 ;; esac
  [ "${#1}" -le 4 ] || return 1
  [ $((10#$1)) -ge 1 ] && [ $((10#$1)) -le 240 ]
}

# Function: now_epoch
# Prints the current time in Unix seconds. The only place that reads the clock for approvals, so
# the tests can redefine it after sourcing this file.
now_epoch() {
  date +%s
}

# Function: format_epoch
# Prints <epoch> ($1) as a UTC date, using GNU date (-d @) or BSD date (-r); falls back to the
# bare number when neither works.
format_epoch() {
  date -u -d "@$1" +%Y-%m-%dT%H:%M:%SZ 2>/dev/null \
    || date -u -r "$1" +%Y-%m-%dT%H:%M:%SZ 2>/dev/null \
    || printf '%s\n' "$1"
}

# Function: approval_file
# Prints the path of the approval file for the valid tag $1.
approval_file() {
  printf '%s/%s\n' "$APPROVALS_DIR" "$1"
}

# Function: approval_valid
# Returns 0 only when the approval file of tag $1 exists, holds a single line of 1 to 12 digits and
# that expiry is still in the future. Missing, malformed or expired all return 1.
approval_valid() {
  local LC_ALL=C f line extra now
  f="$(approval_file "$1")"
  [ -f "$f" ] || return 1
  { IFS= read -r line || true; IFS= read -r extra && return 1; } < "$f"
  case "$line" in ''|*[!0-9]*) return 1 ;; esac
  [ "${#line}" -le 12 ] || return 1
  now="$(now_epoch)"
  case "$now" in ''|*[!0-9]*) return 1 ;; esac
  [ $((10#$line)) -gt $((10#$now)) ]
}

# Function: cmd_approve
# Creates the one-use approval for tag $1 lasting $2 minutes (default 60). The directory is 700
# and the file 600; the file is written to a temporary name in the same directory and moved
# into place, so a reader never sees half a line. Prints "aprobada <tag> hasta <UTC date>".
cmd_approve() {
  local tag="$1" minutes="${2:-60}" expiry tmp
  expiry=$(( $(now_epoch) + 10#$minutes * 60 ))
  ( umask 077; mkdir -p "$APPROVALS_DIR" ) || { err "no se pudo crear $APPROVALS_DIR"; return 1; }
  chmod 700 "$APPROVALS_DIR" || true
  tmp="$(umask 077; mktemp "$APPROVALS_DIR/.tmp.XXXXXX")" || { err "no se pudo crear un archivo temporal en $APPROVALS_DIR"; return 1; }
  printf '%s\n' "$expiry" > "$tmp" && chmod 600 "$tmp" && mv -f "$tmp" "$(approval_file "$tag")" \
    || { rm -f "$tmp"; err "no se pudo guardar la aprobación de $tag"; return 1; }
  printf 'aprobada %s hasta %s\n' "$tag" "$(format_epoch "$expiry")"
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
# Before that guard a real start needs a valid operator approval for the tag (see the header);
# without it it returns 6. The approval is consumed only once the tmux session exists, so the
# rejections 5, 3 and 1 leave it in place. A dry run neither needs nor consumes it.
cmd_start() {
  local tag="$1" mode="${2:-}" flag log cmd running
  flag="--yes"
  [ "$mode" = "dry-run" ] && flag="--dry-run"
  if [ "$mode" != "dry-run" ]; then
    if ! approval_valid "$tag"; then
      err "falta una aprobación vigente para $tag; el operador debe ejecutar en el host: /usr/local/sbin/av-deploy-ci.sh approve $tag"
      return 6
    fi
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
  if [ "$mode" != "dry-run" ]; then
    rm -f "$(approval_file "$tag")" || err "no se pudo borrar la aprobación de $tag; bórrala a mano"
  fi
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
  # Admin mode: SSH_ORIGINAL_COMMAND undefined (not merely empty) and at least one argument.
  # sshd defines it whenever the client sent a command, so the CI key never gets here.
  if [ -z "${SSH_ORIGINAL_COMMAND+x}" ] && [ "$#" -ge 1 ]; then
    if [ "$1" = "approve" ] && [ "$#" -ge 2 ] && [ "$#" -le 3 ] && valid_tag "$2" \
       && { [ "$#" -eq 2 ] || valid_minutes "$3"; }; then
      cmd_approve "$2" "${3:-60}"
      exit $?
    fi
    err "orden de administración no válida; se espera: approve vX.Y.Z [minutos (1 a 240)]"
    exit 2
  fi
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
