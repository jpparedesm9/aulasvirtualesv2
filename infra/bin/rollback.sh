#!/usr/bin/env bash
# rollback.sh [etiqueta]
#
# Vuelve a una versión anterior SIN reconstruir. Usa la imagen local aulasvirtuales/backend:<etiqueta>
# (la comprueba: arquitectura y, si trae la marca, commit); si falta, la descarga de IMAGE_REGISTRY_REPO
# (y entonces SÍ usa la red). Todo eso ocurre antes del checkout y de escribir APP_VERSION.
# La etiqueta destino es el argumento o, si falta, la que guarda deploy.sh en $ENV_DIR/.previous.
#
# Decide con el árbol de la propia etiqueta destino, no con un manifest: el esquema que entiende el
# destino llega hasta su migración más alta (la «versión destino»). Las migraciones de la versión
# actual con versión mayor y YA APLICADAS en la base (Flyway) deben ser todas `-- compat: additive`;
# si alguna es breaking o no tiene cabecera, el código viejo podría romperse contra ese esquema:
# el script se niega e imprime el restore.sh con el respaldo pre-deploy-<versión actual>.
#
# Si Flyway no se puede leer (postgres caído) se decide con todo el árbol de la versión actual
# (más prudente) y se avisa.
#
# Variables de entorno: ver lib/deploy-lib.sh (APP_DIR, ENV_DIR, LOCK_DIR, BACKUP_DIR...).
set -euo pipefail
umask 077

# shellcheck source=lib/deploy-lib.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib/deploy-lib.sh"

BACKUP_DIR="${BACKUP_DIR:-/var/backups/aulasvirtuales}"
TARGET="${1:-}"
TARGET_FROM_PREVIOUS=0
CURRENT=""
WORK_DIR=""
REPLICAS=2

on_exit() {
  local rc=$?
  trap - EXIT
  if [ -n "$WORK_DIR" ]; then rm -rf "$WORK_DIR"; fi
  release_lock
  exit "$rc"
}
trap on_exit EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP

# newest_predeploy_dump: ruta del dump pre-deploy-<versión actual> más reciente en BACKUP_DIR (vacío si no hay).
newest_predeploy_dump() {
  local f best=""
  [ -d "$BACKUP_DIR" ] || return 0
  for f in $(ls -1 "$BACKUP_DIR" | LC_ALL=C sort); do
    case "$f" in *"-pre-deploy-$CURRENT.dump.age") best="$f" ;; esac
  done
  [ -z "$best" ] || printf '%s\n' "$BACKUP_DIR/$best"
}

refuse() { # refuse <motivo> <migraciones>
  local dump
  dump="$(newest_predeploy_dump)"
  {
    echo "ERROR: no se puede hacer rollback a $TARGET: $1"
    [ -z "$2" ] || printf '  %s\n' $2
    echo "El esquema actual (de $CURRENT) no es compatible con el código de $TARGET. Hay que restaurar la base:"
    if [ -n "$dump" ]; then
      echo "  bash $BIN_DIR/restore.sh $dump"
    else
      echo "  (no hay un dump local *-pre-deploy-$CURRENT.dump.age en $BACKUP_DIR; búscalo en el remoto con rclone lsf y pásalo a restore.sh)"
      echo "  bash $BIN_DIR/restore.sh <dump pre-deploy-$CURRENT>"
    fi
    echo "Después, repite: bash $BIN_DIR/rollback.sh $TARGET"
  } >&2
  exit 1
}

# check_schema: se niega (refuse) si la base tiene migraciones no aditivas que $TARGET no conoce.
check_schema() {
  local cur_dir="$WORK_DIR/current" tgt_dir="$WORK_DIR/target" tmax cmax applied="" pending="" kept="" name
  migrations_export "$APP_DIR" "$CURRENT" "$cur_dir" || die "no se pudieron leer las migraciones de la etiqueta actual $CURRENT"
  migrations_export "$APP_DIR" "$TARGET" "$tgt_dir" || die "no se pudieron leer las migraciones de $TARGET"
  tmax="$(migrations_max_version "$tgt_dir")" || die "no se puede decidir: migraciones no enteras en $TARGET"
  cmax="$(migrations_max_version "$cur_dir")" || die "no se puede decidir: migraciones no enteras en $CURRENT"
  [ "$tmax" -gt 0 ] || die "la etiqueta $TARGET no contiene migraciones en $MIGRATIONS_PATH: no se puede decidir"
  if applied="$(flyway_applied_version)"; then
    if [ "$applied" -gt "$cmax" ] && [ "$applied" -gt "$tmax" ]; then
      refuse "la base está en V$applied, más allá de las migraciones de $CURRENT (V$cmax): no hay cabeceras que consultar" ""
    fi
  else
    applied=""
    log "aviso: no se pudo leer la versión de Flyway; se decide con todas las migraciones de $CURRENT posteriores a V$tmax"
  fi
  pending="$(breaking_pending "$cur_dir" "$tmax")" || die "no se pudieron analizar las migraciones de $CURRENT"
  if [ -n "$applied" ]; then
    # Solo cuentan las ya aplicadas: una breaking que nunca llegó a la base no impide volver atrás.
    for name in $pending; do
      # una versión no entera (V41_1__x.sql) no se compara con applied: se conserva (falla cerrado)
      if ! migration_is_integer_version "$name" || [ "$(migration_version_of "$name")" -le "$applied" ]; then
        kept="$kept $name"
      fi
    done
    pending="$kept"
  fi
  [ -z "${pending// /}" ] || refuse "estas migraciones de $CURRENT (posteriores a V$tmax, la última de $TARGET) son breaking o no traen cabecera '-- compat: additive':" "$pending"
  log "esquema compatible: las migraciones por encima de V$tmax (última de $TARGET) son aditivas o no están aplicadas"
}

main() {
  [ $# -le 1 ] || die "uso: rollback.sh [etiqueta]"
  take_lock
  check_wait_settings
  command -v git >/dev/null 2>&1 || die "falta git"
  command -v docker >/dev/null 2>&1 || die "falta docker"
  [ -f "$ENV_FILE" ] || die "no existe $ENV_FILE"
  CURRENT="$(env_value APP_VERSION)"
  [ -n "$CURRENT" ] || die "no hay APP_VERSION en $ENV_FILE: no se sabe qué versión está en marcha"
  if [ -z "$TARGET" ]; then
    [ -s "$ENV_DIR/.previous" ] || die "no hay etiqueta destino: pásala como argumento (no existe $ENV_DIR/.previous)"
    TARGET="$(head -n 1 "$ENV_DIR/.previous")"
    TARGET_FROM_PREVIOUS=1
  fi
  valid_tag "$TARGET" || die "etiqueta no válida: $TARGET"
  [ "$TARGET" != "$CURRENT" ] || die "$TARGET ya es la versión en marcha"
  if ! is_git_tag "$TARGET"; then
    if [ "$TARGET_FROM_PREVIOUS" = 1 ]; then
      # No es un problema de red: el .previous apunta a algo que nunca fue una etiqueta (p. ej. `latest`).
      log "$TARGET (de $ENV_DIR/.previous) no es una etiqueta git: rollback.sh no puede volver a ella. Para volver a $TARGET a mano:"
      manual_way_back "$TARGET"
      die "no hay etiqueta destino utilizable; si fue un primer despliegue, sigue docs/deploy.md §6.12, paso 5"
    fi
    die "la etiqueta $TARGET no existe en el clon local (rollback.sh no trae etiquetas del remoto; ejecuta antes: git -C $APP_DIR fetch --tags)"
  fi
  REPLICAS="$(app_replicas)"
  WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/av-rollback.XXXXXX")" || die "no se pudo crear un directorio temporal"

  log "rollback: $CURRENT -> $TARGET"
  check_schema
  # La imagen se resuelve ANTES del checkout y de escribir APP_VERSION: si no sirve, nada cambia.
  if docker image inspect "$IMAGE_REPO:$TARGET" >/dev/null 2>&1; then
    verify_image "$IMAGE_REPO:$TARGET" "$TARGET" lenient \
      || die "la imagen local $IMAGE_REPO:$TARGET no sirve para volver a $TARGET (arquitectura o commit): bórrala (docker rmi $IMAGE_REPO:$TARGET) y repite, o usa 'bash $BIN_DIR/deploy.sh $TARGET --build' o --image <tar>"
  elif [ -n "$(registry_repo)" ]; then
    valid_registry_repo "$(registry_repo)" \
      || die "no existe la imagen local $IMAGE_REPO:$TARGET y IMAGE_REGISTRY_REPO no es válida: '$(registry_repo)' (esperada: nombre sin etiqueta, en minúsculas, p. ej. ghcr.io/<cuenta>/<nombre>): corrígela en $ENV_FILE, o usa 'bash $BIN_DIR/deploy.sh $TARGET --build' o --image <tar>"
    log "no existe la imagen local $IMAGE_REPO:$TARGET (se pudo borrar en la limpieza semanal): se descarga del registro"
    fetch_image "$TARGET" \
      || die "$(registry_repo):$TARGET: no se pudo descargar o no pasó la comprobación (el motivo está arriba): usa 'bash $BIN_DIR/deploy.sh $TARGET --build' o --image <tar>"
  else
    die "no existe la imagen local $IMAGE_REPO:$TARGET (se pudo borrar en la limpieza semanal) y no hay IMAGE_REGISTRY_REPO para descargarla: usa 'bash $BIN_DIR/deploy.sh $TARGET --build' o --image <tar>"
  fi

  COMPOSE_APP_VERSION="$TARGET"
  log "git checkout -f $TARGET"
  (umask 022; git -C "$APP_DIR" checkout -f "$TARGET") || die "git checkout -f $TARGET falló"
  set_env_var APP_VERSION "$TARGET"
  printf '%s\n' "$CURRENT" > "$ENV_DIR/.previous"
  log "APP_VERSION=$TARGET escrita en $ENV_FILE"
  log "docker compose up -d --no-build --scale app=$REPLICAS"
  compose up -d --no-build --scale app="$REPLICAS" || die "docker compose up falló; estado: APP_VERSION=$TARGET (revisa docker compose ps)"
  wait_for all_healthy "$REPLICAS" || die "los contenedores no llegaron a healthy en ${WAIT_TIMEOUT}s (docker compose logs app)"
  wait_for smoke_check || die "el humo falló tras el rollback"
  log "rollback completado: $CURRENT -> $TARGET (para volver a $CURRENT: bash $BIN_DIR/rollback.sh)"
}

main "$@"
