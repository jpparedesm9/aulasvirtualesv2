#!/usr/bin/env bash
# Comprobaciones de solo lectura de la comunidad del curso (foro). Uso: API=https://api.aulasvirtuales.cloud [USER_TOKEN=... COURSE_ID=...] ./infra/smoke-forum.sh
# Solo hace GET; no crea ni modifica ningún dato.
# Sin sesión: /forum/space y /forum/topics de un curso deben responder 401 (se usa un id de curso ficticio si no se da COURSE_ID).
# Con USER_TOKEN (token de acceso de un usuario de institución) y COURSE_ID (curso en el que ese usuario puede ver la comunidad):
# /forum/space devuelve "writable" y "canPost", y /forum/topics devuelve "items". El token nunca se imprime.
set -euo pipefail
API="${API:?API es obligatoria}"
need_code() { [[ -n "$2" && "$2" != 000 ]] || fail "$1: sin respuesta (error de red o de TLS)"; }
ok() { echo "OK    $*"; }
fail() { echo "FALLO $*"; exit 1; }

COURSE="${COURSE_ID:-00000000-0000-0000-0000-000000000000}"
[[ "$COURSE" =~ ^[0-9a-fA-F-]{36}$ ]] || fail "COURSE_ID no es un uuid"

for path in space topics; do
  code=$(curl -s -o /dev/null -w '%{http_code}' "$API/api/tenant/courses/$COURSE/forum/$path" || true)
  need_code "forum/$path sin sesión" "$code"
  [[ "$code" == 401 ]] || fail "forum/$path sin sesión: HTTP $code (se esperaba 401)"
  ok "forum/$path exige sesión (HTTP 401)"
done

if [[ -n "${USER_TOKEN:-}" && -n "${COURSE_ID:-}" ]]; then
  body=$(curl -s -H "Authorization: Bearer $USER_TOKEN" "$API/api/tenant/courses/$COURSE/forum/space" || true)
  [[ "$body" == *'"writable"'* && "$body" == *'"canPost"'* ]] || fail "forum/space no devuelve el estado del espacio: ${body:0:200}"
  ok "forum/space devuelve el estado del espacio"
  body=$(curl -s -H "Authorization: Bearer $USER_TOKEN" "$API/api/tenant/courses/$COURSE/forum/topics?limit=1" || true)
  [[ "$body" == *'"items"'* ]] || fail "forum/topics no devuelve la lista: ${body:0:200}"
  ok "forum/topics devuelve la lista"
fi
