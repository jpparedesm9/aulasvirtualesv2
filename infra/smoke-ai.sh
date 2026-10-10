#!/usr/bin/env bash
# Comprobaciones del módulo de IA. Uso: API=https://api.aulasvirtuales.cloud [ADMIN_API=https://admin-api.aulasvirtuales.cloud] [PLATFORM_TOKEN=...] ./infra/smoke-ai.sh
set -euo pipefail
API="${API:?API es obligatoria}"
need_code() { [[ -n "$2" && "$2" != 000 ]] || fail "$1: sin respuesta (error de red o de TLS)"; }
ok() { echo "OK    $*"; }
fail() { echo "FALLO $*"; exit 1; }

# La app pública no sirve el portal: /api/platform/ai/** debe dar 401 (API cerrada) o 404 (perfil sin admin-api).
code=$(curl -s -o /dev/null -w '%{http_code}' "$API/api/platform/ai/assignments" || true)
need_code "ai en la app pública" "$code"
case "$code" in 401|404) ok "ai/assignments cerrado en la app pública (HTTP $code)" ;; *) fail "ai/assignments en la app pública: HTTP $code" ;; esac

if [[ -n "${ADMIN_API:-}" && -n "${PLATFORM_TOKEN:-}" ]]; then
  body=$(curl -s -H "Authorization: Bearer $PLATFORM_TOKEN" "$ADMIN_API/api/platform/ai/assignments" || true)
  [[ "$body" == *'"slot":"TEACHER"'* && "$body" == *'"slot":"STUDENT"'* && "$body" == *'"slot":"EMBEDDING"'* ]] || fail "assignments no devuelve las tres secciones: $body"
  ok "assignments devuelve TEACHER, STUDENT y EMBEDDING"
  code=$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $PLATFORM_TOKEN" "$ADMIN_API/api/platform/ai/usage?days=1" || true)
  [[ "$code" == 200 ]] || fail "usage: HTTP $code"
  ok "usage responde"
fi
