#!/usr/bin/env bash
# Comprobaciones del módulo de retiros.
# Uso: API=https://<slug>.aulasvirtuales.cloud [PUBLIC_API=https://api.aulasvirtuales.cloud] \
#      [ADMIN_API=https://admin-api.aulasvirtuales.cloud PLATFORM_TOKEN=...] ./infra/smoke-withdrawals.sh
# API debe ser el host de una institución (BFF): api.<dominio> no resuelve institución y /api/tenant/** responde 404 allí.
# PUBLIC_API (opcional) es el host api.<dominio> de la app pública: solo se sondean rutas que deben responder 401/403/404.
set -euo pipefail
API="${API:?API es obligatoria (host de una institución)}"
ok() { echo "OK    $*"; }
fail() { echo "FALLO $*"; exit 1; }

code=$(curl -s -o /dev/null -w '%{http_code}' "$API/api/tenant/withdrawals/summary" || true)
[[ "$code" == 401 ]] || fail "tenant/withdrawals/summary sin sesión: HTTP $code (esperado 401)"
ok "tenant/withdrawals/summary exige sesión"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{}' "$API/api/tenant/withdrawals" || true)
[[ "$code" == 401 ]] || fail "POST tenant/withdrawals sin sesión: HTTP $code (esperado 401)"
ok "POST tenant/withdrawals exige sesión"

# El portal devuelve el destino BANCARIO DESCIFRADO: jamás debe servirse en la app pública (PLATFORM_ADMIN_API_ENABLED_APP=false).
# Sin token un 401 no prueba que esté cerrado; por eso, con un token de plataforma válido, el único resultado aceptable es 401/403/404.
FAKE_ID="00000000-0000-4000-8000-000000000000"
closed() { # $1 = etiqueta, $2 = URL, $3 = token (puede ir vacío)
  local code
  if [[ -n "$3" ]]; then
    code=$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $3" "$2" || true)
  else
    code=$(curl -s -o /dev/null -w '%{http_code}' "$2" || true)
  fi
  case "$code" in 401|403|404) ok "$1 cerrado en la app pública (HTTP $code)" ;; *) fail "$1 abierto en la app pública: HTTP $code (esperado 401/403/404)" ;; esac
}
PUBLIC_HOSTS=("$API")
[[ -n "${PUBLIC_API:-}" ]] && PUBLIC_HOSTS+=("$PUBLIC_API")
for host in "${PUBLIC_HOSTS[@]}"; do
  closed "platform/withdrawals sin token ($host)" "$host/api/platform/withdrawals" ""
  closed "platform/withdrawals/{id} sin token ($host)" "$host/api/platform/withdrawals/$FAKE_ID" ""
  if [[ -n "${PLATFORM_TOKEN:-}" ]]; then
    closed "platform/withdrawals con token de plataforma ($host)" "$host/api/platform/withdrawals" "$PLATFORM_TOKEN"
    closed "platform/withdrawals/{id} con token de plataforma ($host)" "$host/api/platform/withdrawals/$FAKE_ID" "$PLATFORM_TOKEN"
  fi
done

if [[ -n "${ADMIN_API:-}" && -n "${PLATFORM_TOKEN:-}" ]]; then
  body=$(curl -s -H "Authorization: Bearer $PLATFORM_TOKEN" "$ADMIN_API/api/platform/withdrawals/counts" || true)
  [[ "$body" == *'"requested"'* ]] || fail "platform/withdrawals/counts no responde: $body"
  ok "platform/withdrawals/counts responde"
  body=$(curl -s -H "Authorization: Bearer $PLATFORM_TOKEN" "$ADMIN_API/api/platform/payments?size=1" || true)
  [[ "$body" == *'"totals"'* ]] || fail "platform/payments no responde: $body"
  ok "platform/payments responde con totales"
fi
echo "Humo de retiros terminado"
