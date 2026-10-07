#!/usr/bin/env bash
# Comprobaciones del despliegue con el portal superadmin separado.
# Uso: API=https://api.aulasvirtuales.cloud ADMIN_API=https://admin-api.aulasvirtuales.cloud PROXY_TOKEN=... [EXPECT_PLATFORM_CLOSED=1] ./infra/smoke-admin.sh
set -euo pipefail
API="${API:?API es obligatoria (p. ej. https://api.aulasvirtuales.cloud)}"
# Un fallo de red (curl sale distinto de 0, código vacío o 000) es FALLO, no un abort silencioso por set -e.
need_code() { [[ -n "$2" && "$2" != 000 ]] || fail "$1: sin respuesta (error de red o de TLS)"; }
ok() { echo "OK    $*"; }
fail() { echo "FALLO $*"; exit 1; }

code=$(curl -s -o /dev/null -w '%{http_code}' "$API/actuator/health/readiness" || true)
need_code "readiness de la app pública" "$code"
[[ "$code" == 200 ]] || fail "readiness de la app pública: HTTP $code"
ok "readiness de la app pública"

code=$(curl -s -o /dev/null -w '%{http_code}' "$API/internal/tls/allow" || true)
need_code "/internal" "$code"
[[ "$code" == 404 ]] || fail "/internal es público: HTTP $code"
ok "/internal no se publica"

if [[ -n "${PROXY_TOKEN:-}" ]]; then
  code=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -H "X-Proxy-Token: $PROXY_TOKEN" \
    -H "X-Forwarded-Host: ${PLATFORM_HOST:-aulasvirtuales.cloud}" "$API/api/auth/login" -d '{"login":"smoke","password":"smoke"}' || true)
  need_code "login de plataforma" "$code"
  if [[ "${EXPECT_PLATFORM_CLOSED:-}" == 1 ]]; then
    [[ "$code" == 404 ]] || fail "login de plataforma en la app pública: HTTP $code (esperado 404)"
    ok "login de plataforma cerrado en la app pública"
  else
    echo "INFO  login de plataforma en la app pública: HTTP $code (404 = cerrado, 401 = abierto)"
  fi
fi

if [[ -n "${ADMIN_API:-}" ]]; then
  code=$(curl -s -o /dev/null -w '%{http_code}' "$ADMIN_API/api/platform/tenants" || true)
  need_code "admin-api" "$code"
  # Sin credenciales de Access, Cloudflare debe bloquear (302 al login de Access o 403) antes de llegar a la app (que daría 401).
  case "$code" in
    302|403) ok "admin-api bloqueado por Access (HTTP $code)" ;;
    *) fail "admin-api sin Access: HTTP $code (esperado 302 o 403)" ;;
  esac
fi
echo "OK"
