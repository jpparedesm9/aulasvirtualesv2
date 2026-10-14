#!/usr/bin/env bash
# Comprobaciones del módulo de cobros. Uso: API=https://api.aulasvirtuales.cloud [ADMIN_API=https://admin-api.aulasvirtuales.cloud] [PLATFORM_TOKEN=...] ./infra/smoke-billing.sh
set -euo pipefail
API="${API:?API es obligatoria}"
need_code() { [[ -n "$2" && "$2" != 000 ]] || fail "$1: sin respuesta (error de red o de TLS)"; }
ok() { echo "OK    $*"; }
fail() { echo "FALLO $*"; exit 1; }

body=$(curl -s "$API/api/public/plans" || true)
[[ "$body" == *'"code":"FREE"'* && "$body" == *'"code":"BASIC"'* && "$body" == *'"annualDiscountPct"'* ]] || fail "public/plans no devuelve los planes: $body"
ok "public/plans devuelve FREE y BASIC con descuento anual"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{"id":"WH-smoke","event_type":"X"}' "$API/api/webhooks/paypal" || true)
need_code "webhook sin firma" "$code"
[[ "$code" == 401 ]] || fail "webhook sin firma: HTTP $code (esperado 401)"
ok "webhook sin firma responde 401"

code=$(curl -s -o /dev/null -w '%{http_code}' "$API/api/tenant/billing" || true)
need_code "tenant/billing" "$code"
[[ "$code" == 401 || "$code" == 404 ]] || fail "tenant/billing sin sesión: HTTP $code"
ok "tenant/billing exige sesión (HTTP $code)"

# La app pública no sirve el portal: /api/platform/billing/** debe dar 401 (API cerrada) o 404 (perfil sin admin-api).
code=$(curl -s -o /dev/null -w '%{http_code}' "$API/api/platform/billing/plans" || true)
need_code "billing/plans en la app pública" "$code"
case "$code" in 401|404) ok "billing/plans cerrado en la app pública (HTTP $code)" ;; *) fail "billing/plans en la app pública: HTTP $code" ;; esac

if [[ -n "${ADMIN_API:-}" && -n "${PLATFORM_TOKEN:-}" ]]; then
  body=$(curl -s -H "Authorization: Bearer $PLATFORM_TOKEN" "$ADMIN_API/api/platform/settings/paypal" || true)
  [[ "$body" == *'"webhookUrl"'* ]] || fail "settings/paypal no responde: $body"
  ok "settings/paypal responde"
fi
