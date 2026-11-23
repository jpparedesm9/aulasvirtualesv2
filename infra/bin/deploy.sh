#!/usr/bin/env bash
# deploy.sh <etiqueta> [--build | --image <archivo.tar>] [--yes] [--dry-run]
#
# Despliega una versión en el servidor: respaldo previo, git checkout de la etiqueta, obtención de la
# imagen aulasvirtuales/backend:<etiqueta>, escalado por etapas y humo. De dónde sale la imagen:
#   (por defecto)  se descarga de IMAGE_REGISTRY_REPO:<etiqueta> (publicada antes con release.sh), se
#                  comprueba (arquitectura y commit) y se reetiqueta con el nombre local
#   --build        emergencia (registro caído): se compila en el servidor con docker compose build
#   --image <tar>  emergencia (sin red al registro): se carga con `docker load -i`
#   --yes          omite la confirmación SOLO si no hay migraciones breaking pendientes
#   --dry-run      imprime los pasos sin ejecutar nada (ni red, ni docker, ni bloqueo)
#
# Variables de entorno: ver lib/deploy-lib.sh, y además BACKUP_SH (defecto: backup.sh de este
# directorio) y BACKUP_ENV_FILE (defecto /etc/default/aulasvirtuales-backup: AGE_RECIPIENT,
# BACKUP_REMOTE... que backup.sh necesita, igual que en cron).
#
# Orden (cada paso aborta con mensaje y no toca lo siguiente): fetch, etiqueta y (modo registro) que la
# imagen exista en el registro -> respaldo pre-deploy-<etiqueta> -> checkout -> migraciones breaking +
# confirmación -> obtener la imagen -> APP_VERSION en el .env y .previous -> up app=1 y readiness ->
# up app=N y healthy -> humo -> Caddy si cambió.
# El respaldo va ANTES del checkout: se hace con el backup.sh y el compose de la versión en marcha
# (los que corresponden a la base que se vuelca) y su manifest anota esa versión, no la nueva.
# .previous (destino de rollback.sh) solo se escribe al activar la versión, y solo si la que estaba
# en marcha es una etiqueta git (en el primer despliegue APP_VERSION=latest no lo es).
# Si algo falla DESPUÉS de cambiar APP_VERSION no se hace rollback solo: se imprime el comando.
#
# umask 077 protege el .env y los temporales, pero NO debe llegar a los archivos que crea git en el
# clon (p. ej. infra/postgres/init-prod/01-app-role.sh debe seguir legible por el usuario postgres):
# todo `git checkout` va en un subshell con umask 022.
set -euo pipefail
umask 077

# shellcheck source=lib/deploy-lib.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib/deploy-lib.sh"

BACKUP_SH="${BACKUP_SH:-$BIN_DIR/backup.sh}"
BACKUP_ENV_FILE="${BACKUP_ENV_FILE:-/etc/default/aulasvirtuales-backup}"

TAG=""
IMAGE_MODE=registry   # de dónde sale la imagen: registry (defecto), build (--build) o tar (--image)
IMAGE_TAR=""
ASSUME_YES=0
DRY_RUN=0
PREVIOUS=""        # versión que estaba en marcha (APP_VERSION del .env antes de empezar)
FLYWAY_BEFORE=""
REPLICAS=2
CHECKED_OUT=0      # el árbol de trabajo ya está en la etiqueta nueva
COMMITTED=0        # APP_VERSION ya apunta a la etiqueta nueva: de aquí en adelante no se deshace el checkout

usage() {
  die "uso: deploy.sh <etiqueta> [--build | --image <archivo.tar>] [--yes] [--dry-run]"
}

# Cualquier salida distinta de 0 antes de cambiar APP_VERSION devuelve el árbol de trabajo a la
# versión que está en marcha (así compose.prod.yml y Caddyfile.api siguen coincidiendo con lo
# desplegado). Siempre se libera el bloqueo.
on_exit() {
  local rc=$?
  trap - EXIT
  if [ "$rc" -ne 0 ] && [ "$CHECKED_OUT" = 1 ] && [ "$COMMITTED" = 0 ] && [ -n "$PREVIOUS" ]; then
    if is_git_tag "$PREVIOUS"; then
      log "deshaciendo el checkout: el árbol de trabajo vuelve a $PREVIOUS"
      (umask 022; git -C "$APP_DIR" checkout -qf "$PREVIOUS") \
        || log "aviso: no se pudo volver a $PREVIOUS; hazlo a mano: git -C $APP_DIR checkout -f $PREVIOUS"
    else
      log "aviso: $PREVIOUS no es una etiqueta git: el checkout no se deshace; el árbol de trabajo se queda en $TAG (el .env sigue en APP_VERSION=$PREVIOUS y lo desplegado no cambió)"
    fi
  fi
  release_lock
  exit "$rc"
}
trap on_exit EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP

parse_args() {
  while [ $# -gt 0 ]; do
    case "$1" in
      --image) [ $# -ge 2 ] || usage; [ "$IMAGE_MODE" != build ] || usage; IMAGE_MODE=tar; IMAGE_TAR="$2"; shift 2 ;;
      --build) [ "$IMAGE_MODE" != tar ] || usage; IMAGE_MODE=build; shift ;;
      --yes) ASSUME_YES=1; shift ;;
      --dry-run) DRY_RUN=1; shift ;;
      -*) usage ;;
      *) [ -z "$TAG" ] || usage; TAG="$1"; shift ;;
    esac
  done
  [ -n "$TAG" ] || usage
  valid_tag "$TAG" || die "etiqueta no válida: $TAG (solo letras, números, punto, guion y guion bajo)"
  COMPOSE_APP_VERSION="$TAG"
}

print_plan() {
  local image_step registry_note=""
  case "$IMAGE_MODE" in
    registry)
      image_step="docker pull <registro>:$TAG, comprobar arquitectura y commit, docker tag <registro>:$TAG $IMAGE_REPO:$TAG y docker rmi <registro>:$TAG   (<registro> = IMAGE_REGISTRY_REPO del .env)"
      registry_note="; comprobar que la imagen <registro>:$TAG existe en el registro (docker manifest inspect)" ;;
    build) image_step="docker compose -f $COMPOSE_FILE --env-file $ENV_FILE build app   (la imagen queda como $IMAGE_REPO:$TAG; se comprueba su arquitectura)" ;;
    tar) image_step="docker images (foto de las etiquetas locales), docker load -i $IMAGE_TAR, comprobar arquitectura y commit (si no sirve, se devuelven las etiquetas que pisó la carga)   y   docker tag <imagen cargada> $IMAGE_REPO:$TAG" ;;
  esac
  cat <<PLAN
deploy.sh $TAG --dry-run: se muestran los pasos; no se ejecuta nada.
 1. git -C $APP_DIR fetch --tags; comprobar que la etiqueta $TAG existe; leer la versión de Flyway aplicada$registry_note
 2. leer la versión en marcha (APP_VERSION del .env); .previous se escribirá en el paso 7
 3. $BACKUP_SH pre-deploy-$TAG   (con el árbol de la versión en marcha; si falla, se detiene todo)
 4. git -C $APP_DIR checkout -f $TAG
 5. listar las migraciones breaking o sin cabecera pendientes y pedir confirmación (--yes solo la omite si no hay ninguna)
 6. $image_step
 7. escribir APP_VERSION=$TAG en $ENV_FILE y la versión anterior en $ENV_DIR/.previous (solo si es una etiqueta git)
 8. docker compose up -d --no-deps --scale app=1 app; esperar readiness (tope ${WAIT_TIMEOUT}s)
    (la API no responde hasta que la JVM nueva esté lista: ~1-2 min; no interrumpir)
 9. docker compose up -d --scale app=$(app_replicas); esperar que todos estén healthy
    (recrea también caddy si su definición cambió; Postgres ya no está en este compose: vive en el CT 117, docs/deploy.md §6.13)
10. humo de solo lectura: readiness de app y platform-app, jwks.json y, si hay APP_BASE_DOMAIN, readiness por Caddy
11. si Caddyfile.api cambió (sha256 guardado en $ENV_DIR/.caddyfile.sha256): up -d --no-deps --force-recreate caddy
12. resumen: versión anterior, nueva y Flyway antes/después
PLAN
}

# --- pasos ----------------------------------------------------------------------------------------

# Hasta aquí no se ha tocado nada: cualquier problema se detecta antes del primer cambio.
preflight() {
  local nested
  command -v git >/dev/null 2>&1 || die "falta git"
  command -v docker >/dev/null 2>&1 || die "falta docker"
  [ -d "$APP_DIR/.git" ] || [ -f "$APP_DIR/.git" ] || die "$APP_DIR no es un clon de git"
  [ -f "$ENV_FILE" ] || die "no existe $ENV_FILE"
  [ -f "$COMPOSE_FILE" ] || log "aviso: aún no existe $COMPOSE_FILE (aparecerá con el checkout)"
  check_wait_settings
  REPLICAS="$(app_replicas)"
  if [ "$IMAGE_MODE" = tar ]; then [ -f "$IMAGE_TAR" ] || die "no existe el archivo de imagen $IMAGE_TAR"; fi
  log "git fetch --tags"
  git -C "$APP_DIR" fetch --tags --quiet || die "git fetch --tags falló"
  git -C "$APP_DIR" rev-parse -q --verify "refs/tags/$TAG^{commit}" >/dev/null \
    || die "la etiqueta $TAG no existe en el repositorio"
  nested="$(migrations_nested_in_tag "$APP_DIR" "$TAG")" || die "no se pudo leer el árbol de $TAG"
  if [ -n "$nested" ]; then
    die "$TAG tiene migraciones en subdirectorios de $MIGRATIONS_PATH (no soportado: deben estar planas, o este script no las analiza):"$'\n'"$nested"
  fi
  FLYWAY_BEFORE="$(flyway_applied_version)" \
    || die "no se pudo leer la versión de Flyway de la base (¿postgres está arriba? En un primer despliegue usa FLYWAY_VERSION_OVERRIDE=0)"
  PREVIOUS="$(env_value APP_VERSION)"
  log "versión en marcha: ${PREVIOUS:-ninguna}; Flyway aplicado: V$FLYWAY_BEFORE; destino: $TAG"
  if [ -n "$PREVIOUS" ] && [ "$PREVIOUS" != "$TAG" ] && ! is_git_tag "$PREVIOUS"; then
    log "aviso: $PREVIOUS no es una etiqueta git (primer despliegue): rollback.sh no podrá volver a ella; la vuelta atrás será manual (docs/deploy.md §6.12, paso 5)"
  fi
  preflight_image
}

# Comprobaciones de la imagen, todavía sin tocar nada: la arquitectura del servidor se necesita en los
# tres modos; solo en modo registro hace falta además que IMAGE_REGISTRY_REPO esté bien y la etiqueta publicada.
preflight_image() {
  local repo
  server_arch >/dev/null
  [ "$IMAGE_MODE" = registry ] || return 0
  repo="$(registry_repo)"
  [ -n "$repo" ] || die "falta IMAGE_REGISTRY_REPO en $ENV_FILE: defínela (p. ej. ghcr.io/<cuenta>/<nombre>) o usa --build / --image <tar>"
  valid_registry_repo "$repo" || die "IMAGE_REGISTRY_REPO no es válida: '$repo' (esperada: nombre sin etiqueta, en minúsculas, p. ej. ghcr.io/<cuenta>/<nombre>)"
  log "comprobando que $repo:$TAG está en el registro"
  registry_has "$TAG" \
    || die "la imagen $repo:$TAG no está en el registro o este servidor no tiene sesión (docker login): publícala con 'make release TAG=$TAG' en tu máquina, o usa --build / --image <tar>${REGISTRY_ERR:+ (docker dijo: $REGISTRY_ERR)}"
}

checkout_tag() {
  log "git checkout -f $TAG"
  (umask 022; git -C "$APP_DIR" checkout -f "$TAG") || die "git checkout -f $TAG falló"
  CHECKED_OUT=1
}

take_backup() {
  local label="pre-deploy-$TAG" dump
  log "respaldo previo: $label"
  # Las variables de backup.sh (AGE_RECIPIENT, BACKUP_REMOTE...) se cargan como lo hace cron, solo para este proceso.
  if [ -f "$BACKUP_ENV_FILE" ]; then
    dump="$( set -a; . "$BACKUP_ENV_FILE" && set +a && "$BACKUP_SH" "$label" )" || dump=""
  else
    dump="$("$BACKUP_SH" "$label")" || dump=""
  fi
  [ -n "$dump" ] || die "el respaldo previo falló: no se despliega nada (el respaldo es la red de seguridad del rollback)"
  log "respaldo listo: $dump"
}

confirm_migrations() {
  local pending nested answer=""
  nested="$(migrations_nested "$APP_DIR/$MIGRATIONS_PATH")"
  [ -z "$nested" ] || die "hay migraciones en subdirectorios (no soportado; deben estar planas):"$'\n'"$nested"
  pending="$(breaking_pending "$APP_DIR/$MIGRATIONS_PATH" "$FLYWAY_BEFORE")" \
    || die "no se pudieron analizar las migraciones de $TAG"
  if [ -n "$pending" ]; then
    {
      echo "Migraciones breaking (o sin cabecera '-- compat: additive') pendientes de aplicar con $TAG:"
      printf '  %s\n' $pending
      echo "Tras aplicarlas, rollback.sh se negará a volver atrás: la salida sería restore.sh con el respaldo pre-deploy-$TAG."
    } >&2
  elif [ "$ASSUME_YES" = 1 ]; then
    log "no hay migraciones breaking pendientes; --yes: sin confirmación"
    return 0
  fi
  printf '¿Desplegar %s? [si/no] ' "$TAG" >&2
  read -r answer || true
  case "$answer" in
    si|sí|SI|Si|s|S|yes|YES|y|Y) ;;
    *) die "despliegue cancelado (nada se ha descargado, construido ni arrancado)" ;;
  esac
}

# undo_load <referencia cargada> <foto>: la imagen que cargó docker load no sirve; deja las etiquetas
# locales como estaban. <foto> son las líneas «referencia id» de `docker images` tomadas ANTES de cargar:
# si la referencia estaba, se le devuelve su id (docker load la pisó: puede ser la versión en marcha o
# el destino de .previous); si no estaba, se quita. Si lo cargado es un id sin nombre que ya existía, no
# se toca. Imprime qué hizo, para el mensaje de error.
undo_load() {
  local ref="$1" snapshot="$2" prev_id
  prev_id="$(printf '%s\n' "$snapshot" | awk -v r="$ref" '$1 == r && !seen { print $2; seen = 1 }')"
  if [ -n "$prev_id" ]; then
    if docker tag "$prev_id" "$ref" >/dev/null 2>&1; then
      echo "se restauró $ref a la imagen que tenía antes ($prev_id)"
    else
      echo "no se pudo restaurar $ref; restáurala a mano: docker tag $prev_id $ref"
    fi
  elif printf '%s\n' "$snapshot" | awk -v r="$ref" '$2 == r { found = 1 } END { exit !found }'; then
    echo "$ref ya existía antes de cargar el archivo: no se quita"
  elif docker rmi "$ref" >/dev/null 2>&1; then
    echo "se quitó $ref, que no existía antes de cargar el archivo"
  else
    echo "no se pudo quitar $ref, que no existía antes de cargar el archivo; quítala a mano: docker rmi $ref"
  fi
}

obtain_image() {
  local out ref snapshot undone
  case "$IMAGE_MODE" in
    registry)
      fetch_image "$TAG" || die "no se pudo obtener una imagen válida de $(registry_repo):$TAG; el .env sigue en ${PREVIOUS:-la versión anterior}"
      ;;
    build)
      log "docker compose build app (puede tardar varios minutos)"
      compose build app || die "el build falló; el .env sigue en ${PREVIOUS:-la versión anterior}"
      verify_image "$IMAGE_REPO:$TAG" "$TAG" arch || die "la imagen compilada no sirve en este servidor; el .env sigue en ${PREVIOUS:-la versión anterior}"
      ;;
    tar)
      # docker load pisa el nombre que traiga el tar, sea cual sea (también otra versión local): se toma una
      # foto de todas las referencias locales con su id para devolverlas si la imagen cargada no sirve.
      snapshot="$(docker images --no-trunc --format '{{.Repository}}:{{.Tag}} {{.ID}}')" \
        || die "no se pudieron listar las imágenes locales (docker images); no se carga nada"
      log "docker load -i $IMAGE_TAR"
      out="$(docker load -i "$IMAGE_TAR")" || die "docker load falló"
      ref="$(printf '%s\n' "$out" | sed -n -e 's/^Loaded image: //p' -e 's/^Loaded image ID: //p' | tail -n 1)"
      [ -n "$ref" ] || die "no se pudo saber qué imagen cargó docker load"
      if ! verify_image "$ref" "$TAG" lenient; then
        undone="$(undo_load "$ref" "$snapshot")"
        die "la imagen de $IMAGE_TAR no sirve para desplegar $TAG ($undone); el .env sigue en ${PREVIOUS:-la versión anterior}"
      fi
      if [ "$ref" != "$IMAGE_REPO:$TAG" ]; then
        docker tag "$ref" "$IMAGE_REPO:$TAG" || die "docker tag $ref $IMAGE_REPO:$TAG falló"
      fi
      ;;
  esac
  docker image inspect "$IMAGE_REPO:$TAG" >/dev/null 2>&1 || die "no existe la imagen $IMAGE_REPO:$TAG tras obtenerla"
}

# Desde aquí el .env apunta a la versión nueva: si algo falla se informa, nunca se vuelve atrás solo.
# Es el punto de no retorno: solo ahora se pisa .previous (un despliegue abortado antes no pierde el
# destino de rollback) y solo si la versión que estaba en marcha es una etiqueta git que rollback.sh
# pueda usar (en el primer despliegue es `latest`, y entonces .previous se deja como estaba).
activate_version() {
  set_env_var APP_VERSION "$TAG"
  COMMITTED=1
  log "APP_VERSION=$TAG escrita en $ENV_FILE"
  if [ -z "$PREVIOUS" ] || [ "$PREVIOUS" = "$TAG" ]; then
    log ".previous se conserva: ${PREVIOUS:-no hay versión en marcha} no es una versión anterior a $TAG"
  elif is_git_tag "$PREVIOUS"; then
    printf '%s\n' "$PREVIOUS" > "$ENV_DIR/.previous" || log "aviso: no se pudo escribir $ENV_DIR/.previous; rollback.sh necesitará la etiqueta como argumento: $PREVIOUS"
  else
    log ".previous se conserva: $PREVIOUS no es una etiqueta git, rollback.sh no puede volver a ella"
  fi
}

fail_after_switch() {
  log "ERROR: $*"
  log "NO se ha hecho rollback automático. Estado: APP_VERSION=$TAG, árbol en $TAG."
  if [ -n "$PREVIOUS" ] && [ "$PREVIOUS" != "$TAG" ]; then
    if is_git_tag "$PREVIOUS"; then
      log "Para volver a $PREVIOUS: bash $BIN_DIR/rollback.sh $PREVIOUS   (se negará si $TAG aplicó migraciones breaking: ver su mensaje)"
    else
      log "$PREVIOUS no es una etiqueta git: rollback.sh no puede volver a ella. Para volver a $PREVIOUS a mano (si $TAG aplicó migraciones breaking, antes restore.sh con el respaldo pre-deploy-$TAG):"
      manual_way_back "$PREVIOUS"
    fi
  else
    log "Para volver atrás: bash $BIN_DIR/rollback.sh <etiqueta>"
  fi
  exit 1
}

start_canary() {
  log "arrancando UNA réplica de app con $TAG (aplica las migraciones de Flyway)"
  compose up -d --no-deps --scale app=1 app || fail_after_switch "docker compose up (app=1) falló"
  if ! wait_for readiness_ok app; then
    compose logs --tail=40 app </dev/null >&2 || true
    fail_after_switch "app no llegó a readiness en ${WAIT_TIMEOUT}s"
  fi
  log "app=1 lista"
}

scale_up() {
  log "escalando: app=$REPLICAS y el resto de servicios"
  compose up -d --scale app="$REPLICAS" || fail_after_switch "docker compose up (app=$REPLICAS) falló"
  wait_for all_healthy "$REPLICAS" || fail_after_switch "los contenedores no llegaron a healthy en ${WAIT_TIMEOUT}s"
  log "todos healthy"
}

run_smoke() {
  log "humo (solo lectura)"
  wait_for smoke_check || fail_after_switch "el humo falló"
}

refresh_caddy() {
  local file="$APP_DIR/infra/caddy/Caddyfile.api" sha_file="$ENV_DIR/.caddyfile.sha256" new old=""
  [ -f "$file" ] || { log "aviso: no existe $file; se omite Caddy"; return 0; }
  new="$(sha256_of "$file")"
  if [ -f "$sha_file" ]; then old="$(cat "$sha_file")"; fi
  if [ "$new" = "$old" ]; then
    log "Caddyfile.api sin cambios: Caddy no se recrea"
    return 0
  fi
  log "Caddyfile.api cambió (o no había sha guardado): recreando caddy"
  compose up -d --no-deps --force-recreate caddy || fail_after_switch "no se pudo recrear caddy"
  wait_for smoke_edge || fail_after_switch "Caddy no responde tras recrearse"
  printf '%s\n' "$new" > "$sha_file"
}

summary() {
  local after
  after="$(flyway_applied_version 2>/dev/null)" || after="desconocida"
  log "despliegue completado"
  log "  versión anterior: ${PREVIOUS:-ninguna}"
  log "  versión nueva:    $TAG"
  log "  Flyway:           V$FLYWAY_BEFORE -> V$after"
  if [ -z "$PREVIOUS" ]; then
    :
  elif is_git_tag "$PREVIOUS"; then
    log "  para volver atrás: bash $BIN_DIR/rollback.sh"
  else
    log "  $PREVIOUS no es una etiqueta git (primer despliegue): rollback.sh no puede volver a ella. Para volver atrás a mano:"
    manual_way_back "$PREVIOUS"
  fi
}

main() {
  parse_args "$@"
  if [ "$DRY_RUN" = 1 ]; then print_plan; exit 0; fi
  take_lock
  preflight
  take_backup
  checkout_tag
  confirm_migrations
  obtain_image
  activate_version
  start_canary
  scale_up
  run_smoke
  refresh_caddy
  summary
}

main "$@"
