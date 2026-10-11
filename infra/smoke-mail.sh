#!/usr/bin/env bash
# Comprobaciones del módulo de correo. Uso: API=https://api.aulasvirtuales.cloud [ADMIN_API=https://admin-api.aulasvirtuales.cloud] [PLATFORM_TOKEN=...] [TEST_SEND_TO=alguien@dominio.com] ./infra/smoke-mail.sh
# Con ADMIN_API y PLATFORM_TOKEN: lee la configuración y verifica la guardada con POST /test sin cuerpo útil ({}), que no envía nada.
# TEST_SEND_TO es opcional: solo con él se envía además un correo de prueba real.
set -euo pipefail
API="${API:?API es obligatoria}"
need_code() { [[ -n "$2" && "$2" != 000 ]] || fail "$1: sin respuesta (error de red o de TLS)"; }
ok() { echo "OK    $*"; }
fail() { echo "FALLO $*"; exit 1; }

# La app pública no sirve el portal: /api/platform/settings/mail debe dar 401 (API cerrada) o 404 (perfil sin admin-api).
code=$(curl -s -o /dev/null -w '%{http_code}' "$API/api/platform/settings/mail" || true)
need_code "mail en la app pública" "$code"
case "$code" in 401|404) ok "settings/mail cerrado en la app pública (HTTP $code)" ;; *) fail "settings/mail en la app pública: HTTP $code" ;; esac

if [[ -n "${ADMIN_API:-}" && -n "${PLATFORM_TOKEN:-}" ]]; then
  body=$(curl -s -H "Authorization: Bearer $PLATFORM_TOKEN" "$ADMIN_API/api/platform/settings/mail" || true)
  [[ "$body" == *'"provider"'* ]] || fail "settings/mail no devuelve el proveedor: $body"
  ok "settings/mail devuelve la configuración"
  body=$(curl -s -X POST -H "Authorization: Bearer $PLATFORM_TOKEN" -H 'Content-Type: application/json' -d '{}' \
    "$ADMIN_API/api/platform/settings/mail/test" || true)
  [[ "$body" == *'"ok":true'* ]] || fail "verificación de la configuración de correo: $body"
  ok "la configuración de correo guardada se verifica (no se envía nada)"
  if [[ -n "${TEST_SEND_TO:-}" ]]; then
    # Se interpola en JSON: se rechazan comillas, barras invertidas y caracteres de control en vez de escaparlos
    if [[ "$TEST_SEND_TO" == *'"'* || "$TEST_SEND_TO" == *\\* || "$TEST_SEND_TO" =~ [[:cntrl:]] ]]; then
      fail "TEST_SEND_TO contiene comillas, barra invertida o caracteres de control"
    fi
    body=$(curl -s -X POST -H "Authorization: Bearer $PLATFORM_TOKEN" -H 'Content-Type: application/json' \
      -d "{\"sendTo\":\"$TEST_SEND_TO\"}" "$ADMIN_API/api/platform/settings/mail/test" || true)
    [[ "$body" == *'"ok":true'* ]] || fail "prueba de correo: $body"
    ok "correo de prueba enviado a $TEST_SEND_TO"
  fi
fi
