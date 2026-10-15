#!/usr/bin/env bash
# Comprobaciones de membresías (cobros B). Las rutas de institución se prueban por el BFF del host de la institución (el host api.
# no resuelve institución); el webhook, contra la API pública. Uso:
#   TENANT=https://<slug>.aulasvirtuales.cloud [API=https://api.aulasvirtuales.cloud] ./infra/smoke-membership.sh
set -euo pipefail
TENANT="${TENANT:?TENANT es obligatoria (https://<slug>.<dominio>)}"
API="${API:-}"
ok() { echo "OK    $*"; }
fail() { echo "FALLO $*"; exit 1; }
need_code() { [[ -n "$2" && "$2" != 000 ]] || fail "$1: sin respuesta (error de red o de TLS)"; }
# Origin del propio host: el BFF exige mismo origen en las mutaciones (lib/security/csrf.ts)
post() { curl -s --max-time 20 -o /dev/null -w '%{http_code}' -X POST -H "Origin: $TENANT" -H 'Content-Type: application/json' -d "$2" "$TENANT$1" || true; }

body=$(curl -s --max-time 20 "$TENANT/bff/public/membership" || true)
[[ "$body" == *'"enabled"'* && "$body" == *'"priceCents"'* ]] || fail "public/membership no responde: $body"
if [[ "$body" == *'"enabled":true'* ]]; then ok "public/membership responde (venta abierta)"; else ok "public/membership responde (venta cerrada)"; fi

code=$(post /bff/public/membership/join '{}'); need_code "join vacío" "$code"
[[ "$code" == 422 ]] || fail "join con cuerpo vacío: HTTP $code (esperado 422)"
ok "join valida el cuerpo (422)"

code=$(post /bff/public/membership/confirm '{"token":"smoke-no-valido"}'); need_code "confirm" "$code"
[[ "$code" == 401 ]] || fail "confirm con token falso: HTTP $code (esperado 401)"
ok "confirm rechaza un token falso (401)"

for path in /bff/tenant/membership/offer /bff/tenant/membership/income /bff/tenant/membership/me; do
  code=$(curl -s --max-time 20 -o /dev/null -w '%{http_code}' "$TENANT$path" || true); need_code "$path" "$code"
  [[ "$code" == 401 ]] || fail "$path sin sesión: HTTP $code (esperado 401)"
done
ok "las rutas de institución exigen sesión (401)"

code=$(curl -s --max-time 20 -o /dev/null -w '%{http_code}' "$TENANT/unirse" || true); need_code "/unirse" "$code"
[[ "$code" == 200 ]] || fail "/unirse: HTTP $code"
ok "/unirse responde 200"

if [[ -n "$API" ]]; then
  code=$(curl -s --max-time 20 -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{"id":"WH-smoke-b","event_type":"X"}' "$API/api/webhooks/paypal" || true)
  need_code "webhook" "$code"
  [[ "$code" == 401 ]] || fail "webhook sin firma: HTTP $code (esperado 401)"
  ok "webhook sin firma responde 401"
fi
