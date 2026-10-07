#!/usr/bin/env bash
# Uso: ./infra/smoke.sh https://aulasvirtuales.cloud   |   ./infra/smoke.sh http://localhost:8080 localhost
set -euo pipefail
BASE="${1:-http://localhost:8080}"
HOST_HEADER="${2:-}"
H=(); [[ -n "$HOST_HEADER" ]] && H=(-H "Host: $HOST_HEADER")
echo "readiness:"; curl -fsS ${H[@]+"${H[@]}"} "$BASE/actuator/health/readiness"; echo
echo "jwks:"; curl -fsS ${H[@]+"${H[@]}"} "$BASE/.well-known/jwks.json" | head -c 120; echo
SLUG="smoke-$(date +%s)"
echo "registro $SLUG:"
curl -fsS ${H[@]+"${H[@]}"} -H 'Content-Type: application/json' "$BASE/api/public/registrations" -d "{
  \"institutionName\":\"Smoke $SLUG\",\"slug\":\"$SLUG\",\"adminEmail\":\"admin@$SLUG.test\",
  \"adminPassword\":\"SmokeClave123\",\"adminDisplayName\":\"Smoke\",\"locale\":\"es\"}"; echo
# Frontend (solo con una URL pública servida por Caddy). `/api/*` va al backend, así que el `/api/health` del frontend solo es
# alcanzable dentro de la red (healthcheck del compose); desde fuera se comprueba que la portada responde 200.
if [[ "$BASE" == https://* ]]; then
  echo "frontend (GET /):"
  test "$(curl -s -o /dev/null -w '%{http_code}' "$BASE/")" = 200
fi
echo "OK"
