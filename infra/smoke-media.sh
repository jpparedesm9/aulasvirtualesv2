#!/usr/bin/env bash
# Humo del vídeo contra la biblioteca REAL de Bunny Stream (no corre en CI ni en los tests). Antes de publicar (spec §10).
# Credenciales SOLO en el entorno de tu terminal, nunca en el repositorio:
#   export BUNNY_LIBRARY_ID=… BUNNY_API_KEY=… BUNNY_TOKEN_KEY=…
# Uso: ./infra/smoke-media.sh https://api.aulasvirtuales.cloud https://demo.aulasvirtuales.cloud [video-corto.mp4]
set -euo pipefail
API="${1:?URL pública de la API, p. ej. https://api.aulasvirtuales.cloud}"
ORIGIN="${2:?Origen de una institución, p. ej. https://demo.aulasvirtuales.cloud}"
SAMPLE="${3:-}"
: "${BUNNY_LIBRARY_ID:?exporta BUNNY_LIBRARY_ID}"; : "${BUNNY_API_KEY:?exporta BUNNY_API_KEY}"; : "${BUNNY_TOKEN_KEY:?exporta BUNNY_TOKEN_KEY}"
B=https://video.bunnycdn.com
LIB="$B/library/$BUNNY_LIBRARY_ID"
sha256() { if command -v sha256sum >/dev/null; then printf '%s' "$1" | sha256sum | cut -d' ' -f1; else printf '%s' "$1" | shasum -a 256 | cut -d' ' -f1; fi; }
step() { printf '\n== %s\n' "$1"; }
fail() { echo "FALLO: $1" >&2; exit 1; }

step "1. Clave API y biblioteca (consulta de colecciones)"
curl -fsS -o /dev/null -H "AccessKey: $BUNNY_API_KEY" -H 'Accept: application/json' "$LIB/collections?page=1&itemsPerPage=1" \
  || fail "Bunny rechazó la clave API o la biblioteca"
echo OK

step "2. Webhook público alcanzable y protegido (sin firma ⇒ 401, nunca 404)"
code=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{}' "$API/api/webhooks/bunny-stream")
[[ "$code" == 401 ]] || fail "el webhook respondió $code (esperado 401; 404 = ruta o host mal publicados)"
echo OK

step "3. Vídeo de prueba"
GUID=$(curl -fsS -X POST -H "AccessKey: $BUNNY_API_KEY" -H 'Accept: application/json' -H 'Content-Type: application/json' \
  -d '{"title":"smoke-media"}' "$LIB/videos" | sed -n 's/.*"guid":"\([^"]*\)".*/\1/p')
[[ -n "$GUID" ]] || fail "Bunny no devolvió un GUID"
trap 'curl -s -o /dev/null -X DELETE -H "AccessKey: $BUNNY_API_KEY" "$LIB/videos/$GUID"; echo "(vídeo de prueba borrado)"' EXIT
echo "guid=$GUID"

step "4. CORS de TUS desde el origen de la institución"
pre=$(curl -s -i -X OPTIONS "$B/tusupload" -H "Origin: $ORIGIN" -H 'Access-Control-Request-Method: PATCH' \
  -H 'Access-Control-Request-Headers: authorizationsignature,authorizationexpire,videoid,libraryid,tus-resumable,upload-offset,content-type' | tr -d '\r')
echo "$pre" | grep -qiE "^access-control-allow-origin: (\*|$ORIGIN)$" || fail "sin Access-Control-Allow-Origin para $ORIGIN (ver Task 1 del plan de la fase 2)"
echo OK

if [[ -z "$SAMPLE" ]]; then echo; echo "OK (sin vídeo de muestra: se omiten la subida y la reproducción)"; exit 0; fi

step "5. Subida TUS real"
EXPIRE=$(( $(date +%s) + 86400 ))
SIG=$(sha256 "$BUNNY_LIBRARY_ID$BUNNY_API_KEY$EXPIRE$GUID")
SIZE=$(wc -c < "$SAMPLE" | tr -d ' ')
META="filetype $(printf 'video/mp4' | base64),title $(printf 'smoke-media' | base64)"
AUTH=(-H "AuthorizationSignature: $SIG" -H "AuthorizationExpire: $EXPIRE" -H "VideoId: $GUID" -H "LibraryId: $BUNNY_LIBRARY_ID" -H 'Tus-Resumable: 1.0.0')
LOC=$(curl -fsS -i -X POST "$B/tusupload" "${AUTH[@]}" -H "Upload-Length: $SIZE" -H "Upload-Metadata: $META" | tr -d '\r' | sed -n 's/^[Ll]ocation: //p')
[[ -n "$LOC" ]] || fail "TUS no devolvió Location"
[[ "$LOC" == http* ]] || LOC="https://video.bunnycdn.com$LOC"
curl -fsS -o /dev/null -X PATCH "$LOC" "${AUTH[@]}" -H 'Upload-Offset: 0' -H 'Content-Type: application/offset+octet-stream' --data-binary @"$SAMPLE"
echo "subido ($SIZE bytes); esperando la codificación (máx. 10 min)"
st=""
for _ in $(seq 1 60); do
  st=$(curl -fsS -H "AccessKey: $BUNNY_API_KEY" -H 'Accept: application/json' "$LIB/videos/$GUID" | sed -n 's/.*"status":\([0-9]*\).*/\1/p')
  [[ "$st" == 4 ]] && break
  [[ "$st" == 5 || "$st" == 6 ]] && fail "Bunny marcó el vídeo como fallido (estado $st)"
  sleep 10
done
[[ "$st" == 4 ]] || fail "la codificación no terminó a tiempo (estado $st)"
echo OK

step "6. Reproducción firmada (token de 15 min)"
EXP=$(( $(date +%s) + 900 ))
TOKEN=$(sha256 "$BUNNY_TOKEN_KEY$GUID$EXP")
ok=$(curl -s -o /dev/null -w '%{http_code}' "https://player.mediadelivery.net/embed/$BUNNY_LIBRARY_ID/$GUID?token=$TOKEN&expires=$EXP")
[[ "$ok" == 200 ]] || fail "reproductor con token: $ok (¿clave de token incorrecta?)"
bare=$(curl -s -o /dev/null -w '%{http_code}' "https://player.mediadelivery.net/embed/$BUNNY_LIBRARY_ID/$GUID")
[[ "$bare" != 200 ]] || fail "el reproductor responde 200 SIN token: activa «Embed view token authentication» (paso manual 1)"
echo OK
echo; echo "OK"
