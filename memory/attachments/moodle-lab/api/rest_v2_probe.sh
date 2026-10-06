#!/bin/bash
# Sonda de la REST v2 (router Slim). Uso: rest_v2_probe.sh   (usuario ws_student1 por cookie de sesión)
B=${BASE:-http://localhost:8080}; V=$B/r.php/api/rest/v2; J=$(mktemp); U=${1:-ws_student1}; P=${2:-Pass1234!x}
tm='\n#TIME %{time_total}s HTTP %{http_code} bytes %{size_download} ctype %{content_type}\n'
sj(){ python3 -c "
import sys,json
t=sys.stdin.read(); b,_,tm=t.rpartition('\n#TIME')
try:
    d=json.loads(b); d.pop('stacktrace',None); b=json.dumps(d,ensure_ascii=False)
except Exception: pass
print(b[:700]); print('#TIME'+tm.strip())"; }
h(){ echo; echo "### $*"; }
h "sin autenticar: GET preferences"; curl -s -w "$tm" $V/user/2016/preferences | sj
h "sin auth: template público (security: [])"; curl -s -w "$tm" "$V/core/templates/boost/core/loginform" | sj
h "sin auth: openapi"; curl -s -o /dev/null -w "$tm" $V/openapi.json
LT=$(curl -s -c $J -b $J $B/login/index.php | grep -o 'name="logintoken" value="[^"]*"' | head -1 | sed 's/.*value="//;s/"//')
curl -s -o /dev/null -c $J -b $J --data-urlencode "username=$U" --data-urlencode "password=$P" --data-urlencode "logintoken=$LT" $B/login/index.php
SK=$(curl -s -c $J -b $J $B/my/ | grep -o '"sesskey":"[^"]*"' | head -1 | sed 's/"sesskey":"//;s/"//'); echo "sesskey=$SK"
h "con cookie: GET preferences propias"; curl -s -b $J -w "$tm" $V/user/2016/preferences | sj
h "con cookie: GET preferencia única"; curl -s -b $J -w "$tm" $V/user/2016/preferences/calendar_startwday | sj
h "con cookie: preferencias de otro usuario"; curl -s -b $J -w "$tm" $V/user/2015/preferences | sj
h "con cookie: user 'me'?"; curl -s -b $J -w "$tm" $V/user/me/preferences | sj
h "con cookie: user inexistente"; curl -s -b $J -w "$tm" $V/user/99999999/preferences | sj
h "con cookie: user no numérico"; curl -s -b $J -w "$tm" $V/user/abc/preferences | sj
h "POST preferencia sin sesskey (JSON)"; curl -s -b $J -H 'Content-Type: application/json' -w "$tm" -d '{"value":"1"}' $V/user/2016/preferences/calendar_startwday | sj
h "POST preferencia con sesskey en cabecera X-Moodle-Sesskey? (query ?sesskey=)"; curl -s -b $J -H 'Content-Type: application/json' -w "$tm" -d '{"value":"1"}' "$V/user/2016/preferences/calendar_startwday?sesskey=$SK" | sj
h "POST preferencia desconocida"; curl -s -b $J -H 'Content-Type: application/json' -w "$tm" -d '{"value":"1"}' "$V/user/2016/preferences/nope_pref?sesskey=$SK" | sj
h "POST valor fuera de choices (9)"; curl -s -b $J -H 'Content-Type: application/json' -w "$tm" -d '{"value":"9"}' "$V/user/2016/preferences/calendar_startwday?sesskey=$SK" | sj
h "POST múltiples"; curl -s -b $J -H 'Content-Type: application/json' -w "$tm" -d '{"preferences":{"calendar_startwday":"true","drawer-open-index":"1"}}' "$V/user/2016/preferences?sesskey=$SK" | sj
h "POST body no JSON"; curl -s -b $J -H 'Content-Type: application/json' -w "$tm" -d 'garbage' "$V/user/2016/preferences?sesskey=$SK" | sj
h "POST form-encoded"; curl -s -b $J -w "$tm" -d 'value=1' "$V/user/2016/preferences/calendar_startwday?sesskey=$SK" | sj
h "método no permitido PUT"; curl -s -b $J -X PUT -w "$tm" "$V/user/2016/preferences" | sj
h "ruta inexistente"; curl -s -b $J -w "$tm" "$V/nothing/here" | sj
h "ruta inexistente con Accept json"; curl -s -b $J -H 'Accept: application/json' -w "$tm" "$V/nothing/here" | sj
h "template boost core/loginform (JSON)"; curl -s -b $J -w "$tm" "$V/core/templates/boost/core/loginform" | sj
h "template inexistente"; curl -s -b $J -w "$tm" "$V/core/templates/boost/core/nope_nope" | sj
h "template tema inválido"; curl -s -b $J -w "$tm" "$V/core/templates/zzz/core/loginform" | sj
h "template includecomments=abc"; curl -s -b $J -w "$tm" "$V/core/templates/boost/core/loginform?includecomments=abc" | sj
h "api_key header con token WS (no soportado?)"; curl -s -H "api_key: $(python3 -c "import json;print(json.load(open('$(dirname $0)/tokens.local.json'))['tokens']['student1'])")" -w "$tm" $V/user/2016/preferences | sj
h "Authorization Bearer con token WS"; curl -s -H "Authorization: Bearer $(python3 -c "import json;print(json.load(open('$(dirname $0)/tokens.local.json'))['tokens']['student1'])")" -w "$tm" $V/user/2016/preferences | sj
h "CORS preflight"; curl -s -i -X OPTIONS -H 'Origin: http://example.org' -H 'Access-Control-Request-Method: GET' "$V/user/2016/preferences" | head -15
rm -f $J
