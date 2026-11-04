#!/usr/bin/env bash
# restore.sh <ruta-o-nombre-remoto> [--yes-database aulas]
#
# Restaura un .dump.age como la base `aulas`. El argumento es la ruta de un archivo local o
# un nombre que existe bajo BACKUP_REMOTE (se descarga con rclone). Si `aulas` ya existía,
# queda renombrada como aulas_old_<yyyymmdd> (no se borra nada).
#
# Variables de entorno:
#   AGE_IDENTITY_FILE  identidad (clave privada) de age; si falta se lee de stdin a un
#                      0600 temporal que se borra al salir
#   BACKUP_REMOTE      destino de rclone (solo si el argumento es un nombre remoto)
#   STOP_SERVICES=1    parar `app` y `platform-app` antes de cambiar las bases
#   RESTORE_JOBS       trabajos de pg_restore (defecto 4)
#   COMPOSE_FILE / ENV_FILE / PG_EXEC   ver lib/common.sh
#
# Orden pensado para que un fallo no toque producción: primero se restaura en una base
# temporal (aulas_restoring) y solo si salió bien se hace el cambio de nombres. Con la
# confirmación incorrecta no se hace nada. Imprime app_version y flyway_version del
# manifest: esa es la etiqueta que el operador debe arrancar después.
set -euo pipefail
umask 077

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
source "$HERE/lib/common.sh"
# shellcheck source=lib/restore-lib.sh
source "$HERE/lib/restore-lib.sh"

BACKUP_REMOTE="${BACKUP_REMOTE:-}"
STOP_SERVICES="${STOP_SERVICES:-0}"
TARGET_DB=aulas
TEMP_DB=aulas_restoring
TEMP_DB_CREATED=0

on_exit() {
  local rc=$?
  trap - EXIT
  if [ "$TEMP_DB_CREATED" = 1 ]; then psql_admin "DROP DATABASE IF EXISTS $TEMP_DB WITH (FORCE)" >/dev/null 2>&1 || true; fi
  restore_lib_cleanup
  exit "$rc"
}
trap on_exit EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP

ARG=""
CONFIRM=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --yes-database) [ "$#" -ge 2 ] || die "--yes-database necesita un valor"; CONFIRM="$2"; shift 2 ;;
    -*) die "opción desconocida: $1" ;;
    *) [ -z "$ARG" ] || die "uso: restore.sh <ruta-o-nombre-remoto> [--yes-database aulas]"; ARG="$1"; shift ;;
  esac
done
[ -n "$ARG" ] || die "uso: restore.sh <ruta-o-nombre-remoto> [--yes-database aulas]"
case "$RESTORE_JOBS" in ''|*[!0-9]*|0) die "RESTORE_JOBS debe ser un entero >= 1" ;; esac
command -v age >/dev/null 2>&1 || die "falta age"

init_workdir
setup_identity

# Confirmación: se escribe el nombre de la base. Si la identidad ocupó stdin, se pregunta por la terminal.
if [ -z "$CONFIRM" ]; then
  log "Esto reemplazará la base '$TARGET_DB' (la actual quedará como ${TARGET_DB}_old_<fecha>)."
  if [ "$IDENTITY_FROM_STDIN" = 1 ]; then
    { printf 'Escribe el nombre de la base (%s) para continuar: ' "$TARGET_DB" >/dev/tty; read -r CONFIRM </dev/tty; } 2>/dev/null \
      || die "no hay terminal para confirmar; usa --yes-database $TARGET_DB"
  else
    printf 'Escribe el nombre de la base (%s) para continuar: ' "$TARGET_DB" >&2
    read -r CONFIRM || CONFIRM=""
  fi
fi
[ "$CONFIRM" = "$TARGET_DB" ] || die "confirmación incorrecta (se esperaba '$TARGET_DB'); no se cambió nada"

resolve_dump "$ARG"

# 1. Restaurar en una base temporal; producción sigue intacta hasta que esto salga bien.
psql_admin "DROP DATABASE IF EXISTS $TEMP_DB WITH (FORCE)" >/dev/null
psql_admin "CREATE DATABASE $TEMP_DB OWNER aulas" >/dev/null
TEMP_DB_CREATED=1
restore_into_db "$TEMP_DB"

# 2. Parar la aplicación (si se pidió) y cambiar los nombres.
if [ "$STOP_SERVICES" = 1 ]; then
  log "parando app y platform-app"
  docker compose -f "$COMPOSE_FILE" --env-file "$ENV_FILE" stop app platform-app </dev/null \
    || die "no se pudieron parar app y platform-app; no se cambió nada"
fi
OLD_DB=""
if [ "$(psql_admin "SELECT count(*) FROM pg_database WHERE datname = '$TARGET_DB'")" != 0 ]; then
  OLD_DB="${TARGET_DB}_old_$(date -u +%Y%m%d)"
  if [ "$(psql_admin "SELECT count(*) FROM pg_database WHERE datname = '$OLD_DB'")" != 0 ]; then
    OLD_DB="${OLD_DB}_$(date -u +%H%M%S)"
  fi
  log "renombrando $TARGET_DB -> $OLD_DB"
  psql_admin "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '$TARGET_DB' AND pid <> pg_backend_pid()" >/dev/null
  psql_admin "ALTER DATABASE $TARGET_DB RENAME TO $OLD_DB" >/dev/null
fi
psql_admin "ALTER DATABASE $TEMP_DB RENAME TO $TARGET_DB" >/dev/null
TEMP_DB_CREATED=0

APP_VERSION="desconocida"
FLYWAY_VERSION="desconocida"
if [ -n "$MANIFEST_PATH" ]; then
  APP_VERSION="$(manifest_field "$MANIFEST_PATH" app_version)"
  FLYWAY_VERSION="$(manifest_field "$MANIFEST_PATH" flyway_version)"
fi
log "restauración completa de $ARG${OLD_DB:+; la base anterior quedó como $OLD_DB}"
log "arranca la aplicación con la etiqueta app_version indicada abajo (ver docs de despliegue)"
printf 'app_version=%s\n' "${APP_VERSION:-desconocida}"
printf 'flyway_version=%s\n' "${FLYWAY_VERSION:-desconocida}"
