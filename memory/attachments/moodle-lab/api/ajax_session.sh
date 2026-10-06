#!/bin/bash
# Login por formulario con curl (cookie jar) y llamadas a lib/ajax/service.php. Uso: ajax_session.sh [usuario] [clave]
B=${BASE:-http://localhost:8080}; U=${1:-ws_student1}; P=${2:-Pass1234!x}; J=$(mktemp)
tm='\n#TIME %{time_total}s HTTP %{http_code} bytes %{size_download}\n'
LT=$(curl -s -c $J -b $J $B/login/index.php | grep -o 'name="logintoken" value="[^"]*"' | head -1 | sed 's/.*value="//;s/"//')
curl -s -o /dev/null -c $J -b $J -w "login: HTTP %{http_code} -> %{redirect_url} %{time_total}s\n" --data-urlencode "username=$U" --data-urlencode "password=$P" --data-urlencode "logintoken=$LT" $B/login/index.php
SK=$(curl -s -c $J -b $J $B/my/ | grep -o '"sesskey":"[^"]*"' | head -1 | sed 's/"sesskey":"//;s/"//'); echo "sesskey=$SK"
echo "== 1 llamada (core_webservice_get_site_info)"
curl -s -c $J -b $J -H 'Content-Type: application/json' -w "$tm" "$B/lib/ajax/service.php?sesskey=$SK&info=core_webservice_get_site_info" -d '[{"index":0,"methodname":"core_webservice_get_site_info","args":{}}]' | cut -c1-400
echo "== batch de 3 (user prefs, string, get_string) "
curl -s -c $J -b $J -H 'Content-Type: application/json' -w "$tm" "$B/lib/ajax/service.php?sesskey=$SK&info=core_user_get_user_preferences" -d '[{"index":0,"methodname":"core_user_get_user_preferences","args":{"name":"drawer-open-nav"}},{"index":1,"methodname":"core_get_string","args":{"stringid":"yes","component":"moodle"}},{"index":2,"methodname":"core_get_strings","args":{"strings":[{"stringid":"no","component":"moodle"}]}}]' | cut -c1-600
echo "== batch con error en la 2a: ¿para la 3a?"
curl -s -c $J -b $J -H 'Content-Type: application/json' -w "$tm" "$B/lib/ajax/service.php?sesskey=$SK&info=x" -d '[{"index":0,"methodname":"core_get_string","args":{"stringid":"yes","component":"moodle"}},{"index":1,"methodname":"core_course_get_courses","args":{}},{"index":2,"methodname":"core_get_string","args":{"stringid":"no","component":"moodle"}}]' | cut -c1-900
echo "== función no ajax-enabled (enrol_manual_enrol_users)"
curl -s -c $J -b $J -H 'Content-Type: application/json' -w "$tm" "$B/lib/ajax/service.php?sesskey=$SK&info=x" -d '[{"index":0,"methodname":"enrol_manual_enrol_users","args":{"enrolments":[]}}]' | cut -c1-500
echo "== sin sesskey"
curl -s -c $J -b $J -H 'Content-Type: application/json' -w "$tm" "$B/lib/ajax/service.php" -d '[{"index":0,"methodname":"core_get_string","args":{"stringid":"yes","component":"moodle"}}]' | cut -c1-500
echo "== sesskey erroneo"
curl -s -c $J -b $J -H 'Content-Type: application/json' -w "$tm" "$B/lib/ajax/service.php?sesskey=BAD" -d '[{"index":0,"methodname":"core_get_string","args":{"stringid":"yes","component":"moodle"}}]' | cut -c1-500
echo "== sin sesion (sin cookie)"
curl -s -H 'Content-Type: application/json' -w "$tm" "$B/lib/ajax/service.php?sesskey=$SK" -d '[{"index":0,"methodname":"core_webservice_get_site_info","args":{}}]' | cut -c1-500
echo "== service-nologin con función pública"
curl -s -H 'Content-Type: application/json' -w "$tm" "$B/lib/ajax/service-nologin.php?info=tool_mobile_get_public_config" -d '[{"index":0,"methodname":"tool_mobile_get_public_config","args":{}}]' | cut -c1-300
curl -s -H 'Content-Type: application/json' -w "$tm" "$B/lib/ajax/service-nologin.php?info=x" -d '[{"index":0,"methodname":"core_webservice_get_site_info","args":{}}]' | cut -c1-400
echo "== argumentos inválidos"
curl -s -c $J -b $J -H 'Content-Type: application/json' -w "$tm" "$B/lib/ajax/service.php?sesskey=$SK&info=x" -d '[{"index":0,"methodname":"core_get_string","args":{"stringid":123}}]' | cut -c1-500
rm -f $J
# --- (bloque añadido) sesskey sólo se exige en funciones con loginrequired=true (por defecto) y ajax:true
