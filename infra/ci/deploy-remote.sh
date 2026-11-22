#!/usr/bin/env bash
# deploy-remote.sh: runner-side client that starts a deployment on the Proxmox host over SSH
# and follows it until it finishes. It speaks the protocol of av-deploy-ci.sh (the host's
# forced command): "start <tag> [dry-run]" once, then "poll <tag> <offset>" in a loop.
#
# Usage: deploy-remote.sh vX.Y.Z [dry-run]
#
# Environment (defaults in parentheses):
#   DEPLOY_SSH         required; the ssh command prefix, e.g. "ssh -i key -o ... root@host".
#                      It is expanded UNQUOTED on purpose so it splits into words; the remote
#                      order is always passed as ONE argument ("start v1.2.3" / "poll v1.2.3 0")
#                      and ssh joins its arguments with spaces into SSH_ORIGINAL_COMMAND.
#   POLL_SECONDS       (10)   pause between polls
#   MAX_WAIT_SECONDS   (2700) give up following after this long (the remote deploy keeps running)
#   SSH_FAILURES_MAX   (5)    consecutive ssh failures (exit 255) tolerated while polling
#   APPROVAL_WAIT_SECONDS   (1200) how long to wait for the operator's host-side approval (positive
#                      integer). While "start" answers 6 (no approval yet) it is retried every POLL_SECONDS.
#   APPROVAL_NOTICE_SECONDS (60)   at most one repeat of the server's approval message per this period
#                      (0 = show it on every refused attempt)
#
# Approval wait: only "start" exit 6 is retried; every other nonzero code (3 busy, 5 downgrade, 1,
# 255 ssh cut) fails at once as before. The wait ends at APPROVAL_WAIT_SECONDS of elapsed time OR after
# APPROVAL_WAIT_SECONDS refused attempts, whichever comes first: the attempt cap keeps the loop finite
# when POLL_SECONDS=0 (no pause, elapsed time barely moves). With POLL_SECONDS>=1 the time bound hits first.
#
# Exit codes: 0 only when the deployment finished with AV_DEPLOY_CI_EXIT=0; 1 for any other outcome;
# 2 for an invalid tag/argument or an empty DEPLOY_SSH. The server log is printed as it arrives.

set -uo pipefail
set -f

# Temp file that receives each poll's output; removed by the EXIT trap once it exists.
chunk=""

# Function: err
# Prints an error message in Spanish to stderr.
err() {
  printf 'ERROR: %s\n' "$*" >&2
}

# Function: valid_tag
# Returns 0 only for exactly vMAJOR.MINOR.PATCH (digits only); same rule as the host script.
# LC_ALL=C: under a UTF-8 locale bash 3.2 would read ranges by locale order.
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

# Function: valid_number
# Returns 0 for a non-negative decimal integer of at most 9 digits.
valid_number() {
  local LC_ALL=C
  case "$1" in ''|*[!0-9]*) return 1 ;; esac
  [ "${#1}" -le 9 ]
}

# Function: valid_positive
# Returns 0 for a decimal integer of at most 9 digits that is greater than zero.
valid_positive() {
  valid_number "$1" && [ "$((10#$1))" -gt 0 ]
}

# Function: main
# Validates the input, starts the remote deploy and polls it until it ends.
main() {
  local tag="${1:-}" mode="${2:-}"
  local poll_s="${POLL_SECONDS:-10}" max_wait="${MAX_WAIT_SECONDS:-2700}" max_fail="${SSH_FAILURES_MAX:-5}"
  # "-" (not ":-") on purpose: a set-but-empty value must be rejected, not silently defaulted.
  local appr_wait="${APPROVAL_WAIT_SECONDS-1200}" notice_s="${APPROVAL_NOTICE_SECONDS-60}"

  if [ "$#" -lt 1 ] || [ "$#" -gt 2 ] || ! valid_tag "$tag"; then
    err "uso: deploy-remote.sh vX.Y.Z [dry-run]"
    return 2
  fi
  if [ -n "$mode" ] && [ "$mode" != "dry-run" ]; then
    err "el segundo argumento solo puede ser dry-run"
    return 2
  fi
  if [ -z "${DEPLOY_SSH:-}" ]; then
    err "falta la variable DEPLOY_SSH (prefijo del comando ssh)"
    return 2
  fi
  if ! valid_number "$poll_s" || ! valid_number "$max_wait" || ! valid_number "$max_fail"; then
    err "POLL_SECONDS, MAX_WAIT_SECONDS y SSH_FAILURES_MAX deben ser enteros no negativos"
    return 2
  fi

  if ! valid_positive "$appr_wait"; then
    err "APPROVAL_WAIT_SECONDS debe ser un entero positivo"
    return 2
  fi
  if ! valid_number "$notice_s"; then
    err "APPROVAL_NOTICE_SECONDS debe ser un entero no negativo"
    return 2
  fi

  chunk="$(mktemp "${TMPDIR:-/tmp}/deploy-remote.XXXXXX")" || { err "no se pudo crear un archivo temporal"; return 1; }
  # chunk lives at script scope on purpose: the EXIT trap runs after main returns, when a local would be gone.
  trap 'rm -f "${chunk:-}"' EXIT

  local order="start $tag" rc attempts=0 waited_from="$SECONDS" last_notice="" last_msg=""
  [ -n "$mode" ] && order="start $tag dry-run"
  while :; do
    rc=0
    # stdout of start goes to the job log; its stderr is captured to decide whether to show it.
    # shellcheck disable=SC2086  # DEPLOY_SSH is a command prefix: word splitting is intended.
    $DEPLOY_SSH "$order" >&2 2>"$chunk" || rc=$?
    if [ "$rc" -ne 6 ]; then
      cat "$chunk" >&2
      break
    fi

    # Exit 6: the operator has not approved yet. Keep the server's message (it carries the exact command).
    attempts=$((attempts + 1))
    last_msg="$(cat "$chunk")"
    if [ -z "$last_notice" ] || [ $((SECONDS - last_notice)) -ge "$notice_s" ]; then
      printf '%s\n' "$last_msg" >&2
      last_notice="$SECONDS"
    fi
    if [ $((SECONDS - waited_from)) -ge "$appr_wait" ] || [ "$attempts" -ge "$appr_wait" ]; then
      printf '%s\n' "$last_msg" >&2
      err "el despliegue de $tag no se inició: no hubo aprobación del operador en ${appr_wait}s. Aprueba en el servidor (approve $tag, con el comando de arriba) y pulsa «Re-run failed jobs» para reintentar; no hay nada que detener en el servidor"
      return 1
    fi
    sleep "$poll_s"
  done

  if [ "$rc" -ne 0 ]; then
    if [ "$rc" -eq 3 ]; then
      err "el servidor ya tiene un despliegue en marcha; no se inició otro"
    elif [ "$rc" -eq 5 ]; then
      err "el servidor rechazó $tag: es anterior a la versión en producción; volver atrás se hace a mano con rollback.sh (docs/deploy.md §6.5)"
    elif [ "$rc" -eq 255 ]; then
      err "ssh se cortó al iniciar $tag: el despliegue PUEDE haberse iniciado. Revisa el servidor antes de reintentar (tmux -L av-deploy-ci ls; registro en /var/lib/av-deploy-ci/$tag.log)"
    else
      err "no se pudo iniciar el despliegue de $tag (ssh/start devolvió $rc)"
    fi
    return 1
  fi

  local offset=0 fails=0 got started="$SECONDS"
  while :; do
    rc=0
    # shellcheck disable=SC2086
    $DEPLOY_SSH "poll $tag $offset" > "$chunk" || rc=$?
    # Print what arrived and advance by its byte count, whatever the code was.
    got="$(wc -c < "$chunk" | tr -d ' ')"
    if [ "$got" -gt 0 ]; then
      cat "$chunk"
      offset=$((offset + got))
    fi

    case "$rc" in
      10)
        printf 'Despliegue de %s terminado correctamente.\n' "$tag" >&2
        return 0 ;;
      11)
        err "el despliegue de $tag terminó con error. Si fue por una migración incompatible (breaking), se despliega a mano: ver docs/deploy.md §6.5"
        return 1 ;;
      12)
        err "la sesión del despliegue de $tag desapareció en el servidor sin dejar AV_DEPLOY_CI_EXIT=; revisa el servidor a mano (registro en /var/lib/av-deploy-ci/$tag.log)"
        return 1 ;;
      0)
        fails=0 ;;
      255)
        fails=$((fails + 1))
        if [ "$fails" -gt "$max_fail" ]; then
          err "ssh falló $fails veces seguidas; se deja de sondear. El despliegue puede seguir en marcha en el servidor"
          return 1
        fi
        err "ssh falló (255), intento $fails de $max_fail; se reintenta" ;;
      *)
        err "el sondeo devolvió un código inesperado ($rc); el despliegue puede seguir en marcha en el servidor"
        return 1 ;;
    esac

    if [ $((SECONDS - started)) -ge "$max_wait" ]; then
      err "tiempo máximo de espera agotado (${max_wait}s); el despliegue puede seguir en marcha en el servidor (no se intenta detenerlo)"
      return 1
    fi
    sleep "$poll_s"
  done
}

main "$@"
exit $?
