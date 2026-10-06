#!/bin/bash
# Uso: ws.sh <token> <wsfunction> [clave=valor ...]   -> imprime body y una línea "#TIME code size"
# Variables: BASE (def http://localhost:8080) ; METHOD=POST|GET
BASE=${BASE:-http://localhost:8080}
tok=$1; fn=$2; shift 2
args=(--data-urlencode "wstoken=$tok" --data-urlencode "wsfunction=$fn" --data-urlencode "moodlewsrestformat=${FMT:-json}")
for a in "$@"; do args+=(--data-urlencode "$a"); done
[ "${METHOD:-POST}" = GET ] && G=-G; curl -s $G "$BASE/webservice/rest/server.php" "${args[@]}" -w '\n#TIME %{time_total}s HTTP %{http_code} bytes %{size_download}\n'
