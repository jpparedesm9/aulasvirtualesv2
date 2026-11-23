#!/usr/bin/env bash
# Funciones comunes de los scripts de infra/bin. Se carga con `source`.
# Portable entre Linux y macOS: sin opciones exclusivas de GNU.

# Ejecuta comandos dentro del contenedor de postgres, hablando por el socket local
# como el superusuario `aulas`. Se puede sustituir con PG_EXEC (el arnés de prueba
# lo apunta a un contenedor suelto).
COMPOSE_FILE="${COMPOSE_FILE:-/opt/aulasvirtuales/infra/compose.prod.yml}"
ENV_FILE="${ENV_FILE:-/opt/aulasvirtuales-env/.env}"
# En producción Postgres vive en su propio CT (10.100.0.2): si existe /etc/aulasvirtuales/db-ssh.env, PG_EXEC es
# lib/pg-ssh.sh, que ejecuta el mismo comando allí por SSH. Sin ese archivo (desarrollo, pruebas) se usa el servicio
# `postgres` del compose, como siempre. Una PG_EXEC definida en el entorno gana sobre las dos.
_COMMON_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [ -z "${PG_EXEC:-}" ] && [ -r "${DB_SSH_CONF:-/etc/aulasvirtuales/db-ssh.env}" ]; then
  PG_EXEC="${_COMMON_DIR}/pg-ssh.sh"
fi
PG_EXEC="${PG_EXEC:-docker compose -f ${COMPOSE_FILE} --env-file ${ENV_FILE} exec -T postgres}"

log() {
  printf '%s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*" >&2
}

die() {
  printf 'ERROR: %s\n' "$*" >&2
  exit 1
}

# pg <cmd...>: ejecuta <cmd...> con ${PG_EXEC} como prefijo (sin comillas a propósito:
# PG_EXEC es un comando con argumentos). La entrada estándar pasa al comando.
pg() {
  # shellcheck disable=SC2086
  ${PG_EXEC} "$@"
}

# ping_hc <url> [fail]: latido a Healthchecks.io; no hace nada si la URL está vacía.
# Un fallo del latido nunca debe tumbar el trabajo que se está vigilando.
ping_hc() {
  local url="${1:-}" kind="${2:-}"
  [ -n "$url" ] || return 0
  url="${url%/}"
  [ "$kind" = "fail" ] && url="$url/fail"
  curl -fsS -m 10 --retry 3 -o /dev/null "$url" || log "aviso: no se pudo enviar el latido a $url"
  return 0
}

# sha256_of <archivo>: suma SHA-256 en hexadecimal (sha256sum en Linux, shasum en macOS).
sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | cut -d' ' -f1
  else
    shasum -a 256 "$1" | cut -d' ' -f1
  fi
}

# bytes_of <archivo>: tamaño en bytes.
bytes_of() {
  wc -c < "$1" | tr -d ' '
}

# json_str <texto>: escapa comillas y barras para incrustar en una cadena JSON.
json_str() {
  printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g'
}

# Los dos validadores fijan LC_ALL=C: con un locale UTF-8 (el de una terminal normal de Mac), bash 3.2
# interpreta [a-z] y [A-Z] según el orden del locale y aceptaría mayúsculas o letras acentuadas.

# valid_tag <etiqueta>: sirve a la vez de etiqueta git, de etiqueta de imagen y de etiqueta de respaldo.
valid_tag() {
  local LC_ALL=C
  case "$1" in
    ''|[.-]*|*[!A-Za-z0-9._-]*) return 1 ;;
  esac
  return 0
}

# valid_registry_repo <repo>: nombre de imagen de registro SIN etiqueta (p. ej. ghcr.io/cuenta/nombre):
# minúsculas, dígitos y . _ - / ; el `:` solo vale como puerto del host (antes de la última `/`);
# no vacío, no empieza por `-`, `/` ni `.`, sin componentes vacíos (`//`), no acaba en `/` y no lleva
# `:etiqueta` al final.
valid_registry_repo() {
  local LC_ALL=C
  local last
  case "$1" in
    ''|[-/.]*|*/|*//*|*[!a-z0-9._/:-]*) return 1 ;;
  esac
  last="${1##*/}"
  case "$last" in *:*) return 1 ;; esac
  return 0
}
