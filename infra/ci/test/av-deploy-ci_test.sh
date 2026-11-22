#!/usr/bin/env bash
# Pruebas de infra/ci/av-deploy-ci.sh (la orden forzada del host). No necesitan Proxmox ni red:
#   bash infra/ci/test/av-deploy-ci_test.sh        (requiere bash)
#
# Un arnés común (directorio temporal, `pct` y `tmux` falsos, `deploy.sh` falso) sirve a todos
# los escenarios; los de la Tarea 2 (cliente del runner) se añaden DEBAJO de los de la Tarea 1 y
# antes del resumen final.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CI_DIR="$(dirname "$HERE")"
SCRIPT="$CI_DIR/av-deploy-ci.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# Todos los escenarios corren con un locale UTF-8 (el de una terminal normal de Mac): con él, en bash 3.2,
# los rangos como [a-z] siguen el orden del locale y un validador sin LC_ALL=C aceptaría mayúsculas o
# letras acentuadas. Se usa el primero que exista.
TEST_LOCALE=""
if command -v locale >/dev/null 2>&1; then
  LOCALES="$(locale -a 2>/dev/null || true)"
  for l in en_US.UTF-8 en_US.utf8 C.UTF-8 C.utf8; do
    case "
$LOCALES
" in *"
$l
"*) TEST_LOCALE="$l"; break ;; esac
  done
else
  TEST_LOCALE=C.UTF-8
fi
[ -n "$TEST_LOCALE" ] || echo "aviso: no hay ningún locale UTF-8 instalado; los escenarios corren con el locale del entorno" >&2
if [ -n "$TEST_LOCALE" ]; then export LC_ALL="$TEST_LOCALE"; fi

PASS=0
FAILS=0
t() { # t "descripción" comando...
  local desc="$1"; shift
  if "$@" >/dev/null 2>&1; then
    echo "PASS: $desc"; PASS=$((PASS + 1))
  else
    echo "FAIL: $desc"; FAILS=$((FAILS + 1))
  fi
}

# --- el arnés: pct, tmux y deploy.sh falsos ----------------------------------------------------
FAKE="$TMP/fake"; mkdir -p "$FAKE"
PCT_LOG="$TMP/pct.calls"
PCT_READ_LOG="$TMP/pct-read.calls"
TMUX_LOG="$TMP/tmux.calls"
MARK="$TMP/session.mark"
OUT="$TMP/out"
ERR="$TMP/err"

# pct falso: anota los argumentos y ejecuta lo que sigue a `--` (la entrada estándar pasa tal cual).
cat > "$FAKE/pct" <<'STUB'
#!/usr/bin/env bash
# The downgrade guard's read of the running version (`sed -n ... .env`) goes to its own log and is
# answered from FAKE_APP_VERSION (nothing when unset) or fails with FAKE_PCT_READ_FAIL=1.
case " $* " in
  *" -- sed "*)
    echo "$*" >> "$PCT_READ_LOG"
    [ -z "${FAKE_PCT_READ_FAIL:-}" ] || exit 1
    [ -z "${FAKE_APP_VERSION:-}" ] || printf '%s\n' "$FAKE_APP_VERSION"
    exit 0 ;;
esac
echo "$*" >> "$PCT_LOG"
while [ "$#" -gt 0 ] && [ "$1" != "--" ]; do shift; done
shift
exec "$@"
STUB
# tmux falso: has-session según la marca; new-session crea la marca, ejecuta la orden con `sh -c`
# de forma síncrona y la borra (salvo FAKE_TMUX_HANG=1, que la deja puesta: sesión «en marcha»).
cat > "$FAKE/tmux" <<'STUB'
#!/usr/bin/env bash
echo "$*" >> "$TMUX_LOG"
# Accept and ignore the private-server options (-L <name> -f <file>); the target's "=" prefix
# (exact session match) is ignored too.
while [ "${1:-}" = "-L" ] || [ "${1:-}" = "-f" ]; do shift 2; done
case "${1:-}" in
  has-session)
    # FAKE_TMUX_FINISH_LOG=<log>: the deploy finishes right now, between poll's two reads.
    if [ -n "${FAKE_TMUX_FINISH_LOG:-}" ] && [ -e "$MARK" ]; then
      printf 'ultimos-bytes\nAV_DEPLOY_CI_EXIT=0\n' >> "$FAKE_TMUX_FINISH_LOG"; rm -f "$MARK"; exit 1
    fi
    [ -e "$MARK" ] ;;
  new-session)
    [ "${2:-}" = "-d" ] && [ "${3:-}" = "-s" ] || exit 1
    [ -z "${FAKE_TMUX_NEW_FAIL:-}" ] || exit 1
    : > "$MARK"
    if [ -z "${FAKE_TMUX_HANG:-}" ]; then
      sh -c "$5" || true
      rm -f "$MARK"
    fi ;;
  *) exit 1 ;;
esac
STUB
# deploy.sh falso: escribe sus argumentos; FAKE_DEPLOY_ASK=1 lee una línea de la entrada
# (con la entrada cerrada falla); sale con FAKE_DEPLOY_EXIT.
cat > "$FAKE/deploy.sh" <<'STUB'
#!/usr/bin/env bash
if [ -n "${FAKE_DEPLOY_NONL:-}" ]; then printf 'sin-salto-final'; exit "${FAKE_DEPLOY_EXIT:-0}"; fi
echo "deploy-falso args: $*"
if [ -n "${FAKE_DEPLOY_OUT_EXIT:-}" ]; then printf 'EXIT=99\nEXIT=0\n'; fi
if [ -n "${FAKE_DEPLOY_ASK:-}" ]; then
  read -r _ans || { echo "deploy-falso: entrada cerrada" >&2; exit 9; }
fi
exit "${FAKE_DEPLOY_EXIT:-0}"
STUB
chmod +x "$FAKE/pct" "$FAKE/tmux" "$FAKE/deploy.sh"

export PCT="$FAKE/pct" TMUX_BIN="$FAKE/tmux" CT_ID=103 DEPLOY_SH="$FAKE/deploy.sh"
export STATE_DIR="$TMP/state" SESSION=av-deploy
export PCT_LOG PCT_READ_LOG TMUX_LOG MARK

reset() { rm -rf "$STATE_DIR" "$PCT_LOG" "$PCT_READ_LOG" "$TMUX_LOG" "$MARK" "$OUT" "$ERR"; unset FAKE_APP_VERSION FAKE_PCT_READ_FAIL FAKE_DEPLOY_OUT_EXIT FAKE_TMUX_HANG FAKE_DEPLOY_EXIT FAKE_DEPLOY_ASK FAKE_DEPLOY_NONL FAKE_TMUX_FINISH_LOG FAKE_TMUX_NEW_FAIL; }

# runci <orden>: ejecuta el script con SSH_ORIGINAL_COMMAND=<orden>; deja RC, $OUT y $ERR.
RC=0
runci() {
  RC=0
  SSH_ORIGINAL_COMMAND="$1" bash "$SCRIPT" >"$OUT" 2>"$ERR" || RC=$?
}
# runci_unset: igual, pero sin SSH_ORIGINAL_COMMAND en el entorno.
runci_unset() {
  RC=0
  env -u SSH_ORIGINAL_COMMAND bash "$SCRIPT" >"$OUT" 2>"$ERR" || RC=$?
}
# runadmin <args>...: admin mode, i.e. command-line arguments and no SSH_ORIGINAL_COMMAND at all.
runadmin() {
  RC=0
  env -u SSH_ORIGINAL_COMMAND bash "$SCRIPT" "$@" >"$OUT" 2>"$ERR" || RC=$?
}
# grant <tag> [seconds]: harness helper that leaves a valid one-use approval (default: +1 hour).
grant() {
  mkdir -p "$STATE_DIR/approvals"
  printf '%s\n' "$(( $(date +%s) + ${2:-3600} ))" > "$STATE_DIR/approvals/$1"
}
approval_gone() { [ ! -e "$STATE_DIR/approvals/$1" ]; }
last_line() { tail -n 1 "$STATE_DIR/$1.log"; }
no_calls() { [ ! -s "$PCT_LOG" ] && [ ! -s "$TMUX_LOG" ]; }

# --- escenarios de la Tarea 1: av-deploy-ci.sh --------------------------------------------------
t "el script existe y pasa bash -n" bash -n "$SCRIPT"

sc_valid_tag() {
  # shellcheck disable=SC1090
  ( source "$SCRIPT"
    valid_tag v1.2.3 && valid_tag v10.0.12 || exit 1
    valid_tag v1.2 && exit 1
    valid_tag 1.2.3 && exit 1
    valid_tag V1.2.3 && exit 1
    valid_tag 'v1.2.3;id' && exit 1
    valid_tag 'v1.2.3 x' && exit 1
    valid_tag "$(printf 'v1.2.3\nv1.2.4')" && exit 1
    valid_tag $'v1.2.3\n' && exit 1
    valid_tag '' && exit 1
    exit 0 )
}
t "valid_tag acepta vX.Y.Z y rechaza el resto (también con salto de línea)" sc_valid_tag

sc_start_ok() {
  reset; grant v2.19.0
  runci "start v2.19.0"
  [ "$RC" -eq 0 ] || return 1
  [ "$(cat "$OUT")" = "iniciado v2.19.0" ] || return 1
  [ "$(last_line v2.19.0)" = "AV_DEPLOY_CI_EXIT=0" ] || return 1
  grep -q '^INICIO v2.19.0 ' "$STATE_DIR/v2.19.0.log" || return 1
  grep -q 'deploy-falso args: v2.19.0 --yes' "$STATE_DIR/v2.19.0.log" || return 1
  [ "$(cat "$PCT_LOG")" = "exec 103 -- $DEPLOY_SH v2.19.0 --yes" ] || return 1
  [ "$(stat -c %a "$STATE_DIR" 2>/dev/null || stat -f %Lp "$STATE_DIR")" = "700" ]
}
t "start v2.19.0: exit 0, 'iniciado', registro termina en AV_DEPLOY_CI_EXIT=0, llamada con --yes, STATE_DIR 700" sc_start_ok

sc_start_dry() {
  reset
  runci "start v2.19.0 dry-run"
  [ "$RC" -eq 0 ] || return 1
  [ "$(cat "$PCT_LOG")" = "exec 103 -- $DEPLOY_SH v2.19.0 --dry-run" ] || return 1
  ! grep -q -- '--yes' "$PCT_LOG"
}
t "start ... dry-run: la llamada lleva --dry-run y no --yes" sc_start_dry

sc_start_exit7() {
  reset
  export FAKE_DEPLOY_EXIT=7
  grant v2.19.0
  runci "start v2.19.0"
  [ "$RC" -eq 0 ] || return 1
  [ "$(last_line v2.19.0)" = "AV_DEPLOY_CI_EXIT=7" ]
}
t "start con deploy que sale 7: el registro termina en AV_DEPLOY_CI_EXIT=7" sc_start_exit7

sc_start_closed_stdin() {
  reset
  export FAKE_DEPLOY_ASK=1
  grant v2.19.0
  runci "start v2.19.0"
  [ "$RC" -eq 0 ] || return 1
  case "$(last_line v2.19.0)" in AV_DEPLOY_CI_EXIT=0) return 1 ;; AV_DEPLOY_CI_EXIT=?*) return 0 ;; *) return 1 ;; esac
}
t "start: el deploy que pregunta ve la entrada cerrada y el registro termina en AV_DEPLOY_CI_EXIT!=0" sc_start_closed_stdin

sc_start_busy() {
  reset
  mkdir -p "$STATE_DIR"
  printf 'registro anterior\nAV_DEPLOY_CI_EXIT=0\n' > "$STATE_DIR/v2.19.0.log"
  grant v2.19.0
  before="$(cksum < "$STATE_DIR/v2.19.0.log")"
  : > "$MARK"
  runci "start v2.19.0"
  [ "$RC" -eq 3 ] || return 1
  [ "$before" = "$(cksum < "$STATE_DIR/v2.19.0.log")" ] || return 1
  [ ! -s "$PCT_LOG" ]
}
t "start con sesión en marcha: exit 3 y el registro anterior no cambia" sc_start_busy

sc_poll_done_ok() {
  reset; grant v2.19.0
  runci "start v2.19.0"
  runci "poll v2.19.0 0"
  [ "$RC" -eq 10 ] || return 1
  grep -q 'deploy-falso args' "$OUT"
}
t "poll tras deploy exitoso: exit 10 y la salida trae el texto del deploy" sc_poll_done_ok

sc_poll_done_fail() {
  reset
  export FAKE_DEPLOY_EXIT=7
  grant v2.19.0
  runci "start v2.19.0"
  runci "poll v2.19.0 0"
  [ "$RC" -eq 11 ]
}
t "poll tras EXIT=7: exit 11" sc_poll_done_fail

sc_poll_running() {
  reset; grant v2.19.0
  export FAKE_TMUX_HANG=1
  runci "start v2.19.0"
  runci "poll v2.19.0 0"
  [ "$RC" -eq 0 ]
}
t "poll con sesión viva y sin AV_DEPLOY_CI_EXIT=: exit 0 (en marcha)" sc_poll_running

sc_poll_vanished() {
  reset; grant v2.19.0
  export FAKE_TMUX_HANG=1
  runci "start v2.19.0"
  rm -f "$MARK"
  runci "poll v2.19.0 0"
  [ "$RC" -eq 12 ]
}
t "poll sin sesión y sin AV_DEPLOY_CI_EXIT=: exit 12" sc_poll_vanished

sc_poll_offset() {
  reset; grant v2.19.0
  runci "start v2.19.0"
  size="$(wc -c < "$STATE_DIR/v2.19.0.log" | tr -d ' ')"
  n=10
  runci "poll v2.19.0 $n"
  [ "$RC" -eq 10 ] || return 1
  [ "$(wc -c < "$OUT" | tr -d ' ')" -eq $((size - n)) ] || return 1
  runci "poll v2.19.0 $size"
  [ "$RC" -eq 10 ] && [ ! -s "$OUT" ] || return 1
  runci "poll v2.19.0 $((size + 500))"
  [ "$RC" -eq 10 ] && [ ! -s "$OUT" ]
}
t "poll con desplazamiento: devuelve solo los bytes posteriores (vacío si N >= tamaño)" sc_poll_offset

sc_poll_no_log() {
  reset
  runci "poll v2.19.0 0"
  [ "$RC" -eq 4 ]
}
t "poll sin registro: exit 4" sc_poll_no_log

sc_poll_bad_offset() {
  reset; grant v2.19.0
  runci "start v2.19.0"
  local o
  for o in -1 abc "" 1.5 "0x10"; do
    runci "poll v2.19.0 $o"
    [ "$RC" -eq 2 ] || return 1
  done
}
t "poll con desplazamiento -1 / abc / vacío / 1.5 / 0x10: exit 2" sc_poll_bad_offset

sc_bad_commands() {
  local c
  for c in "ls" "start" "poll v2.19.0" "" "start v1.2" "start v2.19.0 otra" "start v2.19.0 dry-run extra" \
           "poll v2.19.0 0 extra" "poll v1.2 0" "stop v2.19.0" "start v2.19.0;id" "start v2.19.0 ; id" \
           "$(printf 'start v2.19.0\nls')" "start V2.19.0"; do
    reset
    runci "$c"
    [ "$RC" -eq 2 ] || { echo "orden '$c' dio $RC" >&2; return 1; }
    no_calls || { echo "orden '$c' invocó pct/tmux" >&2; return 1; }
    [ ! -e "$STATE_DIR" ] || { echo "orden '$c' creó STATE_DIR" >&2; return 1; }
  done
  reset
  runci_unset
  [ "$RC" -eq 2 ] && no_calls
}
t "órdenes no válidas o SSH_ORIGINAL_COMMAND ausente: exit 2 sin invocar pct/tmux" sc_bad_commands

sc_nonl() {
  reset; grant v2.19.0
  export FAKE_DEPLOY_NONL=1
  runci "start v2.19.0"
  runci "poll v2.19.0 0"
  [ "$RC" -eq 10 ] || return 1
  reset
  export FAKE_DEPLOY_NONL=1 FAKE_DEPLOY_EXIT=7
  grant v2.19.0
  runci "start v2.19.0"
  runci "poll v2.19.0 0"
  [ "$RC" -eq 11 ] && [ "$(tail -n 1 "$OUT")" = "AV_DEPLOY_CI_EXIT=7" ]
}
t "deploy sin salto de línea final: AV_DEPLOY_CI_EXIT= va en su propia línea (poll 10 / 11)" sc_nonl

sc_snapshot() {
  reset; grant v2.19.0
  export FAKE_TMUX_HANG=1
  runci "start v2.19.0"
  size="$(wc -c < "$STATE_DIR/v2.19.0.log" | tr -d ' ')"
  # The deploy finishes between poll's first read and its session check.
  export FAKE_TMUX_FINISH_LOG="$STATE_DIR/v2.19.0.log"
  runci "poll v2.19.0 $size"
  [ "$RC" -eq 10 ] || return 1
  [ "$(tail -n 1 "$OUT")" = "AV_DEPLOY_CI_EXIT=0" ] || return 1
  [ "$(wc -c < "$OUT" | tr -d ' ')" -eq $(( $(wc -c < "$STATE_DIR/v2.19.0.log" | tr -d ' ') - size )) ]
}
t "poll: si el deploy termina entre lecturas, la salida incluye los últimos bytes y AV_DEPLOY_CI_EXIT=" sc_snapshot

sc_guard_downgrade_refused() {
  reset
  export FAKE_APP_VERSION=v2.19.0
  grant v2.18.5
  runci "start v2.18.5"
  [ "$RC" -eq 5 ] || return 1
  grep -q 'v2.18.5' "$ERR" && grep -q 'v2.19.0' "$ERR" && grep -q 'rollback.sh' "$ERR" || return 1
  # STATE_DIR now exists (the harness grant created approvals/); the log must not.
  [ ! -s "$PCT_LOG" ] && [ ! -s "$TMUX_LOG" ] && [ ! -e "$STATE_DIR/v2.18.5.log" ] || return 1
  # Numeric (not lexical) order: v2.9.0 < v2.10.0.
  export FAKE_APP_VERSION=v2.10.0
  grant v2.9.0
  runci "start v2.9.0"
  [ "$RC" -eq 5 ]
}
t "guarda: etiqueta anterior a la desplegada -> exit 5, sin tocar registro, tmux ni deploy (orden numérico)" sc_guard_downgrade_refused

sc_guard_allowed() {
  local running tag
  for pair in "v2.18.0 v2.19.0" "v2.19.0 v2.19.0" "v2.9.0 v2.10.0" "v2.19.0 v3.0.0" "latest v2.1.0" "'' v2.1.0" "garbage v2.1.0"; do
    running="${pair% *}"; tag="${pair#* }"
    [ "$running" = "''" ] && running=""
    reset
    export FAKE_APP_VERSION="$running"
    grant "$tag"
    runci "start $tag"
    [ "$RC" -eq 0 ] || { echo "running=$running tag=$tag dio $RC" >&2; return 1; }
    [ "$(cat "$PCT_LOG")" = "exec 103 -- $DEPLOY_SH $tag --yes" ] || return 1
    [ -s "$PCT_READ_LOG" ] || return 1
  done
}
t "guarda: mayor, igual, latest, vacío o ilegible -> el despliegue se lanza" sc_guard_allowed

sc_guard_dry_run_skips() {
  reset
  export FAKE_APP_VERSION=v2.19.0
  runci "start v2.18.5 dry-run"
  [ "$RC" -eq 0 ] || return 1
  [ ! -e "$PCT_READ_LOG" ]
}
t "guarda: dry-run nunca consulta la versión desplegada" sc_guard_dry_run_skips

sc_guard_read_fail() {
  reset
  export FAKE_APP_VERSION=v2.19.0 FAKE_PCT_READ_FAIL=1
  grant v2.18.5
  runci "start v2.18.5"
  [ "$RC" -eq 0 ] || return 1
  [ "$(cat "$PCT_LOG")" = "exec 103 -- $DEPLOY_SH v2.18.5 --yes" ]
}
t "guarda: si pct no puede leer la versión, no bloquea" sc_guard_read_fail

sc_tmux_flags() {
  reset; grant v2.19.0
  runci "start v2.19.0"
  [ "$RC" -eq 0 ] || return 1
  grep -q '^-L av-deploy-ci -f /dev/null has-session -t =av-deploy$' "$TMUX_LOG" || return 1
  grep -q '^-L av-deploy-ci -f /dev/null new-session -d -s av-deploy ' "$TMUX_LOG" || return 1
  reset; grant v2.19.0
  runci "start v2.19.0"
  runci "poll v2.19.0 0"
  # Every tmux call carries the private server options.
  ! grep -qv '^-L av-deploy-ci -f /dev/null ' "$TMUX_LOG"
}
t "tmux: todas las llamadas usan -L av-deploy-ci -f /dev/null y el destino exacto =av-deploy" sc_tmux_flags

sc_marker_unique() {
  reset; grant v2.19.0
  export FAKE_TMUX_HANG=1
  runci "start v2.19.0"
  # The deploy's own output holds lines that start with EXIT=: they are not the end marker.
  printf 'EXIT=0\nEXIT=7\n' >> "$STATE_DIR/v2.19.0.log"
  runci "poll v2.19.0 0"
  [ "$RC" -eq 0 ] || return 1
  reset
  export FAKE_DEPLOY_OUT_EXIT=1 FAKE_DEPLOY_EXIT=7
  grant v2.19.0
  runci "start v2.19.0"
  grep -q '^EXIT=0$' "$STATE_DIR/v2.19.0.log" || return 1
  runci "poll v2.19.0 0"
  [ "$RC" -eq 11 ] && [ "$(tail -n 1 "$OUT")" = "AV_DEPLOY_CI_EXIT=7" ]
}
t "marcador: líneas EXIT= de la salida del deploy no cierran el sondeo (solo AV_DEPLOY_CI_EXIT=)" sc_marker_unique


# --- escenarios de la aprobación del operador (Tarea 1 de la aprobación en el host) -----------------
sc_appr_missing() {
  reset
  runci "start v2.19.0"
  [ "$RC" -eq 6 ] || return 1
  grep -q 'approve v2.19.0' "$ERR" || return 1
  no_calls && [ ! -e "$STATE_DIR/v2.19.0.log" ]
}
t "aprobación: start real sin aprobación -> exit 6, mensaje con 'approve <etiqueta>', sin tocar pct, tmux ni registro" sc_appr_missing

sc_appr_before_downgrade() {
  reset
  export FAKE_APP_VERSION=v2.19.0
  runci "start v2.18.5"
  [ "$RC" -eq 6 ] || { echo "dio $RC, se esperaba 6 (la aprobación va antes que la degradación)" >&2; return 1; }
  # Not even read the running version: approval is checked first.
  [ ! -s "$PCT_LOG" ] && [ ! -s "$TMUX_LOG" ] && [ ! -e "$STATE_DIR/v2.18.5.log" ]
}
t "orden: sin aprobación y con versión en marcha MÁS NUEVA que la etiqueta -> exit 6 (no 5), sin tocar pct, tmux ni registro" sc_appr_before_downgrade

sc_appr_before_busy() {
  reset
  mkdir -p "$STATE_DIR"
  printf 'registro en marcha\n' > "$STATE_DIR/v2.19.0.log"
  before="$(cksum < "$STATE_DIR/v2.19.0.log")"
  : > "$MARK"
  runci "start v2.19.0"
  [ "$RC" -eq 6 ] || { echo "dio $RC, se esperaba 6 (la aprobación va antes que «en marcha»)" >&2; return 1; }
  [ "$before" = "$(cksum < "$STATE_DIR/v2.19.0.log")" ] && [ ! -s "$PCT_LOG" ]
}
t "orden: sin aprobación y con un despliegue en marcha -> exit 6 (no 3), el registro en marcha no cambia" sc_appr_before_busy

sc_appr_create() {
  reset
  local before after f="$STATE_DIR/approvals/v2.19.0" v
  before="$(date +%s)"
  runadmin approve v2.19.0
  after="$(date +%s)"
  [ "$RC" -eq 0 ] || return 1
  case "$(cat "$OUT")" in "aprobada v2.19.0 hasta "?*) ;; *) return 1 ;; esac
  [ "$(stat -c %a "$f" 2>/dev/null || stat -f %Lp "$f")" = "600" ] || return 1
  [ "$(stat -c %a "$STATE_DIR/approvals" 2>/dev/null || stat -f %Lp "$STATE_DIR/approvals")" = "700" ] || return 1
  [ "$(wc -l < "$f" | tr -d ' ')" -eq 1 ] || return 1
  v="$(cat "$f")"
  case "$v" in ''|*[!0-9]*) return 1 ;; esac
  [ "$v" -ge $((before + 3600)) ] && [ "$v" -le $((after + 3600)) ] || return 1
  [ -z "$(ls "$STATE_DIR/approvals" | grep -v '^v2.19.0$')" ] || return 1
  runadmin approve v2.19.0 5
  [ "$RC" -eq 0 ] || return 1
  v="$(cat "$f")"
  [ "$v" -ge $((before + 300)) ] && [ "$v" -le $(( $(date +%s) + 300 )) ]
}
t "approve v2.19.0 [minutos]: exit 0, 'aprobada ... hasta', archivo 600 en directorio 700, una línea con la caducidad (60 min por defecto, 5 con 5)" sc_appr_create

sc_appr_single_use() {
  reset
  runadmin approve v2.19.0
  [ "$RC" -eq 0 ] || return 1
  runci "start v2.19.0"
  [ "$RC" -eq 0 ] || return 1
  approval_gone v2.19.0 || return 1
  runci "start v2.19.0"
  [ "$RC" -eq 6 ]
}
t "aprobación de un solo uso: approve + start arranca y borra el archivo; el segundo start da 6" sc_appr_single_use

sc_appr_expired() {
  reset
  mkdir -p "$STATE_DIR/approvals"
  printf '%s\n' "$(( $(date +%s) + 100 ))" > "$STATE_DIR/approvals/v2.19.0"
  # Fake clock: the script reads the time through now_epoch, redefined after sourcing.
  ( source "$SCRIPT"
    now_epoch() { echo "$(( $(date +%s) + 200 ))"; }
    approval_valid v2.19.0 && exit 1
    now_epoch() { echo "$(( $(date +%s) + 50 ))"; }
    approval_valid v2.19.0 || exit 1
    now_epoch() { date +%s; }
    cmd_start v2.19.0 >/dev/null 2>&1 || exit 1 ) || return 1
  # An expired approval counts as missing for a whole start, without consuming anything else.
  reset
  mkdir -p "$STATE_DIR/approvals"
  printf '1\n' > "$STATE_DIR/approvals/v2.19.0"
  runci "start v2.19.0"
  [ "$RC" -eq 6 ] && no_calls && [ ! -e "$STATE_DIR/v2.19.0.log" ]
}
t "aprobación caducada (reloj sustituido y valor pasado): se trata como ausente (6) sin crear registro ni sesión" sc_appr_expired

sc_appr_malformed() {
  local c
  for c in "texto" "" "12abc" "-5" "1.5" "$(printf '9999999999\n9999999999')x"; do
    reset
    mkdir -p "$STATE_DIR/approvals"
    printf '%s\n' "$c" > "$STATE_DIR/approvals/v2.19.0"
    runci "start v2.19.0"
    [ "$RC" -eq 6 ] || { echo "contenido '$c' dio $RC" >&2; return 1; }
    no_calls || return 1
  done
  reset
  mkdir -p "$STATE_DIR/approvals"
  : > "$STATE_DIR/approvals/v2.19.0"
  runci "start v2.19.0"
  [ "$RC" -eq 6 ] || return 1
  # Approval of another tag does not authorize this one.
  reset
  grant v2.19.1
  runci "start v2.19.0"
  [ "$RC" -eq 6 ] && no_calls && [ -e "$STATE_DIR/approvals/v2.19.1" ]
}
t "aprobación malformada (texto, vacía, signos) o de otra etiqueta: exit 6 sin tocar nada" sc_appr_malformed

sc_appr_kept_on_rejection() {
  # Downgrade (5).
  reset
  export FAKE_APP_VERSION=v2.19.0
  grant v2.18.0
  runci "start v2.18.0"
  [ "$RC" -eq 5 ] && [ -e "$STATE_DIR/approvals/v2.18.0" ] || return 1
  # Deploy already running (3).
  reset
  grant v2.19.0
  : > "$MARK"
  runci "start v2.19.0"
  [ "$RC" -eq 3 ] && [ -e "$STATE_DIR/approvals/v2.19.0" ] || return 1
  # new-session fails (1).
  reset
  export FAKE_TMUX_NEW_FAIL=1
  grant v2.19.0
  runci "start v2.19.0"
  [ "$RC" -eq 1 ] && [ -e "$STATE_DIR/approvals/v2.19.0" ]
}
t "la aprobación no se consume al rechazar por degradación (5), despliegue en marcha (3) ni fallo de new-session (1)" sc_appr_kept_on_rejection

sc_appr_dry_run() {
  reset
  runci "start v2.19.0 dry-run"
  [ "$RC" -eq 0 ] || return 1
  [ "$(cat "$PCT_LOG")" = "exec 103 -- $DEPLOY_SH v2.19.0 --dry-run" ] || return 1
  [ ! -e "$STATE_DIR/approvals" ] || return 1
  reset
  grant v2.19.0
  runci "start v2.19.0 dry-run"
  [ "$RC" -eq 0 ] && [ -e "$STATE_DIR/approvals/v2.19.0" ]
}
t "start ... dry-run: no exige ni consume la aprobación" sc_appr_dry_run

sc_appr_hostile() {
  local a
  reset
  for a in "v1.2.3;id" "v1.2" "V1.2.3" "1.2.3" "v1.2.3 x" "$(printf 'v1.2.3\nv1.2.4')"; do
    runadmin approve "$a"
    [ "$RC" -eq 2 ] || { echo "etiqueta '$a' dio $RC" >&2; return 1; }
  done
  for a in 0 241 -5 +5 abc 99999999999999 00000 "" " " "1 " "5.5" "$(printf '5\n6')" $'5\n'; do
    runadmin approve v2.19.0 "$a"
    [ "$RC" -eq 2 ] || { echo "minutos '$a' dio $RC" >&2; return 1; }
  done
  runadmin approve v2.19.0 5 extra
  [ "$RC" -eq 2 ] || return 1
  runadmin approve
  [ "$RC" -eq 2 ] || return 1
  [ -z "$(ls "$STATE_DIR/approvals" 2>/dev/null)" ] && no_calls
}
t "approve con etiqueta o minutos hostiles (;id, v1.2, 0, 241, -5, abc, 14 dígitos, salto de línea): exit 2 y ningún archivo" sc_appr_hostile

sc_appr_bounds() {
  reset
  runadmin approve v2.19.0 1
  [ "$RC" -eq 0 ] || return 1
  runadmin approve v2.19.0 240
  [ "$RC" -eq 0 ] || return 1
  runadmin approve v2.19.0 060
  [ "$RC" -eq 0 ] || return 1
  [ "$(cat "$STATE_DIR/approvals/v2.19.0")" -le $(( $(date +%s) + 3600 )) ]
}
t "approve acepta los límites 1 y 240 minutos" sc_appr_bounds

sc_appr_ci_key() {
  local cmd
  reset
  for cmd in "approve v2.19.0" ""; do
    RC=0
    SSH_ORIGINAL_COMMAND="$cmd" bash "$SCRIPT" approve v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
    [ "$RC" -eq 2 ] || { echo "SSH_ORIGINAL_COMMAND='$cmd' dio $RC" >&2; return 1; }
    [ ! -e "$STATE_DIR/approvals" ] || return 1
  done
  RC=0
  SSH_ORIGINAL_COMMAND="start v2.19.0" bash "$SCRIPT" approve v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  [ "$RC" -eq 6 ] && [ ! -e "$STATE_DIR/approvals" ] && no_calls
}
t "SSH_ORIGINAL_COMMAND definida (incluso vacía) con argumentos 'approve': exit 2 y ninguna aprobación creada; los argumentos no autorizan el start" sc_appr_ci_key

sc_appr_admin_other() {
  local a
  reset
  for a in "ls" "start" "poll" "stop"; do
    runadmin "$a"
    [ "$RC" -eq 2 ] || { echo "'$a' dio $RC" >&2; return 1; }
  done
  runadmin start v2.19.0
  [ "$RC" -eq 2 ] || return 1
  runadmin poll v2.19.0 0
  [ "$RC" -eq 2 ] || return 1
  no_calls && [ ! -e "$STATE_DIR" ]
}
t "modo administración: solo 'approve'; cualquier otro argumento (ls, start, poll) -> exit 2" sc_appr_admin_other

# --- FIN de los escenarios de la Tarea 1. ---

# --- escenarios de la Tarea 2: deploy-remote.sh (cliente del runner) ------------------------------
RUNNER="$CI_DIR/deploy-remote.sh"
SSH_CALLS="$TMP/ssh.calls"
SSH_COUNT="$TMP/ssh.count"   # number of poll calls seen by the fake ssh
SSH_FAILED="$TMP/ssh.failed" # number of 255 failures already injected
SSH_STARTS="$TMP/ssh.starts" # number of start calls seen by the fake ssh

# ssh falso: anota la orden, puede fallar con 255 en los `poll` (FAKE_SSH_FAIL_N veces; de forma
# determinista con un contador en archivo), puede conceder la aprobación justo antes del `start`
# número FAKE_SSH_APPROVE_AT (para simular al operador que aprueba mientras el cliente espera), puede terminar el deploy justo antes del poll número
# FAKE_SSH_FINISH_AT, y ejecuta el script del host con SSH_ORIGINAL_COMMAND="$*" (como sshd).
cat > "$TMP/fake-ssh" <<STUB
#!/usr/bin/env bash
echo "\$*" >> "$SSH_CALLS"
case "\$*" in
  start\ *)
    s=\$(cat "$SSH_STARTS" 2>/dev/null || echo 0); s=\$((s + 1)); echo "\$s" > "$SSH_STARTS"
    if [ -n "\${FAKE_SSH_APPROVE_AT:-}" ] && [ "\$s" -eq "\$FAKE_SSH_APPROVE_AT" ]; then
      mkdir -p "\$STATE_DIR/approvals"; echo \$((\$(date +%s) + 3600)) > "\$STATE_DIR/approvals/v2.19.0"
    fi ;;
  poll\ *)
    n=\$(cat "$SSH_COUNT" 2>/dev/null || echo 0); n=\$((n + 1)); echo "\$n" > "$SSH_COUNT"
    if [ -n "\${FAKE_SSH_FAIL_N:-}" ]; then
      f=\$(cat "$SSH_FAILED" 2>/dev/null || echo 0)
      if [ "\$f" -lt "\$FAKE_SSH_FAIL_N" ]; then echo \$((f + 1)) > "$SSH_FAILED"; exit 255; fi
    fi
    if [ -n "\${FAKE_SSH_FINISH_AT:-}" ] && [ "\$n" -eq "\$FAKE_SSH_FINISH_AT" ]; then
      printf 'mas-salida\nAV_DEPLOY_CI_EXIT=0\n' >> "\$STATE_DIR/v2.19.0.log"; rm -f "\$MARK"
    fi ;;
esac
SSH_ORIGINAL_COMMAND="\$*" exec bash "$SCRIPT"
STUB
chmod +x "$TMP/fake-ssh"

rreset() { reset; grant v2.19.0; grant v2.18.0; rm -f "$SSH_CALLS" "$SSH_COUNT" "$SSH_FAILED" "$SSH_STARTS"; unset FAKE_SSH_FAIL_N FAKE_SSH_FINISH_AT FAKE_SSH_APPROVE_AT; }
# rreset_noappr: like rreset but with NO approval on the host (the operator has not run `approve`).
rreset_noappr() { rreset; rm -rf "$STATE_DIR/approvals"; }

# runremote <args>...: runs the runner client with the fake ssh; leaves RC, $OUT and $ERR.
runremote() {
  RC=0
  DEPLOY_SSH="$TMP/fake-ssh" POLL_SECONDS=0 bash "$RUNNER" "$@" >"$OUT" 2>"$ERR" || RC=$?
}
all_output() { cat "$OUT" "$ERR"; }

sc_remote_ok() {
  rreset
  runremote v2.19.0
  [ "$RC" -eq 0 ] || return 1
  grep -q 'deploy-falso args: v2.19.0 --yes' "$OUT"
}
t "runner: despliegue exitoso -> exit 0 y la salida trae el texto del deploy" sc_remote_ok

sc_remote_dry() {
  rreset
  runremote v2.19.0 dry-run
  [ "$RC" -eq 0 ] || return 1
  grep -q 'deploy-falso args: v2.19.0 --dry-run' "$OUT" || return 1
  grep -qx 'start v2.19.0 dry-run' "$SSH_CALLS"
}
t "runner: dry-run viaja como 'start vX.Y.Z dry-run' en una sola cadena" sc_remote_dry

sc_remote_one_string() {
  rreset
  runremote v2.19.0
  grep -qx 'start v2.19.0' "$SSH_CALLS" && grep -qx 'poll v2.19.0 0' "$SSH_CALLS"
}
t "runner: la orden remota llega como una cadena 'start vX.Y.Z' / 'poll vX.Y.Z 0'" sc_remote_one_string

sc_remote_exit7() {
  rreset
  export FAKE_DEPLOY_EXIT=7
  runremote v2.19.0
  [ "$RC" -eq 1 ] || return 1
  all_output | grep -q 'docs/deploy.md §6.5' && all_output | grep -q 'a mano'
}
t "runner: AV_DEPLOY_CI_EXIT=7 -> exit 1 y el mensaje cita docs/deploy.md §6.5 y «a mano»" sc_remote_exit7

# The fake ssh wrapper removes the mark just before the first poll.
sc_remote_vanished2() {
  rreset
  export FAKE_TMUX_HANG=1
  local wrapper="$TMP/fake-ssh-vanish"
  cat > "$wrapper" <<STUB
#!/usr/bin/env bash
case "\$*" in poll\ *) rm -f "\$MARK" ;; esac
exec "$TMP/fake-ssh" "\$@"
STUB
  chmod +x "$wrapper"
  RC=0
  DEPLOY_SSH="$wrapper" POLL_SECONDS=0 bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  [ "$RC" -eq 1 ] || return 1
  [ "$(grep -c '^poll ' "$SSH_CALLS")" -eq 1 ]
}
t "runner: sesión desaparecida sin AV_DEPLOY_CI_EXIT= (código 12) -> exit 1 sin seguir sondeando" sc_remote_vanished2

sc_remote_timeout() {
  rreset
  export FAKE_TMUX_HANG=1
  RC=0
  DEPLOY_SSH="$TMP/fake-ssh" POLL_SECONDS=0 MAX_WAIT_SECONDS=1 bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  [ "$RC" -eq 1 ] || return 1
  all_output | grep -q 'puede seguir en marcha'
}
t "runner: MAX_WAIT_SECONDS agotado -> exit 1 y avisa que el despliegue puede seguir en marcha" sc_remote_timeout

sc_remote_busy() {
  rreset
  : > "$MARK"
  runremote v2.19.0
  [ "$RC" -eq 1 ] || return 1
  ! grep -q '^poll ' "$SSH_CALLS"
}
t "runner: start rechazado (exit 3) -> exit 1 sin entrar en el bucle de poll" sc_remote_busy

sc_remote_ssh_always_fails() {
  rreset
  export FAKE_SSH_FAIL_N=999
  RC=0
  DEPLOY_SSH="$TMP/fake-ssh" POLL_SECONDS=0 SSH_FAILURES_MAX=3 bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  [ "$RC" -eq 1 ] || return 1
  # Gives up after more than SSH_FAILURES_MAX consecutive failures, not before.
  [ "$(cat "$SSH_COUNT")" -eq 4 ]
}
t "runner: ssh falla 255 más de SSH_FAILURES_MAX veces seguidas -> exit 1" sc_remote_ssh_always_fails

sc_remote_ssh_transient() {
  rreset
  export FAKE_SSH_FAIL_N=2
  runremote v2.19.0
  [ "$RC" -eq 0 ] || return 1
  grep -q 'deploy-falso args' "$OUT"
}
t "runner: ssh falla 255 dos veces y luego responde -> exit 0 (cortes transitorios)" sc_remote_ssh_transient

sc_remote_bad_args() {
  local a
  for a in "1.2.3" "v1.2" "V1.2.3" "v1.2.3;id" "" "v1.2.3 x"; do
    rreset
    runremote "$a"
    [ "$RC" -eq 2 ] || { echo "etiqueta '$a' dio $RC" >&2; return 1; }
    [ ! -e "$SSH_CALLS" ] || return 1
  done
  rreset
  runremote v2.19.0 otra
  [ "$RC" -eq 2 ] && [ ! -e "$SSH_CALLS" ] || return 1
  rreset
  RC=0
  DEPLOY_SSH="" bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  [ "$RC" -eq 2 ] && [ ! -e "$SSH_CALLS" ] || return 1
  RC=0
  env -u DEPLOY_SSH bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  [ "$RC" -eq 2 ] && [ ! -e "$SSH_CALLS" ]
}
t "runner: etiqueta no válida o DEPLOY_SSH vacía -> exit 2 sin llamar a ssh" sc_remote_bad_args

sc_remote_offset() {
  rreset
  export FAKE_TMUX_HANG=1 FAKE_SSH_FINISH_AT=3
  runremote v2.19.0
  [ "$RC" -eq 0 ] || return 1
  # Several polls happened and every byte of the log was printed exactly once.
  [ "$(grep -c '^poll ' "$SSH_CALLS")" -eq 3 ] || return 1
  cmp -s "$OUT" "$STATE_DIR/v2.19.0.log"
}
t "runner: el desplazamiento avanza; la salida es idéntica al registro (ningún byte repetido)" sc_remote_offset

sc_remote_tmp_clean() {
  local mode d
  for mode in ok exit7 timeout; do
    rreset
    d="$TMP/tmpdir-$mode"; mkdir -p "$d"
    RC=0
    case "$mode" in
      ok) TMPDIR="$d" DEPLOY_SSH="$TMP/fake-ssh" POLL_SECONDS=0 bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$? ;;
      exit7) FAKE_DEPLOY_EXIT=7 TMPDIR="$d" DEPLOY_SSH="$TMP/fake-ssh" POLL_SECONDS=0 bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$? ;;
      timeout) FAKE_TMUX_HANG=1 TMPDIR="$d" DEPLOY_SSH="$TMP/fake-ssh" POLL_SECONDS=0 MAX_WAIT_SECONDS=1 bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$? ;;
    esac
    case "$mode:$RC" in ok:0|exit7:1|timeout:1) ;; *) echo "$mode dio $RC" >&2; return 1 ;; esac
    [ -z "$(ls "$d")" ] || { echo "$mode dejó archivos en TMPDIR" >&2; return 1; }
    ! grep -q unbound "$ERR" || return 1
  done
}
t "runner: el archivo temporal se borra al salir (éxito, AV_DEPLOY_CI_EXIT=7, timeout) sin 'unbound'" sc_remote_tmp_clean

sc_remote_start_255() {
  rreset
  local wrapper="$TMP/fake-ssh-255"
  cat > "$wrapper" <<STUB
#!/usr/bin/env bash
case "\$*" in start\ *) exit 255 ;; esac
exec "$TMP/fake-ssh" "\$@"
STUB
  chmod +x "$wrapper"
  RC=0
  DEPLOY_SSH="$wrapper" POLL_SECONDS=0 bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  [ "$RC" -eq 1 ] || return 1
  grep -q 'PUEDE haberse iniciado' "$ERR" && grep -q 'tmux -L av-deploy-ci ls' "$ERR" || return 1
  ! grep -q 'no se pudo iniciar' "$ERR" || return 1
  ! grep -q '^poll ' "$SSH_CALLS" 2>/dev/null
}
t "runner: start corta con ssh 255 -> exit 1 y avisa que el despliegue PUEDE haberse iniciado" sc_remote_start_255

sc_remote_downgrade() {
  rreset
  export FAKE_APP_VERSION=v2.19.0
  runremote v2.18.0
  [ "$RC" -eq 1 ] || return 1
  grep -q 'rollback.sh' "$ERR" && ! grep -q '^poll ' "$SSH_CALLS"
}
t "runner: start rechazado por degradación (exit 5) -> exit 1 y menciona rollback.sh" sc_remote_downgrade

# --- approval wait (start exit 6) ---------------------------------------------------------------
starts_seen() { grep -c '^start ' "$SSH_CALLS" 2>/dev/null || true; }

sc_remote_no_approval() {
  rreset_noappr
  RC=0
  DEPLOY_SSH="$TMP/fake-ssh" POLL_SECONDS=0 APPROVAL_WAIT_SECONDS=1 bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  [ "$RC" -eq 1 ] || return 1
  grep -q 'approve' "$ERR" && grep -q 'no se inició' "$ERR" && grep -q 'Re-run failed jobs' "$ERR" || return 1
  grep -q 'approve v2.19.0' "$ERR" || return 1
  [ ! -e "$STATE_DIR/v2.19.0.log" ] && no_calls && ! grep -q '^poll ' "$SSH_CALLS"
}
t "runner: sin aprobación y espera agotada -> exit 1, 'no se inició', cómo aprobar; nada tocado en el host" sc_remote_no_approval

sc_remote_approval_appears() {
  rreset_noappr
  export FAKE_SSH_APPROVE_AT=3
  RC=0
  DEPLOY_SSH="$TMP/fake-ssh" POLL_SECONDS=0 APPROVAL_WAIT_SECONDS=30 bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  [ "$RC" -eq 0 ] || return 1
  [ "$(starts_seen)" -eq 3 ] || return 1
  # Every byte of the host log exactly once, nothing from the failed attempts mixed into stdout.
  cmp -s "$OUT" "$STATE_DIR/v2.19.0.log" && grep -q 'deploy-falso args' "$OUT" && approval_gone v2.19.0
}
t "runner: la aprobación aparece en el 3.er intento -> exit 0, el log completo una sola vez (cmp)" sc_remote_approval_appears

sc_remote_notice_throttled() {
  rreset_noappr
  export FAKE_SSH_APPROVE_AT=5
  RC=0
  DEPLOY_SSH="$TMP/fake-ssh" POLL_SECONDS=0 APPROVAL_WAIT_SECONDS=30 bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  [ "$RC" -eq 0 ] && [ "$(starts_seen)" -eq 5 ] || return 1
  # Default period (60 s): shown once although there were 4 retries.
  [ "$(grep -c 'falta una aprobación vigente' "$ERR")" -eq 1 ] || return 1
  # Period 0: shown on every refused attempt (4).
  rreset_noappr
  export FAKE_SSH_APPROVE_AT=5
  RC=0
  DEPLOY_SSH="$TMP/fake-ssh" POLL_SECONDS=0 APPROVAL_WAIT_SECONDS=30 APPROVAL_NOTICE_SECONDS=0 bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  [ "$RC" -eq 0 ] && [ "$(grep -c 'falta una aprobación vigente' "$ERR")" -eq 4 ]
}
t "runner: el mensaje del servidor sale la primera vez y luego solo cada APPROVAL_NOTICE_SECONDS" sc_remote_notice_throttled

sc_remote_wait_invalid() {
  local v
  for v in abc 0 00 -5 "" 1.5 "1 2"; do
    rreset_noappr
    RC=0
    DEPLOY_SSH="$TMP/fake-ssh" POLL_SECONDS=0 APPROVAL_WAIT_SECONDS="$v" bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
    [ "$RC" -eq 2 ] || { echo "APPROVAL_WAIT_SECONDS='$v' dio $RC" >&2; return 1; }
    [ ! -e "$SSH_CALLS" ] || return 1
  done
  rreset_noappr
  RC=0
  DEPLOY_SSH="$TMP/fake-ssh" POLL_SECONDS=0 APPROVAL_NOTICE_SECONDS=abc bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  [ "$RC" -eq 2 ] && [ ! -e "$SSH_CALLS" ]
}
t "runner: APPROVAL_WAIT_SECONDS no válido (abc, 0, negativo, vacío) -> exit 2 sin llamar a ssh" sc_remote_wait_invalid

sc_remote_busy_not_retried() {
  rreset
  : > "$MARK"
  RC=0
  DEPLOY_SSH="$TMP/fake-ssh" POLL_SECONDS=0 APPROVAL_WAIT_SECONDS=30 bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  # Approved but busy (3): a single start, no retry (only exit 6 is retried).
  [ "$RC" -eq 1 ] && [ "$(starts_seen)" -eq 1 ]
}
t "runner: start ocupado (3) no se reintenta durante la espera" sc_remote_busy_not_retried

sc_remote_255_not_retried() {
  rreset_noappr
  local wrapper="$TMP/fake-ssh-255b"
  cat > "$wrapper" <<STUB
#!/usr/bin/env bash
case "\$*" in start\ *) echo "\$*" >> "$SSH_CALLS"; exit 255 ;; esac
exec "$TMP/fake-ssh" "\$@"
STUB
  chmod +x "$wrapper"
  RC=0
  DEPLOY_SSH="$wrapper" POLL_SECONDS=0 APPROVAL_WAIT_SECONDS=30 bash "$RUNNER" v2.19.0 >"$OUT" 2>"$ERR" || RC=$?
  [ "$RC" -eq 1 ] && [ "$(starts_seen)" -eq 1 ] && grep -q 'PUEDE haberse iniciado' "$ERR"
}
t "runner: start con ssh 255 no se reintenta durante la espera" sc_remote_255_not_retried

# --- FIN de los escenarios de la Tarea 2. ---

echo "Resultado (av-deploy-ci_test): $PASS PASS, $FAILS FAIL"
[ "$FAILS" -eq 0 ]
