#!/usr/bin/env bash
# Datos de ejemplo para desarrollo: crea (si no existe) la institución «demo» por la API pública, con un docente, dos
# estudiantes y un «Curso de ejemplo» (sección, ítem y evento de calendario). Idempotente: se puede ejecutar las veces que haga falta.
#
# Uso:  infra/dev/seed.sh [API_BASE] [--check]
#   API_BASE   backend (defecto http://localhost:8080; el Host que se envía es el nombre de ese URL, p. ej. `localhost`)
#   --check    ejecuta el seed dos veces seguidas y comprueba: un único «Curso de ejemplo», «ya existe» en la segunda
#              pasada y que las credenciales impresas inician sesión (admin, docente y est1).
# Variables opcionales: FRONTEND_URL (sólo para el aviso final), TENANT_HOST (si el host de la institución no es demo.<host de API_BASE>).
#
# Todo pasa por la API HTTP (RLS, Flyway y reglas de negocio se respetan): nada de SQL. Sólo requiere bash, curl y python3.
# Datos ficticios, sólo para desarrollo: nunca ejecutarlo contra una instalación real.
set -euo pipefail

API_BASE="http://localhost:8080"
CHECK=0
for arg in "$@"; do
  case "$arg" in
    --check) CHECK=1 ;;
    -h|--help) sed -n '2,11p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    -*) echo "Opción desconocida: $arg (uso: seed.sh [API_BASE] [--check])" >&2; exit 2 ;;
    *) API_BASE="${arg%/}" ;;
  esac
done

# --- datos del seed (ficticios; los mismos que se imprimen al final) -------------------------------------------------
SLUG="demo"
INSTITUTION="Instituto Demo"
ADMIN_EMAIL="admin@demo.test";  ADMIN_PASSWORD="AdminClave123!"; ADMIN_NAME="Administrador Demo"
USER_PASSWORD="UserClave123!"
COURSE_SHORT="EJEMPLO";         COURSE_NAME="Curso de ejemplo"
SECTION_TITLE="Bienvenida";     ITEM_TITLE="Guía del curso";     ITEM_URL="https://example.org/guia-del-curso"
EVENT_TITLE="Clase de bienvenida"

PLATFORM_HOST="${API_BASE#*://}"; PLATFORM_HOST="${PLATFORM_HOST%%/*}"; PLATFORM_HOST="${PLATFORM_HOST%%:*}"
TENANT_HOST="${TENANT_HOST:-$SLUG.$PLATFORM_HOST}"
FRONTEND_URL="${FRONTEND_URL:-http://$SLUG.localhost:3000}"

WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
HTTP_STATUS=""; HTTP_BODY=""

die() { echo "ERROR: $*" >&2; exit 1; }

# JSON por stdin; $1 es una expresión Python sobre `d` (sin jq: no está garantizado en el equipo).
py() { python3 -c 'import json,sys
d=json.load(sys.stdin)
print('"$1"')'; }

# api HOST MÉTODO RUTA [CUERPO_JSON] [TOKEN] [ESTADOS_ACEPTADOS="2xx"]
# Deja HTTP_STATUS y HTTP_BODY. Cualquier estado fuera de los aceptados aborta con el estado y el cuerpo (nunca se sigue en silencio).
api() {
  local host="$1" method="$2" path="$3" body="${4:-}" token="${5:-}" accept="${6:-2xx}"
  local args=(-sS --connect-timeout 5 --max-time 60 -o "$WORK/body" -w '%{http_code}' -X "$method" -H "Host: $host" -H 'Accept: application/json')
  [[ -n "$token" ]] && args+=(-H "Authorization: Bearer $token")
  [[ -n "$body" ]] && args+=(-H 'Content-Type: application/json' --data-binary "$body")
  HTTP_STATUS="$(curl "${args[@]}" "$API_BASE$path")" || die "no se pudo conectar con $API_BASE ($method $path)"
  HTTP_BODY="$(cat "$WORK/body")"
  local ok=0
  if [[ "$accept" == 2xx ]]; then [[ "$HTTP_STATUS" == 2?? ]] && ok=1
  else case ",$accept," in *",$HTTP_STATUS,"*) ok=1 ;; esac; fi
  [[ $ok == 1 ]] || die "$method $path respondió HTTP $HTTP_STATUS: $HTTP_BODY"
}

wait_for_backend() {
  local i
  for ((i = 0; i < 30; i++)); do
    if curl -fsS --connect-timeout 2 --max-time 5 -H "Host: $PLATFORM_HOST" "$API_BASE/actuator/health/readiness" >/dev/null 2>&1; then return 0; fi
    sleep 2
  done
  echo "ERROR: el backend no responde en $API_BASE/actuator/health/readiness tras 60 s." >&2
  echo "       ¿Está levantado? Prueba:  docker compose -f infra/compose.dev.yml --profile full up -d --build   (o arranca el backend en tu máquina)" >&2
  exit 1
}

login() {   # login USUARIO CONTRASEÑA -> token de acceso
  api "$TENANT_HOST" POST /api/auth/login "$(py_json login "$1" password "$2")" "" 200
  printf '%s' "$HTTP_BODY" | py 'd["accessToken"]'
}

py_json() {  # py_json clave valor [clave valor...] -> objeto JSON con cadenas (escapado correcto)
  python3 -c 'import json,sys
a=sys.argv[1:]
print(json.dumps(dict(zip(a[::2],a[1::2])), ensure_ascii=False))' "$@"
}

# --- pasos del seed ---------------------------------------------------------------------------------------------------
ensure_institution() {
  api "$PLATFORM_HOST" GET "/api/public/slugs/$SLUG/availability"
  if [[ "$(printf '%s' "$HTTP_BODY" | py 'str(d["available"]).lower()')" == true ]]; then
    api "$PLATFORM_HOST" POST /api/public/registrations \
      "$(py_json institutionName "$INSTITUTION" slug "$SLUG" adminEmail "$ADMIN_EMAIL" adminPassword "$ADMIN_PASSWORD" adminDisplayName "$ADMIN_NAME" locale es)" "" 201
    echo "creada: institución «$INSTITUTION» ($TENANT_HOST)"
  else
    echo "ya existe: institución «$INSTITUTION» ($TENANT_HOST)"
  fi
}

# ensure_user TOKEN USUARIO NOMBRE -> imprime el id en USER_ID
ensure_user() {
  local token="$1" username="$2" name="$3"
  api "$TENANT_HOST" GET "/api/tenant/users?query=$username&size=100" "" "$token"
  USER_ID="$(printf '%s' "$HTTP_BODY" | py 'next((u["id"] for u in d["content"] if u["username"] == "'"$username"'"), "")')"
  if [[ -n "$USER_ID" ]]; then
    echo "ya existe: usuario $username"
  else
    api "$TENANT_HOST" POST /api/tenant/users \
      "$(python3 -c 'import json,sys
u,n,p=sys.argv[1:4]
print(json.dumps({"username":u,"email":u+"@demo.test","displayName":n,"password":p,"locale":"es","sendWelcome":False}, ensure_ascii=False))' "$username" "$name" "$USER_PASSWORD")" "$token" 201
    USER_ID="$(printf '%s' "$HTTP_BODY" | py 'd["user"]["id"]')"
    echo "creado: usuario $username"
  fi
}

ensure_course() {   # deja COURSE_ID
  local token="$1"
  api "$TENANT_HOST" GET "/api/tenant/courses?includeHidden=true&size=100&query=${COURSE_NAME// /%20}" "" "$token"
  COURSE_ID="$(printf '%s' "$HTTP_BODY" | py 'next((c["id"] for c in d["content"] if c["fullName"] == "'"$COURSE_NAME"'"), "")')"
  if [[ -n "$COURSE_ID" ]]; then
    echo "ya existe: curso «$COURSE_NAME»"
  else
    api "$TENANT_HOST" POST /api/tenant/courses \
      "$(python3 -c 'import json,sys
s,n=sys.argv[1:3]
print(json.dumps({"shortName":s,"fullName":n,"summary":"Curso de muestra para probar la plataforma en desarrollo.","visible":True}, ensure_ascii=False))' "$COURSE_SHORT" "$COURSE_NAME")" "$token" 201
    COURSE_ID="$(printf '%s' "$HTTP_BODY" | py 'd["id"]')"
    echo "creado: curso «$COURSE_NAME»"
  fi
}

ensure_enrolment() {   # ensure_enrolment TOKEN USER_ID ROL USUARIO
  local token="$1" uid="$2" role="$3" username="$4"
  api "$TENANT_HOST" GET "/api/tenant/courses/$COURSE_ID/participants?size=200" "" "$token"
  if printf '%s' "$HTTP_BODY" | py 'str(any(p["user"]["id"] == "'"$uid"'" for p in d["content"])).lower()' | grep -q '^true$'; then
    echo "ya existe: matrícula de $username ($role)"
  else
    api "$TENANT_HOST" POST "/api/tenant/courses/$COURSE_ID/enrollments" \
      "$(python3 -c 'import json,sys
print(json.dumps({"userIds":[sys.argv[1]],"roleCode":sys.argv[2]}))' "$uid" "$role")" "$token" 201
    echo "creada: matrícula de $username ($role)"
  fi
}

ensure_material() {
  local token="$1" section_id item_id
  api "$TENANT_HOST" GET "/api/tenant/courses/$COURSE_ID/material" "" "$token"
  section_id="$(printf '%s' "$HTTP_BODY" | py 'next((s["id"] for s in d["sections"] if s["title"] == "'"$SECTION_TITLE"'"), "")')"
  if [[ -n "$section_id" ]]; then
    echo "ya existe: sección «$SECTION_TITLE»"
    item_id="$(printf '%s' "$HTTP_BODY" | py 'next((i["id"] for s in d["sections"] if s["id"] == "'"$section_id"'" for i in s["items"] if i["title"] == "'"$ITEM_TITLE"'"), "")')"
  else
    api "$TENANT_HOST" POST "/api/tenant/courses/$COURSE_ID/sections" "$(py_json title "$SECTION_TITLE" summary "Primera unidad del curso de ejemplo.")" "$token" 201
    section_id="$(printf '%s' "$HTTP_BODY" | py 'd["id"]')"; item_id=""
    echo "creada: sección «$SECTION_TITLE»"
  fi
  if [[ -n "$item_id" ]]; then
    echo "ya existe: ítem «$ITEM_TITLE»"
  else
    api "$TENANT_HOST" POST "/api/tenant/sections/$section_id/items" "$(py_json kind LINK url "$ITEM_URL" title "$ITEM_TITLE")" "$token" 201
    item_id="$(printf '%s' "$HTTP_BODY" | py 'd["id"]')"
    echo "creado: ítem «$ITEM_TITLE»"
  fi
  # Publicar es idempotente: así una pasada interrumpida entre crear y publicar se corrige en la siguiente.
  api "$TENANT_HOST" PUT "/api/tenant/sections/$section_id/publication" '{"status":"PUBLISHED"}' "$token"
  api "$TENANT_HOST" PUT "/api/tenant/items/$item_id/publication" '{"status":"PUBLISHED"}' "$token"
}

ensure_event() {
  local token="$1" window
  # El calendario admite como mucho 92 días por consulta: se mira de hace 80 días a dentro de 10 (el evento se crea a +7 días).
  window="$(python3 -c 'import datetime as t
n=t.datetime.now(t.timezone.utc)
f="%Y-%m-%dT%H:%M:%SZ"
print((n-t.timedelta(days=80)).strftime(f)+" "+(n+t.timedelta(days=10)).strftime(f))')"
  api "$TENANT_HOST" GET "/api/tenant/calendar?from=${window% *}&to=${window#* }&courseId=$COURSE_ID" "" "$token"
  if printf '%s' "$HTTP_BODY" | grep -q "\"title\":\"$EVENT_TITLE\""; then
    echo "ya existe: evento «$EVENT_TITLE»"
  else
    api "$TENANT_HOST" POST "/api/tenant/courses/$COURSE_ID/events" "$(python3 -c 'import json,sys,datetime as t
d=(t.datetime.now(t.timezone.utc)+t.timedelta(days=7)).replace(hour=15,minute=0,second=0,microsecond=0)
print(json.dumps({"title":sys.argv[1],"description":"Presentación del curso de ejemplo.","startsAt":d.strftime("%Y-%m-%dT%H:%M:%SZ"),
  "durationMinutes":60,"timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://example.org/clase-de-bienvenida"}, ensure_ascii=False))' "$EVENT_TITLE")" "$token" 201
    echo "creado: evento «$EVENT_TITLE»"
  fi
}

seed() {
  wait_for_backend
  ensure_institution
  local admin_token teacher_id est1_id est2_id
  admin_token="$(login "$ADMIN_EMAIL" "$ADMIN_PASSWORD")" || exit 1
  ensure_user "$admin_token" docente "Docente Demo";      teacher_id="$USER_ID"
  ensure_user "$admin_token" est1 "Estudiante Uno";       est1_id="$USER_ID"
  ensure_user "$admin_token" est2 "Estudiante Dos";       est2_id="$USER_ID"
  ensure_course "$admin_token"
  ensure_enrolment "$admin_token" "$teacher_id" teacher docente
  ensure_enrolment "$admin_token" "$est1_id" student est1
  ensure_enrolment "$admin_token" "$est2_id" student est2
  ensure_material "$admin_token"
  ensure_event "$admin_token"
  cat <<EOF

Datos de ejemplo listos (sólo desarrollo, ficticios).
  Aplicación: $FRONTEND_URL   (API: $API_BASE, host de la institución: $TENANT_HOST)
  Administrador: $ADMIN_EMAIL / $ADMIN_PASSWORD
  Docente:       docente / $USER_PASSWORD
  Estudiantes:   est1 / $USER_PASSWORD   y   est2 / $USER_PASSWORD
  Curso:         «$COURSE_NAME» (sección «$SECTION_TITLE», ítem «$ITEM_TITLE», evento «$EVENT_TITLE»)
EOF
}

# --- --check ----------------------------------------------------------------------------------------------------------
check() {
  local fail=0 out1="$WORK/run1.txt" out2="$WORK/run2.txt" me
  ok()  { echo "  OK   $*"; }
  bad() { echo "  FALLA $*" >&2; fail=1; }

  echo "== Pasada 1"
  bash "$0" "$API_BASE" >"$out1" 2>&1 || { cat "$out1" >&2; die "la primera ejecución del seed falló"; }
  cat "$out1"
  echo "== Pasada 2 (debe ser idempotente)"
  bash "$0" "$API_BASE" >"$out2" 2>&1 || { cat "$out2" >&2; die "la segunda ejecución del seed falló"; }
  cat "$out2"

  echo "== Comprobaciones"
  grep -q "ya existe: curso «$COURSE_NAME»" "$out2" && ok "la segunda pasada dice «ya existe» para el curso" || bad "la segunda pasada no imprimió «ya existe: curso»"
  grep -q "^cread[oa]:" "$out2" && bad "la segunda pasada creó algo: $(grep '^cread[oa]:' "$out2" | tr '\n' ';')" || ok "la segunda pasada no crea nada"

  local admin_token
  admin_token="$(login "$ADMIN_EMAIL" "$ADMIN_PASSWORD")" && ok "login admin ($ADMIN_EMAIL)" || bad "login admin"
  api "$TENANT_HOST" GET "/api/tenant/courses?includeHidden=true&size=100" "" "$admin_token"
  local n; n="$(printf '%s' "$HTTP_BODY" | py 'sum(1 for c in d["content"] if c["fullName"] == "'"$COURSE_NAME"'")')"
  [[ "$n" == 1 ]] && ok "GET /api/tenant/courses devuelve exactamente un «$COURSE_NAME»" || bad "hay $n cursos «$COURSE_NAME» (se esperaba 1)"

  local who token
  for who in docente est1; do
    if token="$(login "$who" "$USER_PASSWORD")"; then
      ok "login $who"
      api "$TENANT_HOST" GET /api/tenant/me/courses "" "$token"
      printf '%s' "$HTTP_BODY" | grep -q "$COURSE_NAME" && ok "$who ve «$COURSE_NAME» en sus cursos" || bad "$who no ve «$COURSE_NAME» en /me/courses"
    else
      bad "login $who"
    fi
  done
  if [[ $fail == 0 ]]; then echo "PASS: seed.sh --check"; else echo "FAIL: seed.sh --check" >&2; return 1; fi
}

if [[ $CHECK == 1 ]]; then check; else seed; fi
