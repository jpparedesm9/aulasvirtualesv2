#!/usr/bin/env bash
# restore-check.sh [ruta-o-nombre-remoto]
#
# Prueba de restauración: restaura el último dump en la base desechable aulas_restorecheck,
# comprueba y la borra siempre al terminar. Sin argumento toma el dump más reciente de
# BACKUP_DIR o, si ahí no hay, del remoto. Pasa si:
#   - max(version) de flyway_schema_history (success) restaurado <= el de producción, y
#   - cada tabla de tenant, course, asset y event con filas en producción tiene filas restauradas.
#
# Variables de entorno:
#   BACKUP_DIR, BACKUP_REMOTE   dónde buscar el último dump
#   AGE_IDENTITY_FILE           identidad de age (si falta, se lee de stdin)
#   HC_RESTORECHECK_URL         Healthchecks.io: latido al pasar, /fail al fallar
#   RESTORE_JOBS, PG_EXEC       ver restore.sh / lib/common.sh
# Las consultas se hacen como `aulas` (superusuario): las tablas tienen RLS forzada.
set -euo pipefail
umask 077

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
source "$HERE/lib/common.sh"
# shellcheck source=lib/restore-lib.sh
source "$HERE/lib/restore-lib.sh"

BACKUP_DIR="${BACKUP_DIR:-/var/backups/aulasvirtuales}"
BACKUP_REMOTE="${BACKUP_REMOTE:-}"
HC_RESTORECHECK_URL="${HC_RESTORECHECK_URL:-}"
CHECK_DB=aulas_restorecheck
CHECK_DB_CREATED=0
TABLES="tenant course asset event"

on_exit() {
  local rc=$?
  trap - EXIT
  if [ "$CHECK_DB_CREATED" = 1 ]; then psql_admin "DROP DATABASE IF EXISTS $CHECK_DB WITH (FORCE)" >/dev/null 2>&1 || true; fi
  restore_lib_cleanup
  if [ "$rc" -ne 0 ]; then ping_hc "$HC_RESTORECHECK_URL" fail; fi
  exit "$rc"
}
trap on_exit EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP

latest_dump() {
  local f=""
  if [ -d "$BACKUP_DIR" ]; then
    f="$(ls -1 "$BACKUP_DIR" | grep -E '^[0-9]{8}T[0-9]{6}Z-.*\.dump\.age$' | LC_ALL=C sort | tail -n 1 || true)"
  fi
  if [ -n "$f" ]; then printf '%s/%s\n' "$BACKUP_DIR" "$f"; return 0; fi
  if [ -n "$BACKUP_REMOTE" ]; then
    command -v rclone >/dev/null 2>&1 || die "falta rclone"
    rclone lsf --files-only "${BACKUP_REMOTE%/}" | grep -E '^[0-9]{8}T[0-9]{6}Z-.*\.dump\.age$' | LC_ALL=C sort | tail -n 1 || true
  fi
}

flyway_max() { # flyway_max <base>
  pg psql -U aulas -d "$1" -v ON_ERROR_STOP=1 -qAtc \
    'SELECT coalesce(max(version::int), 0) FROM flyway_schema_history WHERE success' </dev/null
}
rows() { # rows <base> <tabla>
  pg psql -U aulas -d "$1" -v ON_ERROR_STOP=1 -qAtc "SELECT count(*) FROM $2" </dev/null
}

command -v age >/dev/null 2>&1 || die "falta age"
ARG="${1:-}"
if [ -z "$ARG" ]; then
  ARG="$(latest_dump)"
  [ -n "$ARG" ] || die "no hay ningún .dump.age en $BACKUP_DIR ni en el remoto"
fi

init_workdir
setup_identity
resolve_dump "$ARG"

psql_admin "DROP DATABASE IF EXISTS $CHECK_DB WITH (FORCE)" >/dev/null
psql_admin "CREATE DATABASE $CHECK_DB OWNER aulas" >/dev/null
CHECK_DB_CREATED=1
restore_into_db "$CHECK_DB"

PROD_V="$(flyway_max aulas)" || die "no se pudo leer flyway_schema_history en producción"
REST_V="$(flyway_max "$CHECK_DB")" || die "no se pudo leer flyway_schema_history en la base restaurada"
case "$PROD_V$REST_V" in ''|*[!0-9]*) die "versiones de flyway no numéricas (producción='$PROD_V', restaurada='$REST_V')" ;; esac
[ "$REST_V" -le "$PROD_V" ] || die "la versión restaurada ($REST_V) es mayor que la de producción ($PROD_V)"
log "flyway: restaurada $REST_V <= producción $PROD_V"

for tbl in $TABLES; do
  prod_n="$(rows aulas "$tbl")" || die "no se pudo contar $tbl en producción"
  rest_n="$(rows "$CHECK_DB" "$tbl")" || die "la tabla $tbl no existe o no se pudo leer en la base restaurada"
  log "$tbl: producción $prod_n filas, restaurada $rest_n filas"
  if [ "$prod_n" -gt 0 ] && [ "$rest_n" -eq 0 ]; then
    die "la tabla $tbl tiene $prod_n filas en producción y 0 en la restauración"
  fi
done

ping_hc "$HC_RESTORECHECK_URL"
log "restore-check correcto: $ARG"
