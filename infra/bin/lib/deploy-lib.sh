#!/usr/bin/env bash
# Funciones comunes de deploy.sh y rollback.sh. Se carga con `source`.
# Portable entre Linux y macOS (bash 3.2): sin opciones exclusivas de GNU.
#
# Variables de entorno (todas con valor por defecto de producción):
#   APP_DIR         clon de solo lectura del repositorio (/opt/aulasvirtuales)
#   ENV_DIR         directorio del .env y del estado del despliegue (.previous, .caddyfile.sha256)
#   ENV_FILE        .env de producción (defecto $ENV_DIR/.env; fuera del clon)
#   COMPOSE_FILE    compose de producción (defecto $APP_DIR/infra/compose.prod.yml)
#   LOCK_DIR        bloqueo contra despliegues simultáneos (defecto /var/lock/aulasvirtuales-deploy.lock)
#   APP_REPLICAS    réplicas de `app` (defecto: la del .env, o 2)
#   WAIT_TIMEOUT / WAIT_INTERVAL   tope y periodo, en segundos, de las esperas (300 / 5)
#   FLYWAY_VERSION_OVERRIDE        versión de Flyway aplicada, sin consultar la base (pruebas)
#   IMAGE_REGISTRY_REPO  imagen del backend en el registro, sin etiqueta (p. ej. ghcr.io/<cuenta>/<nombre>);
#                   si no está en el entorno se lee del .env. La usan deploy.sh en su modo por defecto y
#                   rollback.sh cuando le falta la imagen local y la descarga.
#   BACKUP_DIR      dónde buscar los dumps pre-deploy-* al sugerir un restore (rollback.sh)

LIB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BIN_DIR="$(dirname "$LIB_DIR")"

APP_DIR="${APP_DIR:-/opt/aulasvirtuales}"
if [ -z "${ENV_DIR:-}" ]; then
  if [ -n "${ENV_FILE:-}" ]; then ENV_DIR="$(dirname "$ENV_FILE")"; else ENV_DIR=/opt/aulasvirtuales-env; fi
fi
ENV_FILE="${ENV_FILE:-$ENV_DIR/.env}"
COMPOSE_FILE="${COMPOSE_FILE:-$APP_DIR/infra/compose.prod.yml}"
LOCK_DIR="${LOCK_DIR:-/var/lock/aulasvirtuales-deploy.lock}"
export APP_DIR ENV_DIR ENV_FILE COMPOSE_FILE

# shellcheck source=common.sh
source "$LIB_DIR/common.sh"
# shellcheck source=migrations.sh
source "$LIB_DIR/migrations.sh"

IMAGE_REPO="aulasvirtuales/backend"
# Marca de commit que se comprueba. Es propia del proyecto (la pone release.sh): una marca OCI como
# org.opencontainers.image.revision la puede heredar la imagen base y haría fallar las imágenes locales.
REVISION_LABEL="cloud.aulasvirtuales.revision"
WAIT_TIMEOUT="${WAIT_TIMEOUT:-300}"
WAIT_INTERVAL="${WAIT_INTERVAL:-5}"
LOCK_HELD=0
COMPOSE_APP_VERSION=""   # versión con la que se interpola el compose (defecto: la del .env)

# --- imagen: registro y comprobación ----------------------------------------------------------------
# registry_repo: IMAGE_REGISTRY_REPO del entorno del proceso o, si no, del .env; vacío si no hay.
registry_repo() {
  local r="${IMAGE_REGISTRY_REPO:-}"
  [ -n "$r" ] || r="$(env_value IMAGE_REGISTRY_REPO)"
  printf '%s\n' "$r"
}

# server_arch: arquitectura de este servidor en la notación de Docker (amd64|arm64); otra: aborta.
server_arch() {
  local m
  m="$(uname -m)"
  case "$m" in
    x86_64|amd64) echo amd64 ;;
    aarch64|arm64) echo arm64 ;;
    *) die "arquitectura del servidor no soportada: $m (solo amd64 y arm64)" ;;
  esac
}

# image_field <ref> <plantilla>: valor de la plantilla; vacío si la imagen no existe o no hay valor.
image_field() {
  local v
  v="$(docker image inspect --format "$2" "$1" 2>/dev/null)" || v=""
  [ "$v" != "<no value>" ] || v=""
  printf '%s\n' "$v"
}
image_id() { image_field "$1" '{{.Id}}'; }
image_arch() { image_field "$1" '{{.Architecture}}'; }
image_revision() { image_field "$1" "{{index .Config.Labels \"$REVISION_LABEL\"}}"; }

# verify_image <ref> <etiqueta> <strict|lenient|arch>: 0 si la imagen sirve para desplegar <etiqueta>.
# No llama a die: el motivo del fallo va por log y el que llama decide qué hacer.
#   Arquitectura (siempre): la de la imagen debe ser la de este servidor (evita el `exec format error`).
#   Commit: la marca $REVISION_LABEL contra el commit de la etiqueta en APP_DIR.
#     strict  exige la marca e igualdad; lenient falla solo si la marca existe y difiere (si falta, avisa);
#     arch    no mira el commit (la imagen se acaba de compilar desde el árbol de la etiqueta).
verify_image() {
  local ref="$1" tag="$2" mode="$3" want have expected rev
  want="$(server_arch)" || return 1
  have="$(image_arch "$ref")"
  if [ -z "$have" ]; then
    log "no se pudo leer la arquitectura de la imagen $ref"
    return 1
  fi
  if [ "$have" != "$want" ]; then
    log "la arquitectura de la imagen $ref es $have y la de este servidor es $want: no arrancaría"
    return 1
  fi
  if [ "$mode" = arch ]; then return 0; fi
  expected="$(git -C "$APP_DIR" rev-parse --verify -q "refs/tags/$tag^{commit}" 2>/dev/null)" || expected=""
  if [ -z "$expected" ]; then
    log "no se pudo resolver el commit de la etiqueta $tag para comprobar la imagen $ref"
    return 1
  fi
  rev="$(image_revision "$ref")"
  case "$mode" in
    strict)
      if [ -z "$rev" ]; then
        log "la imagen $ref no trae la marca $REVISION_LABEL: no se puede comprobar de qué commit sale"
        return 1
      fi ;;
    lenient)
      if [ -z "$rev" ]; then
        log "aviso: la imagen $ref no trae la marca $REVISION_LABEL: no se puede comprobar de qué commit sale"
        return 0
      fi ;;
    *) log "modo de comprobación desconocido: $mode"; return 1 ;;
  esac
  if [ "$rev" != "$expected" ]; then
    log "el commit de la imagen $ref ($rev) no es el de la etiqueta $tag ($expected)"
    return 1
  fi
  return 0
}

# registry_has <etiqueta>: la etiqueta existe en el registro (y este servidor puede leerlo). Sin salida.
# Si no, deja en REGISTRY_ERR la última línea no vacía del stderr de docker (vacía si no dijo nada): es
# lo que distingue «no publicada» de una sesión caducada, un fallo de DNS o de proxy.
REGISTRY_ERR=""
registry_has() {
  local err
  if err="$(docker manifest inspect "$(registry_repo):$1" 2>&1 >/dev/null)"; then
    REGISTRY_ERR=""
    return 0
  fi
  REGISTRY_ERR="$(printf '%s\n' "$err" | sed '/^[[:space:]]*$/d' | tail -n 1)"
  return 1
}

# fetch_image <etiqueta>: descarga <registro>:<etiqueta>, la comprueba y la reetiqueta como
# $IMAGE_REPO:<etiqueta>; después quita el alias del registro (si no se puede, solo avisa). Si algo
# falla devuelve 1 y NO toca $IMAGE_REPO:<etiqueta> (el alias descargado sí se quita).
fetch_image() {
  local tag="$1" remote local_ref
  remote="$(registry_repo):$tag"
  local_ref="$IMAGE_REPO:$tag"
  log "docker pull $remote"
  if ! docker pull "$remote"; then
    log "docker pull $remote falló"
    return 1
  fi
  if ! verify_image "$remote" "$tag" strict; then
    log "la imagen $remote no pasó la comprobación; no se usa"
    docker rmi "$remote" >/dev/null 2>&1 || log "aviso: no se pudo quitar el alias $remote; quítalo a mano: docker rmi $remote"
    return 1
  fi
  if ! docker tag "$remote" "$local_ref"; then
    log "docker tag $remote $local_ref falló"
    docker rmi "$remote" >/dev/null 2>&1 || log "aviso: no se pudo quitar el alias $remote; quítalo a mano: docker rmi $remote"
    return 1
  fi
  docker rmi "$remote" >/dev/null 2>&1 || log "aviso: no se pudo quitar el alias $remote; quítalo a mano: docker rmi $remote"
  return 0
}

# is_git_tag <nombre>: el clon local (APP_DIR) tiene una etiqueta git con ese nombre. Un APP_VERSION
# que no lo es (p. ej. `latest`, la del .env de la transición) no sirve de destino de rollback.sh.
is_git_tag() {
  git -C "$APP_DIR" rev-parse -q --verify "refs/tags/$1^{commit}" >/dev/null 2>&1
}

# manual_way_back <versión>: cómo volver a mano a una versión que rollback.sh no puede usar (no es una
# etiqueta git): la imagen local ya existe, así que basta recrear con ella y devolverla al .env.
manual_way_back() {
  log "  APP_VERSION=$1 docker compose -f $COMPOSE_FILE --env-file $ENV_FILE up -d --no-build --scale app=$(app_replicas)"
  log "  y vuelve a escribir APP_VERSION=$1 en $ENV_FILE (docs/deploy.md §6.12, paso 5)"
}

check_wait_settings() {
  case "$WAIT_TIMEOUT$WAIT_INTERVAL" in ''|*[!0-9]*) die "WAIT_TIMEOUT y WAIT_INTERVAL deben ser enteros" ;; esac
  [ "$WAIT_INTERVAL" -ge 1 ] || die "WAIT_INTERVAL debe ser >= 1"
}

# --- bloqueo --------------------------------------------------------------------------------------
take_lock() {
  [ -d "$(dirname "$LOCK_DIR")" ] || die "no existe el directorio del bloqueo: $(dirname "$LOCK_DIR")"
  if mkdir "$LOCK_DIR" 2>/dev/null; then
    LOCK_HELD=1
    printf '%s\n' "$$" > "$LOCK_DIR/pid" 2>/dev/null || true
  else
    die "hay otro despliegue o rollback en curso (bloqueo $LOCK_DIR, pid $(cat "$LOCK_DIR/pid" 2>/dev/null || echo desconocido)). Si estás seguro de que no hay ninguno, borra el bloqueo con: rm -rf $LOCK_DIR"
  fi
}

release_lock() {
  if [ "$LOCK_HELD" = 1 ]; then
    rm -f "$LOCK_DIR/pid"
    rmdir "$LOCK_DIR" 2>/dev/null || true
    LOCK_HELD=0
  fi
}

# --- .env --------------------------------------------------------------------------------------------
# env_value <NOMBRE>: último valor de NOMBRE en el .env (sin comillas); vacío si no está.
env_value() {
  [ -f "$ENV_FILE" ] || return 0
  grep -E "^$1=" "$ENV_FILE" | tail -n 1 | cut -d= -f2- | tr -d "\"'" || true
}

# set_env_var <NOMBRE> <valor>: fija NOMBRE=valor en el .env (una sola línea). Es atómico: el nuevo
# contenido se escribe completo en un temporal 0600 DEL MISMO DIRECTORIO y se reemplaza el .env con
# `mv -f` (rename). Si algo falla antes del rename el .env original queda intacto; el temporal (copia
# de los secretos) se borra. El modo resultante es siempre 0600, el documentado para este archivo.
set_env_var() {
  local name="$1" value="$2" tmp
  tmp="$(mktemp "$(dirname "$ENV_FILE")/.env.XXXXXX")" || die "no se pudo crear un temporal junto a $ENV_FILE"
  chmod 600 "$tmp" || { rm -f "$tmp"; die "no se pudo fijar el modo 600 del temporal $tmp"; }
  if [ -f "$ENV_FILE" ]; then
    awk -v n="$name" -v v="$value" '
      index($0, n "=") == 1 { if (!done) { print n "=" v; done = 1 }; next }
      { print }
      END { if (!done) print n "=" v }' "$ENV_FILE" > "$tmp" || { rm -f "$tmp"; die "no se pudo preparar el nuevo .env ($ENV_FILE queda intacto)"; }
  else
    printf '%s=%s\n' "$name" "$value" > "$tmp" || { rm -f "$tmp"; die "no se pudo preparar el nuevo .env"; }
  fi
  mv -f "$tmp" "$ENV_FILE" || { rm -f "$tmp"; die "no se pudo reemplazar $ENV_FILE ($ENV_FILE queda intacto)"; }
}

# app_replicas: APP_REPLICAS del entorno, si no del .env, si no 2.
app_replicas() {
  local n="${APP_REPLICAS:-}"
  [ -n "$n" ] || n="$(env_value APP_REPLICAS)"
  [ -n "$n" ] || n=2
  case "$n" in ''|*[!0-9]*|0) die "APP_REPLICAS debe ser un entero >= 1 (vale '$n')" ;; esac
  printf '%s\n' "$n"
}

# --- compose y Flyway ------------------------------------------------------------------------------------
# compose <args...>: docker compose del proyecto de producción. APP_VERSION se pasa por el entorno del
# proceso (tiene prioridad sobre --env-file) para que el build y el up coincidan con la etiqueta destino.
compose() {
  APP_VERSION="${COMPOSE_APP_VERSION:-$(env_value APP_VERSION)}" \
    docker compose -f "$COMPOSE_FILE" --env-file "$ENV_FILE" "$@"
}

# flyway_applied_version: versión más alta aplicada con éxito; falla si no se puede leer.
flyway_applied_version() {
  local v
  if [ -n "${FLYWAY_VERSION_OVERRIDE:-}" ]; then
    v="$FLYWAY_VERSION_OVERRIDE"
  else
    v="$(pg psql -U aulas -d aulas -Atc 'SELECT max(version::int) FROM flyway_schema_history WHERE success' </dev/null 2>/dev/null)" || return 1
  fi
  case "$v" in ''|*[!0-9]*) return 1 ;; esac
  printf '%s\n' "$v"
}

# --- esperas y humo ------------------------------------------------------------------------------------------
# wait_for <comando...>: repite el comando cada WAIT_INTERVAL s hasta WAIT_TIMEOUT s; 0 si alguna vez tuvo éxito.
wait_for() {
  local n=0 max=$((WAIT_TIMEOUT / WAIT_INTERVAL))
  [ "$max" -ge 1 ] || max=1
  while :; do
    if "$@"; then return 0; fi
    n=$((n + 1))
    [ "$n" -lt "$max" ] || return 1
    sleep "$WAIT_INTERVAL"
  done
}

# readiness_ok <servicio>: el endpoint de readiness responde dentro del contenedor.
readiness_ok() {
  compose exec -T "$1" curl -fsS http://localhost:8080/actuator/health/readiness </dev/null >/dev/null 2>&1
}

# all_healthy <réplicas-de-app>: app tiene al menos esa cantidad de contenedores y todos
# (más platform-app) están `healthy`.
all_healthy() {
  local want="$1" svc id n status
  for svc in app platform-app; do
    n=0
    for id in $(compose ps -q "$svc" </dev/null 2>/dev/null); do
      n=$((n + 1))
      status="$(docker inspect -f '{{.State.Health.Status}}' "$id" 2>/dev/null || true)"
      [ "$status" = healthy ] || return 1
    done
    if [ "$svc" = app ]; then [ "$n" -ge "$want" ] || return 1; else [ "$n" -ge 1 ] || return 1; fi
  done
  return 0
}

# smoke_edge: readiness a través de Caddy (solo si el .env define APP_BASE_DOMAIN).
smoke_edge() {
  local domain
  domain="$(env_value APP_BASE_DOMAIN)"
  [ -n "$domain" ] || return 0
  curl -fsS -m 15 -o /dev/null "https://api.$domain/actuator/health/readiness" </dev/null 2>/dev/null
}

# smoke_check: humo de SOLO LECTURA (no registra tenants ni escribe nada): readiness de app y
# platform-app, JWKS desde app y, si hay dominio, readiness por Caddy. Las pruebas lo sustituyen
# con un docker/curl falsos.
smoke_check() {
  local host
  host="$(env_value APP_BASE_DOMAIN)"
  readiness_ok app || { log "humo: app no responde en /actuator/health/readiness"; return 1; }
  readiness_ok platform-app || { log "humo: platform-app no responde en /actuator/health/readiness"; return 1; }
  # JWKS es un endpoint de PLATAFORMA: sin la cabecera Host del dominio base el API responde 404 (visto en el primer
  # despliegue real). El BFF y Caddy la mandan; aquí se manda a mano.
  compose exec -T app curl -fsS -H "Host: ${host:-localhost}" http://localhost:8080/.well-known/jwks.json </dev/null >/dev/null 2>&1 \
    || { log "humo: app no sirve /.well-known/jwks.json"; return 1; }
  smoke_edge || { log "humo: Caddy no responde en https://api.$(env_value APP_BASE_DOMAIN)/actuator/health/readiness"; return 1; }
  return 0
}
