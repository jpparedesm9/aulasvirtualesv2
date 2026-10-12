#!/usr/bin/env bash
# Comprobaciones de solo lectura de la comunidad del curso (foro). Uso: API=https://api.aulasvirtuales.cloud [USER_TOKEN=... COURSE_ID=...] ./infra/smoke-forum.sh
# Solo hace GET; no crea ni modifica ningún dato.
# Sin sesión: /forum/space y /forum/topics de un curso deben responder 401 (se usa un id de curso ficticio si no se da COURSE_ID).
# Con USER_TOKEN (token de acceso de un usuario de institución) y COURSE_ID (curso en el que ese usuario puede ver la comunidad):
# /forum/space devuelve "writable" y "canPost", y /forum/topics devuelve "items". El token nunca se imprime.
# Foro académico (V19): sin sesión, la resolución de una actividad por ítem y el espacio de una actividad responden 401 (ids ficticios).
# Con además ITEM_ID (ítem FORUM publicado del curso): /forum/activities/by-item/$ITEM_ID devuelve "spaceId" y "policy", y con ese
# espacio /forum/spaces/{spaceId}/space devuelve "writable" y "kind" (ACTIVITY).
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

ZERO=00000000-0000-0000-0000-000000000000
for path in "activities/by-item/$ZERO" "spaces/$ZERO/space"; do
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

  if [[ -n "${ITEM_ID:-}" ]]; then
    [[ "$ITEM_ID" =~ ^[0-9a-fA-F-]{36}$ ]] || fail "ITEM_ID no es un uuid"
    body=$(curl -s -H "Authorization: Bearer $USER_TOKEN" "$API/api/tenant/courses/$COURSE/forum/activities/by-item/$ITEM_ID" || true)
    [[ "$body" == *'"spaceId"'* && "$body" == *'"policy"'* ]] || fail "forum/activities/by-item no devuelve la actividad: ${body:0:200}"
    ok "forum/activities/by-item devuelve la actividad"
    space=$(printf '%s' "$body" | grep -o '"spaceId":"[0-9a-fA-F-]\{36\}"' | head -n1 | cut -d'"' -f4 || true)
    [[ -n "$space" ]] || fail "no se pudo leer spaceId de la actividad"
    body=$(curl -s -H "Authorization: Bearer $USER_TOKEN" "$API/api/tenant/courses/$COURSE/forum/spaces/$space/space" || true)
    [[ "$body" == *'"writable"'* && "$body" == *'"ACTIVITY"'* ]] || fail "forum/spaces/{id}/space no devuelve el espacio de la actividad: ${body:0:200}"
    ok "forum/spaces/{id}/space devuelve el espacio de la actividad"
  fi
fi
