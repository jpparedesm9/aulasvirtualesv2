#!/usr/bin/env bash
# Comprobaciones del módulo de notificaciones. Uso: API=https://api.aulasvirtuales.cloud [USER_TOKEN=...] ./infra/smoke-notifications.sh
# Sin sesión: /unread-count y /preferences deben responder 401.
# Con USER_TOKEN (token de acceso de un usuario de institución, opcional): /unread-count devuelve "count" y /preferences devuelve "types". El token nunca se imprime.
set -euo pipefail
API="${API:?API es obligatoria}"
need_code() { [[ -n "$2" && "$2" != 000 ]] || fail "$1: sin respuesta (error de red o de TLS)"; }
ok() { echo "OK    $*"; }
fail() { echo "FALLO $*"; exit 1; }

for path in unread-count preferences; do
  code=$(curl -s -o /dev/null -w '%{http_code}' "$API/api/tenant/notifications/$path" || true)
  need_code "notifications/$path sin sesión" "$code"
  [[ "$code" == 401 ]] || fail "notifications/$path sin sesión: HTTP $code (se esperaba 401)"
  ok "notifications/$path exige sesión (HTTP 401)"
done

if [[ -n "${USER_TOKEN:-}" ]]; then
  body=$(curl -s -H "Authorization: Bearer $USER_TOKEN" "$API/api/tenant/notifications/unread-count" || true)
  [[ "$body" == *'"count"'* ]] || fail "unread-count no devuelve el contador: $body"
  ok "unread-count devuelve el contador"
  body=$(curl -s -H "Authorization: Bearer $USER_TOKEN" "$API/api/tenant/notifications/preferences" || true)
  [[ "$body" == *'"types"'* ]] || fail "preferences no devuelve los tipos: $body"
  ok "preferences devuelve los tipos"
fi
