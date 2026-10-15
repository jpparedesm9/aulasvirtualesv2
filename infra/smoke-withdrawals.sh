#!/usr/bin/env bash
# Comprobaciones del módulo de retiros.
# Uso:
#   API=https://<slug>.aulasvirtuales.cloud [PUBLIC_API=https://api.aulasvirtuales.cloud] \
#   [ADMIN_API=https://admin-api.aulasvirtuales.cloud PLATFORM_TOKEN=...] ./infra/smoke-withdrawals.sh
# API es el host de una institución: lo sirve el Worker de Next, que solo expone /bff/** y /api/health, así que las rutas de la
# institución se prueban por el BFF (/bff/tenant/**), igual que smoke-membership.sh. El host api.<dominio> no resuelve institución.
# PUBLIC_API es el host público del backend (app): el portal de retiros se sondea ahí DIRECTAMENTE, sin BFF de por medio (el BFF no
# reenvía un Authorization entrante, así que una sonda con token solo es significativa contra el backend).
#   - PLATFORM_TOKEN exige PUBLIC_API (sin él, la comprobación de cierre del portal no probaría nada): falla.
#   - Sin PUBLIC_API ni PLATFORM_TOKEN el cierre del portal NO se comprueba: lo dice («NO COMPROBADO») y termina con 0.
set -euo pipefail
API="${API:?API es obligatoria (https://<slug>.<dominio>, host de una institución)}"
PUBLIC_API="${PUBLIC_API:-}"
ADMIN_API="${ADMIN_API:-}"
PLATFORM_TOKEN="${PLATFORM_TOKEN:-}"
ok() { echo "OK    $*"; }
fail() { echo "FALLO $*"; exit 1; }
need_code() { [[ -n "$2" && "$2" != 000 ]] || fail "$1: sin respuesta (error de red o de TLS)"; }
CURL=(curl -s --max-time 20)

[[ -z "$PLATFORM_TOKEN" || -n "$PUBLIC_API" ]] || fail "PLATFORM_TOKEN requiere PUBLIC_API (host público del backend): sin él no se prueba el cierre del portal"

# Rutas de la institución por el BFF; Origin propio porque el BFF exige mismo origen en las mutaciones (lib/security/csrf.ts)
code=$("${CURL[@]}" -o /dev/null -w '%{http_code}' "$API/bff/tenant/withdrawals/summary" || true); need_code "tenant/withdrawals/summary" "$code"
[[ "$code" == 401 ]] || fail "bff/tenant/withdrawals/summary sin sesión: HTTP $code (esperado 401)"
ok "bff/tenant/withdrawals/summary exige sesión"

code=$("${CURL[@]}" -o /dev/null -w '%{http_code}' -X POST -H "Origin: $API" -H 'Content-Type: application/json' -d '{}' "$API/bff/tenant/withdrawals" || true)
need_code "POST tenant/withdrawals" "$code"
[[ "$code" == 401 ]] || fail "POST bff/tenant/withdrawals sin sesión: HTTP $code (esperado 401)"
ok "POST bff/tenant/withdrawals exige sesión"

# El portal devuelve el destino BANCARIO DESCIFRADO: jamás debe servirse en la app pública (PLATFORM_ADMIN_API_ENABLED_APP=false).
# Sin token un 401 no prueba que esté cerrado; con un token de plataforma válido el único resultado aceptable es 401/403/404.
FAKE_ID="00000000-0000-4000-8000-000000000000"
closed() { # $1 = etiqueta, $2 = URL, $3 = token (puede ir vacío)
  local c
  if [[ -n "$3" ]]; then
    c=$("${CURL[@]}" -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $3" "$2" || true)
  else
    c=$("${CURL[@]}" -o /dev/null -w '%{http_code}' "$2" || true)
  fi
  need_code "$1" "$c"
  case "$c" in 401|403|404) ok "$1 cerrado en la app pública (HTTP $c)" ;; *) fail "$1 abierto en la app pública: HTTP $c (esperado 401/403/404)" ;; esac
}
if [[ -n "$PUBLIC_API" ]]; then
  closed "platform/withdrawals sin token" "$PUBLIC_API/api/platform/withdrawals" ""
  closed "platform/withdrawals/{id} sin token" "$PUBLIC_API/api/platform/withdrawals/$FAKE_ID" ""
  if [[ -n "$PLATFORM_TOKEN" ]]; then
    closed "platform/withdrawals con token de plataforma" "$PUBLIC_API/api/platform/withdrawals" "$PLATFORM_TOKEN"
    closed "platform/withdrawals/{id} con token de plataforma" "$PUBLIC_API/api/platform/withdrawals/$FAKE_ID" "$PLATFORM_TOKEN"
  else
    echo "AVISO sin PLATFORM_TOKEN el cierre solo se prueba sin token (un 401 no demuestra que el portal esté cerrado)"
  fi
else
  echo "NO COMPROBADO cierre de /api/platform/withdrawals en la app pública (falta PUBLIC_API y PLATFORM_TOKEN)"
fi

if [[ -n "$ADMIN_API" && -n "$PLATFORM_TOKEN" ]]; then
  body=$("${CURL[@]}" -H "Authorization: Bearer $PLATFORM_TOKEN" "$ADMIN_API/api/platform/withdrawals/counts" || true)
  [[ "$body" == *'"requested"'* ]] || fail "platform/withdrawals/counts no responde: ${body:0:200}"
  ok "platform/withdrawals/counts responde"
  body=$("${CURL[@]}" -H "Authorization: Bearer $PLATFORM_TOKEN" "$ADMIN_API/api/platform/payments?size=1" || true)
  [[ "$body" == *'"totals"'* ]] || fail "platform/payments no responde: ${body:0:200}"
  ok "platform/payments responde con totales"
fi
echo "Humo de retiros terminado"
