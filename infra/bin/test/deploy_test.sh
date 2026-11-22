#!/usr/bin/env bash
# Pruebas de deploy.sh y rollback.sh. No necesitan servidor, Docker ni red:
#   bash infra/bin/test/deploy_test.sh        (requiere bash y git)
#
# Se construye en un directorio temporal un repositorio git de verdad (el «origen») con las
# etiquetas v0.0.1 (migraciones hasta V39), v0.0.2 (+V40 aditiva), v0.0.3 (+V41 breaking, y
# cambia el Caddyfile) y v0.0.4 (+V42 sin cabecera). Cada escenario clona ese origen en
# APP_DIR (sin etiquetas, para que `git fetch --tags` tenga trabajo) y ejecuta los scripts
# con un `docker`, un `git` (que delega en el real y deja huella), un `curl` y un backup.sh
# falsos que anotan cada llamada en $CALLS_LOG, en orden.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BIN="$(dirname "$HERE")"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
command -v git >/dev/null 2>&1 || { echo "Falta git" >&2; exit 1; }
REAL_GIT="$(command -v git)"

# Todos los escenarios corren con un locale UTF-8 (el de una terminal normal de Mac): con él, en bash 3.2,
# los rangos como [a-z] siguen el orden del locale y un validador sin LC_ALL=C aceptaría mayúsculas o
# letras acentuadas. Se usa el primero que exista; el alpine de in-docker.sh (musl) no trae `locale`
# y acepta C.UTF-8.
TEST_LOCALE=""
if command -v locale >/dev/null 2>&1; then
  # En una variable y con case: `locale -a | grep -q` falla con pipefail cuando grep corta la tubería.
  LOCALES="$(locale -a 2>/dev/null || true)"
  for l in en_US.UTF-8 en_US.utf8 C.UTF-8 C.utf8; do
    case "
$LOCALES
" in *"
$l
"*) TEST_LOCALE="$l"; break ;; esac
  done
else
  TEST_LOCALE=C.UTF-8
fi
[ -n "$TEST_LOCALE" ] || echo "aviso: no hay ningún locale UTF-8 instalado; los escenarios corren con el locale del entorno" >&2

PASS=0
FAILS=0
t() { # t "descripción" comando...
  local desc="$1"; shift
  if "$@" >/dev/null 2>&1; then
    echo "PASS: $desc"; PASS=$((PASS + 1))
  else
    echo "FAIL: $desc"; FAILS=$((FAILS + 1))
  fi
}

# --- el origen: un repositorio con migraciones y etiquetas ----------------------------------
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_SYSTEM=/dev/null
ORIGIN="$TMP/origin"
MIG=backend/src/main/resources/db/migration
g() { "$REAL_GIT" -C "$ORIGIN" -c user.name=t -c user.email=t@t -c commit.gpgsign=false "$@"; }
"$REAL_GIT" init -q "$ORIGIN"
mkdir -p "$ORIGIN/$MIG" "$ORIGIN/infra/caddy"
printf 'CREATE TABLE a();\n' > "$ORIGIN/$MIG/V1__init.sql"
printf 'ALTER TABLE a ADD COLUMN x int;\n' > "$ORIGIN/$MIG/V39__event_meeting.sql"   # sin cabecera: anterior a la convención
printf 'services: {}\n' > "$ORIGIN/infra/compose.prod.yml"
printf ':80 { respond "v1" }\n' > "$ORIGIN/infra/caddy/Caddyfile.api"
g add -A; g commit -q -m v1; g tag v0.0.1
printf -- '-- compat: additive\nALTER TABLE a ADD COLUMN y int;\n' > "$ORIGIN/$MIG/V40__aditiva.sql"
g add -A; g commit -q -m v2; g tag v0.0.2
printf -- '-- compat: breaking\nALTER TABLE a DROP COLUMN x;\n' > "$ORIGIN/$MIG/V41__rompe.sql"
printf ':80 { respond "v3" }\n' > "$ORIGIN/infra/caddy/Caddyfile.api"
g add -A; g commit -q -m v3; g tag v0.0.3
printf 'ALTER TABLE a ADD COLUMN z int;\n' > "$ORIGIN/$MIG/V42__sin_cabecera.sql"
g add -A; g commit -q -m v4; g tag v0.0.4
mkdir -p "$ORIGIN/$MIG/sub"
printf -- '-- compat: additive\nSELECT 1;\n' > "$ORIGIN/$MIG/sub/V50__anidada.sql"
g add -A; g commit -q -m v5; g tag v0.0.5   # migración en un subdirectorio: no soportada

# --- los falsos ------------------------------------------------------------------------------
FAKE="$TMP/fake"; mkdir -p "$FAKE"
cat > "$FAKE/docker" <<'STUB'
#!/usr/bin/env bash
echo "docker $*" >> "$CALLS_LOG"
sub=""; prev=""; svc=""
for a in "$@"; do
  case "$a" in build|up|exec|ps|logs|load|tag|image|inspect|images|rm|pull|push|manifest|rmi) [ -n "$sub" ] || sub="$a" ;; esac
  [ "$prev" = "-T" ] && svc="$a"
  prev="$a"
done
cur_env="$(grep '^APP_VERSION=' "$ENV_DIR/.env" 2>/dev/null | cut -d= -f2 || true)"
case "$sub" in
  build|up)
    echo "#state $sub: env=$cur_env proc=${APP_VERSION:-}" >> "$CALLS_LOG"
    echo "#prev $sub: $(cat "$ENV_DIR/.previous" 2>/dev/null || echo none)" >> "$CALLS_LOG" ;;
  tag) echo "#state tag: env=$cur_env" >> "$CALLS_LOG" ;;
esac
[ "$sub" != up ] || [ -z "${FAKE_UP_SLEEP:-}" ] || sleep "$FAKE_UP_SLEEP"
case "$sub" in
  build) [ -z "${FAKE_BUILD_FAIL:-}" ] || exit 1 ;;
  up) [ -z "${FAKE_UP_FAIL:-}" ] || exit 1 ;;
  exec)
    [ -z "${FAKE_READY_FAIL:-}" ] || exit 22
    if [ "$svc" = platform-app ] && [ -n "${FAKE_PLATFORM_FAIL:-}" ]; then exit 22; fi ;;
  ps)
    last="${!#}"; n=1
    if [ "$last" = app ]; then n="${APP_REPLICAS:-$(grep '^APP_REPLICAS=' "$ENV_DIR/.env" | cut -d= -f2)}"; n="${n:-2}"; fi
    i=1; while [ "$i" -le "$n" ]; do echo "$last-$i"; i=$((i + 1)); done ;;
  inspect) echo "${FAKE_HEALTH:-healthy}" ;;
  manifest)
    [ -z "${FAKE_MANIFEST_MISSING:-}" ] || { [ -z "${FAKE_MANIFEST_ERR:-}" ] || echo "$FAKE_MANIFEST_ERR" >&2; exit 1; } ;;
  images) [ -z "${FAKE_IMAGES:-}" ] || printf '%s\n' "$FAKE_IMAGES" ;;
  pull) [ -z "${FAKE_PULL_FAIL:-}" ] || exit 1 ;;
  rmi) exit "${FAKE_RMI_RC:-0}" ;;
  load) echo "Loaded image: ${FAKE_LOADED_REF:-aulasvirtuales/backend:fake-loaded}" ;;
  image)
    ref="${!#}"
    # La imagen local no existe mientras no se la reetiquete (docker tag ... aulasvirtuales/backend:...).
    if [ -n "${FAKE_IMAGE_MISSING:-}" ] && [[ "$ref" == aulasvirtuales/backend:* ]] \
        && ! grep -qE 'docker tag .* aulasvirtuales/backend:' "$CALLS_LOG"; then exit 1; fi
    case "$*" in
      *Architecture*) echo "${FAKE_ARCH:-amd64}" ;;
      *cloud.aulasvirtuales.revision*)
        if [ "${FAKE_REVISION+set}" = set ]; then echo "$FAKE_REVISION"
        else "$REAL_GIT" -C "$APP_DIR" rev-parse --verify -q "refs/tags/${ref##*:}^{commit}" || true; fi ;;
      # La marca OCI la puede heredar la imagen base: los scripts no deben mirarla.
      *org.opencontainers.image.revision*) echo "${FAKE_OCI_REVISION:-}" ;;
    esac ;;
esac
exit 0
STUB
cat > "$FAKE/git" <<STUB
#!/usr/bin/env bash
echo "git \$*" >> "\$CALLS_LOG"
case " \$* " in
  *" checkout "*) echo "#state checkout: previous=\$(cat "\$ENV_DIR/.previous" 2>/dev/null || echo none)" >> "\$CALLS_LOG" ;;
esac
exec "$REAL_GIT" "\$@"
STUB
cat > "$FAKE/curl" <<'STUB'
#!/usr/bin/env bash
echo "curl $*" >> "$CALLS_LOG"
exit "${FAKE_CURL_RC:-0}"
STUB
cat > "$FAKE/backup.sh" <<'STUB'
#!/usr/bin/env bash
echo "backup.sh $*" >> "$CALLS_LOG"
echo "#state backup: env=$(grep '^APP_VERSION=' "$ENV_DIR/.env" | cut -d= -f2)" >> "$CALLS_LOG"
echo "#prev backup: $(cat "$ENV_DIR/.previous" 2>/dev/null || echo none)" >> "$CALLS_LOG"
[ -z "${FAKE_BACKUP_FAIL:-}" ] || { echo "backup de mentira roto" >&2; exit 1; }
echo "/fake/backups/20260101T000000Z-$1.dump.age"
STUB
REAL_MV="$(command -v mv)"
cat > "$FAKE/mv" <<STUB
#!/usr/bin/env bash
echo "mv \$*" >> "\$CALLS_LOG"
[ -z "\${FAKE_MV_FAIL:-}" ] || { echo "mv: simulado: no queda espacio en el dispositivo" >&2; exit 1; }
exec "$REAL_MV" "\$@"
STUB
cat > "$FAKE/uname" <<STUB
#!/usr/bin/env bash
if [ "\${1:-}" = "-m" ]; then echo "\${FAKE_UNAME_M:-x86_64}"; exit 0; fi
exec "$(command -v uname)" "\$@"
STUB
chmod +x "$FAKE"/*

# --- escenarios ----------------------------------------------------------------------------------
S=""; LAST_OUT=""; LAST_RC=0; FLYWAY=39; STDIN_TEXT=""; EXTRA_ENV=()

# scenario <nombre> [versión-en-marcha]: APP_DIR clonado y puesto en esa versión, env, registros.
scenario() {
  local name="$1" running="${2:-v0.0.1}"
  S="$TMP/s-$name"; rm -rf "$S"; mkdir -p "$S/env" "$S/backups"
  "$REAL_GIT" clone -q --no-tags "$ORIGIN" "$S/app"
  "$REAL_GIT" -C "$S/app" checkout -q --detach "$("$REAL_GIT" -C "$ORIGIN" rev-parse "$running")"
  printf 'APP_VERSION=%s\nPROXY_TOKEN=secreto\nIMAGE_REGISTRY_REPO=ghcr.io/test/backend\n' "$running" > "$S/env/.env"
  : > "$S/calls.log"
  FLYWAY=39; STDIN_TEXT=""; EXTRA_ENV=()
}

# set_registry <valor>: cambia IMAGE_REGISTRY_REPO del .env; sin valor, quita la línea.
set_registry() {
  if [ $# -eq 0 ]; then sed -i.bak '/^IMAGE_REGISTRY_REPO=/d' "$S/env/.env"
  else sed -i.bak "s|^IMAGE_REGISTRY_REPO=.*|IMAGE_REGISTRY_REPO=$1|" "$S/env/.env"; fi
  rm -f "$S/env/.env.bak"
}

# with_tags: el clon ya conoce las etiquetas (rollback.sh no usa la red; un despliegue anterior las trajo).
with_tags() { "$REAL_GIT" -C "$S/app" fetch -q --tags; }

# run <script> args...: ejecuta deploy.sh/rollback.sh; deja LAST_OUT (stdout+stderr) y LAST_RC.
run() {
  local script="$1"; shift
  LAST_RC=0
  LAST_OUT="$(printf '%s' "$STDIN_TEXT" | env -u IMAGE_REGISTRY_REPO LC_ALL="$TEST_LOCALE" \
    REAL_GIT="$REAL_GIT" APP_DIR="$S/app" ENV_DIR="$S/env" LOCK_DIR="$S/lock" BACKUP_SH="$FAKE/backup.sh" BACKUP_DIR="$S/backups" \
    BACKUP_ENV_FILE="$S/no-existe" CALLS_LOG="$S/calls.log" FLYWAY_VERSION_OVERRIDE="$FLYWAY" \
    WAIT_TIMEOUT=2 WAIT_INTERVAL=1 PATH="$FAKE:$PATH" \
    ${EXTRA_ENV[@]+"${EXTRA_ENV[@]}"} \
    bash "$BIN/$script" "$@" 2>&1)" || LAST_RC=$?
}

has() { grep -qE -- "$1" "$S/calls.log"; }
nolines() { ! grep -qE -- "$1" "$S/calls.log"; }
line_of() { grep -nE -- "$1" "$S/calls.log" | head -n 1 | cut -d: -f1; }
before() { # before <patrón a> <patrón b>: ambas existen y a aparece antes que b
  local a b; a="$(line_of "$1")"; b="$(line_of "$2")"
  [ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ]
}
count_is() { [ "$(grep -cE -- "$1" "$S/calls.log" || true)" = "$2" ]; }
out_has() { local f=-E; if [ "$1" = -i ]; then f=-iE; shift; fi; printf '%s' "$LAST_OUT" | grep -q $f -- "$1"; }
out_hasnt() { ! printf '%s' "$LAST_OUT" | grep -qE -- "$1"; }
rc_is() { [ "$LAST_RC" = "$1" ]; }
rc_not0() { [ "$LAST_RC" != 0 ]; }
empty_log() { [ ! -s "$S/calls.log" ]; }
env_version() { grep '^APP_VERSION=' "$S/env/.env" | cut -d= -f2; }
env_is() { [ "$(env_version)" = "$1" ]; }
env_lines_is() { [ "$(grep -c '^APP_VERSION=' "$S/env/.env")" = "$1" ]; }
file_is() { [ "$(cat "$1")" = "$2" ]; }
head_is() { [ "$("$REAL_GIT" -C "$S/app" rev-parse HEAD)" = "$("$REAL_GIT" -C "$ORIGIN" rev-parse "$1")" ]; }
mode_is() { [ "$( (stat -c %a "$1" 2>/dev/null || stat -f %Lp "$1") )" = "$2" ]; }
no_env_temps() { [ -z "$(find "$S/env" -maxdepth 1 -name '.env.*' | head -n 1)" ]; }
sha_of_str() { if command -v sha256sum >/dev/null 2>&1; then sha256sum | cut -d' ' -f1; else shasum -a 256 | cut -d' ' -f1; fi; }
caddy_sha() { "$REAL_GIT" -C "$ORIGIN" show "$1:infra/caddy/Caddyfile.api" | sha_of_str; }

# === 1. despliegue correcto, el orden de los pasos ====================================================
scenario ok
printf 'APP_BASE_DOMAIN=example.test\nAPP_REPLICAS=3\n' >> "$S/env/.env"
FLYWAY=39
run deploy.sh v0.0.2 --yes
t "[ok] deploy.sh v0.0.2 --yes sale con 0 (V40 aditiva, sin confirmación)" rc_is 0
t "[ok] git fetch --tags antes del checkout" before 'git .*fetch --tags' 'git .*checkout .*v0\.0\.2'
t "[ok] .previous existe con la versión anterior" file_is "$S/env/.previous" v0.0.1
t "[ok] .previous NO se escribe antes del checkout ni del respaldo (solo tras el punto de no retorno)" has '^#state checkout: previous=none$'
t "[ok] .previous aún no existe al hacer el respaldo ni el build" has '^#prev backup: none$'
t "[ok] .previous existe ya cuando arranca el primer up (se escribe al activar la versión)" has '^#prev up: v0\.0\.1$'
t "[ok] el checkout deja HEAD en v0.0.2" head_is v0.0.2
t "[ok] backup.sh recibe pre-deploy-v0.0.2" has '^backup\.sh pre-deploy-v0\.0\.2$'
t "[ok] el backup va antes del checkout (versión en marcha)" before '^backup\.sh' 'checkout .*v0\.0\.2'
REG='ghcr\.io/test/backend'
t "[ok] comprueba el registro ANTES del respaldo" before "docker manifest inspect $REG:v0\\.0\\.2" '^backup\.sh'
t "[ok] respaldo ANTES de descargar" before '^backup\.sh' "docker pull $REG:v0\\.0\\.2"
t "[ok] al hacer el backup APP_VERSION del .env sigue siendo la anterior" has '^#state backup: env=v0\.0\.1$'
t "[ok] descarga ANTES del primer up" before "docker pull $REG:v0\\.0\\.2" 'docker compose .* up '
t "[ok] reetiqueta con el nombre local" has "docker tag $REG:v0\\.0\\.2 aulasvirtuales/backend:v0\\.0\\.2$"
t "[ok] al reetiquetar el .env sigue en la versión anterior" before "docker tag $REG" '^#state up: env=v0\.0\.2'
t "[ok] al reetiquetar el .env vale exactamente la versión anterior" has '^#state tag: env=v0\.0\.1$'
t "[ok] ningún reetiquetado ve ya la versión nueva en el .env" nolines '^#state tag: env=v0\.0\.2'
t "[ok] quita el alias del registro" has "docker rmi $REG:v0\\.0\\.2$"
t "[ok] no compila en el servidor" nolines 'docker compose .* build'
t "[ok] primer up: --no-deps --scale app=1 app" has 'docker compose .* up -d --no-deps --scale app=1 app$'
t "[ok] up con app=1 ANTES del up con app=3 (APP_REPLICAS del .env)" before 'up -d --no-deps --scale app=1 app' 'up -d --scale app=3$'
t "[ok] APP_VERSION=v0.0.2 escrita en el .env" env_is v0.0.2
t "[ok] el .env conserva el resto de variables" grep -qx 'PROXY_TOKEN=secreto' "$S/env/.env"
t "[ok] una sola línea APP_VERSION" env_lines_is 1
t "[ok] el .env se escribe antes del primer up" has '^#state up: env=v0\.0\.2 proc=v0\.0\.2$'
t "[ok] humo: readiness de app" has 'exec -T app curl -fsS http://localhost:8080/actuator/health/readiness'
t "[ok] humo: readiness de platform-app" has 'exec -T platform-app curl -fsS http://localhost:8080/actuator/health/readiness'
t "[ok] humo: jwks.json desde app con el Host de plataforma (APP_BASE_DOMAIN)" has 'exec -T app curl -fsS -H Host: example\.test http://localhost:8080/\.well-known/jwks\.json'
t "[ok] humo: readiness por Caddy en api.<dominio>" has '^curl .*https://api\.example\.test/actuator/health/readiness'
t "[ok] el humo es de solo lectura: no ejecuta smoke.sh" nolines 'smoke'
t "[ok] el humo no hace POST" nolines '^curl .*(-X|--request|--data|-d )'
t "[ok] resumen: versión anterior" out_has 'anterior.*v0\.0\.1'
t "[ok] resumen: versión nueva" out_has 'nueva.*v0\.0\.2'
t "[ok] resumen: Flyway antes y después" out_has 'Flyway.*39.*39'
t "[ok] el bloqueo se libera al terminar" test ! -e "$S/lock"
t "[ok] primera vez sin sha guardado: se recrea Caddy" has 'up -d --no-deps --force-recreate caddy$'
t "[ok] se guarda el sha256 del Caddyfile.api" test -s "$S/env/.caddyfile.sha256"
t "[ok] el .env se reemplaza por rename (mv -f temporal -> .env) desde un temporal del MISMO directorio" has "^mv -f $S/env/\\.env\\.[A-Za-z0-9]+ $S/env/\\.env$"
t "[ok] el .env queda con modo 600" mode_is "$S/env/.env" 600
t "[ok] no quedan temporales .env.* junto al .env" no_env_temps
t "[ok] un archivo creado por el checkout conserva el modo 644 aunque el script corra con umask 077" mode_is "$S/app/$MIG/V40__aditiva.sql" 644

# Caddyfile.api: sin cambios no se recrea; con cambios sí.
scenario caddy-same
caddy_sha v0.0.2 > "$S/env/.caddyfile.sha256"
run deploy.sh v0.0.2 --yes
t "[caddy-igual] sale con 0" rc_is 0
t "[caddy-igual] Caddyfile.api sin cambios: NO se recrea Caddy" nolines 'force-recreate'
scenario caddy-changed
printf 'deadbeef\n' > "$S/env/.caddyfile.sha256"
run deploy.sh v0.0.2 --yes
t "[caddy-cambia] sha distinto: se recrea Caddy" has 'up -d --no-deps --force-recreate caddy$'
t "[caddy-cambia] el sha guardado pasa a ser el nuevo" file_is "$S/env/.caddyfile.sha256" "$(caddy_sha v0.0.2)"

# === 2. el respaldo falla: no se hace nada más ===========================================================
scenario backup-fail
EXTRA_ENV=(FAKE_BACKUP_FAIL=1)
run deploy.sh v0.0.2 --yes
t "[backup-falla] sale distinto de 0" rc_not0
t "[backup-falla] se intentó el respaldo" has '^backup\.sh pre-deploy-v0\.0\.2$'
t "[backup-falla] no hay build" nolines 'docker (compose .* build|pull)'
t "[backup-falla] no hay up" nolines 'docker compose .* up '
t "[backup-falla] no se crea ni carga ninguna imagen" nolines 'docker (load|tag)'
t "[backup-falla] el .env conserva APP_VERSION=v0.0.1" env_is v0.0.1
t "[backup-falla] el árbol de trabajo sigue en v0.0.1" head_is v0.0.1
t "[backup-falla] no llega a hacer checkout (el respaldo va antes)" nolines 'git .*checkout '
t "[backup-falla] el mensaje habla del respaldo" out_has -i 'respaldo'
t "[backup-falla] el bloqueo se libera" test ! -e "$S/lock"

# El reemplazo del .env falla (disco lleno, I/O...): el original queda byte a byte igual y con su modo.
scenario env-write-fail
chmod 600 "$S/env/.env"; cp -p "$S/env/.env" "$S/env.orig"
EXTRA_ENV=(FAKE_MV_FAIL=1)
run deploy.sh v0.0.2 --yes
t "[.env atómico] si falla el reemplazo, deploy.sh sale distinto de 0" rc_not0
t "[.env atómico] el .env original es idéntico byte a byte" cmp "$S/env.orig" "$S/env/.env"
t "[.env atómico] conserva el modo 600" mode_is "$S/env/.env" 600
t "[.env atómico] no deja temporales con secretos" no_env_temps
t "[.env atómico] el mensaje dice que el .env queda intacto" out_has 'intacto'
t "[.env atómico] no se arranca nada" nolines 'docker compose .* up '
t "[.env atómico] el árbol de trabajo vuelve a v0.0.1 (COMMITTED=0)" head_is v0.0.1

# === 3. --dry-run no ejecuta nada ===============================================================================
scenario dry
run deploy.sh v0.0.0-test --dry-run
t "[dry-run] sale con 0 aunque la etiqueta no exista (sin red)" rc_is 0
t "[dry-run] imprime git fetch --tags" out_has 'git .*fetch --tags'
t "[dry-run] imprime el respaldo pre-deploy-v0.0.0-test" out_has 'backup\.sh pre-deploy-v0\.0\.0-test'
t "[dry-run] imprime la descarga del registro" out_has 'docker pull'
t "[dry-run] imprime up con app=1" out_has 'scale app=1'
t "[dry-run] imprime APP_VERSION=v0.0.0-test" out_has 'APP_VERSION=v0\.0\.0-test'
t "[dry-run] imprime la espera de readiness" out_has -i 'readiness'
t "[dry-run] no se llamó a docker, git ni backup" empty_log
t "[dry-run] el .env no cambió" env_is v0.0.1
t "[dry-run] no se escribió .previous" test ! -e "$S/env/.previous"
t "[dry-run] no se tomó el bloqueo" test ! -e "$S/lock"
t "[dry-run] HEAD sigue en v0.0.1" head_is v0.0.1
run deploy.sh v0.0.0-test --dry-run --image /no/existe.tar
t "[dry-run --image] sale con 0 aunque el archivo no exista" rc_is 0
t "[dry-run --image] imprime docker load -i" out_has 'docker load -i /no/existe\.tar'

# === 3b. la imagen viene del registro (defecto), de --build o de --image ========================================
scenario sin-registro
set_registry
run deploy.sh v0.0.2 --yes
t "[sin-registro] falla" rc_not0
t "[sin-registro] nombra IMAGE_REGISTRY_REPO" out_has 'IMAGE_REGISTRY_REPO'
t "[sin-registro] ofrece --build" out_has -- '--build'
t "[sin-registro] antes de respaldo, checkout y registro" nolines '^backup|checkout|docker (pull|manifest)'
t "[sin-registro] el .env no cambia" env_is v0.0.1
scenario registro-mal-escrito
for bad in 'ghcr.io/Test/Backend' 'ghcr.io/test/backend:v1' 'ghcr.io/test/backend/' 'ghcr.io/test/back end' \
    'ghcr.io/tést/x' '-x/y' '/x/y' '.x/y' 'ghcr.io//x'; do
  : > "$S/calls.log"
  set_registry "$bad"
  run deploy.sh v0.0.2 --yes
  t "[registro mal escrito: $bad] falla" rc_not0
  t "[registro mal escrito: $bad] sin respaldo ni docker" nolines '^backup|^docker'
done
scenario sin-publicar
EXTRA_ENV=(FAKE_MANIFEST_MISSING=1 FAKE_MANIFEST_ERR='primera linea de ruido
unauthorized: token de prueba caducado')
run deploy.sh v0.0.2 --yes
t "[sin-publicar] falla" rc_not0
t "[sin-publicar] dice cómo publicar" out_has 'make release TAG=v0\.0\.2'
t "[sin-publicar] incluye la última línea del stderr de docker manifest inspect" out_has 'unauthorized: token de prueba caducado'
t "[sin-publicar] solo la última línea" out_hasnt 'primera linea de ruido'
t "[sin-publicar] sin respaldo, checkout ni descarga" nolines '^backup|checkout|docker pull'
t "[sin-publicar] el árbol sigue en v0.0.1" head_is v0.0.1
scenario descarga-falla
EXTRA_ENV=(FAKE_PULL_FAIL=1)
run deploy.sh v0.0.2 --yes
t "[descarga-falla] falla" rc_not0
t "[descarga-falla] el .env sigue en v0.0.1" env_is v0.0.1
t "[descarga-falla] el árbol vuelve a v0.0.1" head_is v0.0.1
t "[descarga-falla] no hay up" nolines 'docker compose .* up '
t "[descarga-falla] no se reetiqueta" nolines 'docker tag'
scenario commit-distinto
EXTRA_ENV=(FAKE_REVISION=deadbeef)
run deploy.sh v0.0.2 --yes
t "[commit-distinto] falla" rc_not0
t "[commit-distinto] el mensaje habla del commit" out_has 'commit'
t "[commit-distinto] el .env sigue en v0.0.1" env_is v0.0.1
t "[commit-distinto] el árbol vuelve a v0.0.1" head_is v0.0.1
t "[commit-distinto] no se reetiqueta" nolines 'docker tag'
t "[commit-distinto] quita el alias descargado" has "docker rmi $REG:v0\\.0\\.2"
scenario sin-marca
EXTRA_ENV=(FAKE_REVISION=)
run deploy.sh v0.0.2 --yes
t "[sin-marca] falla" rc_not0
t "[sin-marca] el mensaje habla del commit" out_has 'commit'
t "[sin-marca] el .env sigue en v0.0.1" env_is v0.0.1
scenario arquitectura
EXTRA_ENV=(FAKE_ARCH=arm64)
run deploy.sh v0.0.2 --yes
t "[arquitectura] falla" rc_not0
t "[arquitectura] el mensaje habla de la arquitectura" out_has 'arquitectura'
t "[arquitectura] el .env sigue en v0.0.1" env_is v0.0.1
t "[arquitectura] no hay up" nolines 'docker compose .* up '
scenario servidor-raro
EXTRA_ENV=(FAKE_UNAME_M=riscv64)
run deploy.sh v0.0.2 --yes
t "[servidor-raro] falla" rc_not0
t "[servidor-raro] sin respaldo" nolines '^backup'
scenario rmi-falla
EXTRA_ENV=(FAKE_RMI_RC=1)
run deploy.sh v0.0.2 --yes
t "[rmi-falla] despliega igual" rc_is 0
t "[rmi-falla] APP_VERSION=v0.0.2" env_is v0.0.2
t "[rmi-falla] avisa del alias que no se pudo quitar" out_has 'aviso: no se pudo quitar el alias'
scenario misma-etiqueta v0.0.2; with_tags
FLYWAY=40
EXTRA_ENV=(FAKE_REVISION=deadbeef)
run deploy.sh v0.0.2 --yes
t "[misma-etiqueta] la comprobación de commit falla" rc_not0
t "[misma-etiqueta] no se pisa el nombre local" nolines 'docker tag'
t "[misma-etiqueta] solo se quita el alias del registro" nolines 'docker rmi aulasvirtuales/backend'
scenario build
run deploy.sh v0.0.2 --yes --build
t "[--build] sale con 0" rc_is 0
t "[--build] backup ANTES de build" before '^backup\.sh' 'docker compose .* build'
t "[--build] build ANTES del primer up" before 'docker compose .* build' 'docker compose .* up '
t "[--build] build solo del servicio app" has 'docker compose .* build app$'
t "[--build] el build recibe APP_VERSION=v0.0.2" has '^#state build: env=v0\.0\.1 proc=v0\.0\.2$'
t "[--build] no usa el registro" nolines 'docker (pull|manifest)'
t "[--build] comprueba la arquitectura de la imagen" has 'docker image inspect .*Architecture'
scenario build-e-image
: > "$S/x.tar"
run deploy.sh v0.0.2 --yes --build --image "$S/x.tar"
t "[--build con --image] es un error de uso" rc_not0
t "[--build con --image] explica el uso" out_has 'uso:'
t "[--build con --image] no ejecuta nada" empty_log
scenario dry-registro
run deploy.sh v0.0.2 --dry-run
t "[dry-run registro] sale con 0" rc_is 0
t "[dry-run registro] imprime la descarga" out_has 'docker pull'
t "[dry-run registro] no imprime el build" out_hasnt 'build app'
t "[dry-run registro] no ejecuta nada" empty_log
scenario dry-build
run deploy.sh v0.0.2 --dry-run --build
t "[dry-run --build] imprime el build" out_has 'build app'
t "[dry-run --build] no imprime la descarga" out_hasnt 'docker pull'

# === 4. migraciones breaking y confirmación ===========================================================================
scenario brk-noyes; FLYWAY=40; STDIN_TEXT=""
run deploy.sh v0.0.3
t "[breaking sin --yes ni respuesta] aborta" rc_not0
t "[breaking sin --yes ni respuesta] lista V41__rompe.sql" out_has 'V41__rompe\.sql'
t "[breaking sin --yes ni respuesta] el respaldo SÍ se hizo (va antes)" has '^backup\.sh pre-deploy-v0\.0\.3$'
t "[breaking sin --yes ni respuesta] no hay build ni up" nolines 'docker (compose .* (build|up) |pull)'
t "[breaking sin --yes ni respuesta] el .env sigue en v0.0.1" env_is v0.0.1
t "[breaking sin --yes ni respuesta] el árbol vuelve a v0.0.1" head_is v0.0.1

scenario brk-no; FLYWAY=40; STDIN_TEXT=$'no\n'
run deploy.sh v0.0.3
t "[breaking, responde no] aborta" rc_not0
t "[breaking, responde no] no hay build" nolines 'docker (compose .* build|pull)'

scenario brk-yes-noanswer; FLYWAY=40; STDIN_TEXT=""
run deploy.sh v0.0.3 --yes
t "[breaking con --yes] --yes NO omite la confirmación cuando hay pendientes: aborta" rc_not0
t "[breaking con --yes] no hay build" nolines 'docker (compose .* build|pull)'
t "[breaking con --yes] el .env sigue en v0.0.1" env_is v0.0.1

scenario brk-confirmed; FLYWAY=40; STDIN_TEXT=$'si\n'
run deploy.sh v0.0.3 --yes
t "[breaking confirmado] con --yes y respuesta «si» despliega" rc_is 0
t "[breaking confirmado] APP_VERSION=v0.0.3" env_is v0.0.3
t "[breaking confirmado] el Caddyfile cambió: se recrea Caddy" has 'force-recreate caddy'

scenario brk-headerless; FLYWAY=41; STDIN_TEXT=""
run deploy.sh v0.0.4 --yes
t "[V42 sin cabecera] cuenta como breaking: aborta" rc_not0
t "[V42 sin cabecera] lo lista" out_has 'V42__sin_cabecera\.sql'
t "[V42 sin cabecera] no hay build" nolines 'docker (compose .* build|pull)'

scenario noyes-empty-noanswer; FLYWAY=39; STDIN_TEXT=""
run deploy.sh v0.0.2
t "[sin --yes, lista vacía, sin respuesta] pide confirmación y aborta" rc_not0
t "[sin --yes, lista vacía, sin respuesta] no hay build" nolines 'docker (compose .* build|pull)'
scenario noyes-empty-yes; FLYWAY=39; STDIN_TEXT=$'si\n'
run deploy.sh v0.0.2
t "[sin --yes, lista vacía, responde si] despliega" rc_is 0

# === 5. readiness falla: se avisa, no se hace rollback solo ==================================================================
scenario ready-fail
EXTRA_ENV=(FAKE_READY_FAIL=1)
run deploy.sh v0.0.2 --yes
t "[readiness] sale distinto de 0" rc_not0
t "[readiness] imprime el comando de rollback" out_has 'rollback\.sh'
t "[readiness] menciona la versión anterior" out_has 'v0\.0\.1'
t "[readiness] no hay segundo up (no se escala a N)" nolines 'up -d --scale app=2'
t "[readiness] no hace rollback solo: un único checkout" count_is 'git .*checkout ' 1
t "[readiness] el .env se queda con la versión nueva" env_is v0.0.2
t "[readiness] HEAD se queda en v0.0.2" head_is v0.0.2
t "[readiness] el bloqueo se libera" test ! -e "$S/lock"
t "[readiness] .previous conserva la anterior" file_is "$S/env/.previous" v0.0.1

scenario platform-fail
EXTRA_ENV=(FAKE_PLATFORM_FAIL=1)
run deploy.sh v0.0.2 --yes
t "[humo] falla platform-app: sale distinto de 0" rc_not0
t "[humo] imprime el comando de rollback" out_has 'rollback\.sh'
t "[humo] no recrea Caddy tras un humo fallido" nolines 'force-recreate'

scenario unhealthy
EXTRA_ENV=(FAKE_HEALTH=unhealthy)
run deploy.sh v0.0.2 --yes
t "[healthy] contenedores no healthy: sale distinto de 0" rc_not0
t "[healthy] imprime el comando de rollback" out_has 'rollback\.sh'

# === 6. --image, etiquetas y errores de uso =====================================================================================
scenario image
: > "$S/imagen.tar"
run deploy.sh v0.0.2 --yes --image "$S/imagen.tar"
t "[--image] despliega con 0" rc_is 0
t "[--image] docker load -i del archivo" has "docker load -i $S/imagen\\.tar"
t "[--image] etiqueta lo cargado como aulasvirtuales/backend:v0.0.2" has 'docker tag aulasvirtuales/backend:fake-loaded aulasvirtuales/backend:v0\.0\.2$'
t "[--image] no construye" nolines 'docker compose .* build'
t "[--image] no descarga ni consulta el registro" nolines 'docker (pull|manifest)'
scenario image-missing
run deploy.sh v0.0.2 --yes --image "$S/no-existe.tar"
t "[--image inexistente] falla" rc_not0
t "[--image inexistente] antes de tocar nada: sin respaldo ni docker" nolines '^backup|^docker'
scenario tar-arquitectura
: > "$S/imagen.tar"
EXTRA_ENV=(FAKE_ARCH=arm64)
run deploy.sh v0.0.2 --yes --image "$S/imagen.tar"
t "[tar-arquitectura] falla" rc_not0
t "[tar-arquitectura] explica la arquitectura" out_has 'arquitectura'
t "[tar-arquitectura] el .env no cambia" env_is v0.0.1
t "[tar-arquitectura] no reetiqueta con el nombre local" nolines 'docker tag aulasvirtuales/backend:fake-loaded'
t "[tar-arquitectura] quita la imagen cargada" has 'docker rmi aulasvirtuales/backend:fake-loaded$'
scenario tar-commit
: > "$S/imagen.tar"
EXTRA_ENV=(FAKE_REVISION=deadbeef)
run deploy.sh v0.0.2 --yes --image "$S/imagen.tar"
t "[tar-commit] falla" rc_not0
t "[tar-commit] explica el commit" out_has 'commit'
t "[tar-commit] el .env no cambia" env_is v0.0.1
scenario tar-sin-marca
: > "$S/imagen.tar"
EXTRA_ENV=(FAKE_REVISION=)
run deploy.sh v0.0.2 --yes --image "$S/imagen.tar"
t "[tar-sin-marca] despliega con 0" rc_is 0
t "[tar-sin-marca] avisa de la marca de commit que falta" out_has 'aviso: la imagen .* no trae la marca cloud\.aulasvirtuales\.revision'
t "[tar-sin-marca] APP_VERSION=v0.0.2" env_is v0.0.2
scenario tar-con-marca
: > "$S/imagen.tar"
EXTRA_ENV=(FAKE_LOADED_REF=aulasvirtuales/backend:v0.0.2)
run deploy.sh v0.0.2 --yes --image "$S/imagen.tar"
t "[tar-con-marca] despliega con 0" rc_is 0
t "[tar-con-marca] APP_VERSION=v0.0.2" env_is v0.0.2
t "[tar-con-marca] la marca coincide: sin aviso" out_hasnt 'no trae la marca'
# docker load puede pisar cualquier etiqueta local: antes de cargar se toma una foto de todas
# (docker images) y, si la imagen cargada no sirve, se devuelve la que pisó o se quita la que no existía.
FOTO='aulasvirtuales/backend:v0.0.1 sha256:enmarcha
aulasvirtuales/backend:v0.0.2 sha256:antes
postgres:16 sha256:pg'
scenario tar-pisa-restaura
: > "$S/imagen.tar"
EXTRA_ENV=(FAKE_LOADED_REF=aulasvirtuales/backend:v0.0.2 FAKE_ARCH=arm64 FAKE_IMAGES="$FOTO")
run deploy.sh v0.0.2 --yes --image "$S/imagen.tar"
t "[tar-pisa-restaura] falla" rc_not0
t "[tar-pisa-restaura] toma la foto de las imágenes locales ANTES de docker load" before 'docker images --no-trunc --format' 'docker load'
t "[tar-pisa-restaura] restaura la etiqueta local con el id de la foto" has 'docker tag sha256:antes aulasvirtuales/backend:v0\.0\.2$'
t "[tar-pisa-restaura] no la quita" nolines 'docker rmi aulasvirtuales/backend:v0\.0\.2'
t "[tar-pisa-restaura] el mensaje dice qué referencia se restauró" out_has 'restaur.*aulasvirtuales/backend:v0\.0\.2'
t "[tar-pisa-restaura] el .env no cambia" env_is v0.0.1
scenario tar-pisa-sin-previa
: > "$S/imagen.tar"
EXTRA_ENV=(FAKE_LOADED_REF=aulasvirtuales/backend:v0.0.2 FAKE_ARCH=arm64 FAKE_IMAGES='aulasvirtuales/backend:v0.0.1 sha256:enmarcha')
run deploy.sh v0.0.2 --yes --image "$S/imagen.tar"
t "[tar-pisa-sin-previa] falla" rc_not0
t "[tar-pisa-sin-previa] quita la etiqueta que trajo el tar" has 'docker rmi aulasvirtuales/backend:v0\.0\.2$'
t "[tar-pisa-sin-previa] no restaura ningún id" nolines 'docker tag sha256'
t "[tar-pisa-sin-previa] el mensaje dice qué referencia se quitó" out_has 'quit.*aulasvirtuales/backend:v0\.0\.2'
# El caso de la revisión final: en marcha v0.0.1, se despliega v0.0.2 y el tar trae aulasvirtuales/backend:v0.0.1.
scenario tar-pisa-otra
: > "$S/imagen.tar"
EXTRA_ENV=(FAKE_LOADED_REF=aulasvirtuales/backend:v0.0.1 FAKE_IMAGES="$FOTO")
run deploy.sh v0.0.2 --yes --image "$S/imagen.tar"
t "[tar-pisa-otra] falla (el commit no es el de v0.0.2)" rc_not0
t "[tar-pisa-otra] restaura aulasvirtuales/backend:v0.0.1 a su id previo" has 'docker tag sha256:enmarcha aulasvirtuales/backend:v0\.0\.1$'
t "[tar-pisa-otra] NO borra la versión en marcha" nolines 'docker rmi aulasvirtuales/backend:v0\.0\.1'
t "[tar-pisa-otra] no reetiqueta como v0.0.2" nolines 'docker tag .* aulasvirtuales/backend:v0\.0\.2'
t "[tar-pisa-otra] el mensaje dice qué referencia se restauró" out_has 'restaur.*aulasvirtuales/backend:v0\.0\.1'
t "[tar-pisa-otra] el .env sigue en v0.0.1" env_is v0.0.1
t "[tar-pisa-otra] el árbol vuelve a v0.0.1" head_is v0.0.1
# Un tar sin nombre (docker load dice «Loaded image ID»): si ese id ya existía en local, no se borra.
scenario tar-id-existente
: > "$S/imagen.tar"
EXTRA_ENV=(FAKE_LOADED_REF=sha256:enmarcha FAKE_ARCH=arm64 FAKE_IMAGES="$FOTO")
run deploy.sh v0.0.2 --yes --image "$S/imagen.tar"
t "[tar-id-existente] falla" rc_not0
t "[tar-id-existente] no borra una imagen que ya existía" nolines 'docker rmi'
# La marca OCI heredada de la imagen base no cuenta: sin la marca propia, --image avisa y sigue.
scenario tar-oci-heredada
: > "$S/imagen.tar"
EXTRA_ENV=(FAKE_REVISION= FAKE_OCI_REVISION=deadbeef)
run deploy.sh v0.0.2 --yes --image "$S/imagen.tar"
t "[tar-oci-heredada] despliega con 0" rc_is 0
t "[tar-oci-heredada] avisa de que falta la marca propia" out_has 'no trae la marca cloud\.aulasvirtuales\.revision'
t "[tar-oci-heredada] no lee la marca OCI" nolines 'org\.opencontainers\.image\.revision'

scenario unknown-tag
run deploy.sh v9.9.9 --yes
t "[etiqueta inexistente] falla" rc_not0
t "[etiqueta inexistente] no hay checkout, backup ni docker" nolines 'checkout|^backup|^docker'
t "[etiqueta inexistente] el .env no cambia" env_is v0.0.1
scenario bad-tag
run deploy.sh '../x' --yes
t "[etiqueta con caracteres raros] falla" rc_not0
t "[etiqueta con caracteres raros] no ejecuta nada" empty_log
for bad in 'v0.0 2' 'vñ1'; do
  scenario bad-tag-rara
  run deploy.sh "$bad" --yes
  t "[etiqueta no válida: $bad] falla" rc_not0
  t "[etiqueta no válida: $bad] no ejecuta nada" empty_log
done
# Una referencia refs/v0.0.2 (no una etiqueta) gana a la etiqueta si se resuelve «v0.0.2^{commit}» a secas:
# la comprobación de commit debe usar refs/tags/.
scenario ref-ambigua
"$REAL_GIT" -C "$S/app" update-ref refs/v0.0.2 "$("$REAL_GIT" -C "$ORIGIN" rev-parse v0.0.1)"
run deploy.sh v0.0.2 --yes
t "[ref ambigua] la comprobación de commit usa la etiqueta: despliega con 0" rc_is 0
t "[ref ambigua] APP_VERSION=v0.0.2" env_is v0.0.2
run deploy.sh
t "[sin etiqueta] falla con uso" rc_not0
run deploy.sh v0.0.2 --nada
t "[opción desconocida] falla" rc_not0
scenario flyway-unreadable
EXTRA_ENV=(PG_EXEC=false FLYWAY_VERSION_OVERRIDE=)
run deploy.sh v0.0.2 --yes
t "[Flyway ilegible] no se despliega a ciegas" rc_not0
t "[Flyway ilegible] el .env no cambia" env_is v0.0.1
t "[Flyway ilegible] no hay build ni backup" nolines '^backup|docker (compose .* build|pull)'

scenario redeploy-same "v0.0.2"
printf 'v0.0.1\n' > "$S/env/.previous"
run deploy.sh v0.0.2 --yes
t "[misma versión] .previous no se pisa con la versión actual" file_is "$S/env/.previous" v0.0.1

# Un despliegue abortado ANTES del punto de no retorno no pierde el destino de rollback (.previous).
for ab in backup-fail build-fail pull-fail brk-no env-fail; do
  scenario "prev-$ab" v0.0.1
  printf 'v0.0.0-vieja\n' > "$S/env/.previous"; cp -p "$S/env/.previous" "$S/previous.orig"
  case "$ab" in
    backup-fail) EXTRA_ENV=(FAKE_BACKUP_FAIL=1); run deploy.sh v0.0.2 --yes ;;
    build-fail)  EXTRA_ENV=(FAKE_BUILD_FAIL=1); run deploy.sh v0.0.2 --yes --build ;;
    pull-fail)   EXTRA_ENV=(FAKE_PULL_FAIL=1); run deploy.sh v0.0.2 --yes ;;
    brk-no)      FLYWAY=40; STDIN_TEXT=$'no\n'; run deploy.sh v0.0.3 ;;
    env-fail)    EXTRA_ENV=(FAKE_MV_FAIL=1); run deploy.sh v0.0.2 --yes ;;
  esac
  t "[.previous intacto, aborta en $ab] el despliegue falla" rc_not0
  t "[.previous intacto, aborta en $ab] .previous idéntico byte a byte" cmp "$S/previous.orig" "$S/env/.previous"
  t "[.previous intacto, aborta en $ab] el .env sigue en v0.0.1" env_is v0.0.1
done
# Y al comprometer la versión, .previous pasa a ser la que estaba en marcha.
scenario prev-commit v0.0.1
printf 'v0.0.0-vieja\n' > "$S/env/.previous"
run deploy.sh v0.0.2 --yes
t "[.previous al comprometer] tras activar la versión vale la anterior en marcha" file_is "$S/env/.previous" v0.0.1

# Permisos: el script corre con umask 077 pero el checkout (y su deshacer) deja los archivos como git los crea.
scenario umask-undo v0.0.1
EXTRA_ENV=(FAKE_BACKUP_FAIL=1)
run deploy.sh v0.0.3 --yes
t "[umask, deshacer] el respaldo falla y el árbol vuelve a v0.0.1" head_is v0.0.1
t "[umask, deshacer] el Caddyfile.api restaurado por el deshacer queda 644" mode_is "$S/app/infra/caddy/Caddyfile.api" 644
scenario umask-rb v0.0.3; with_tags
FLYWAY=40
run rollback.sh v0.0.2
t "[umask, rollback] vuelve a v0.0.2" env_is v0.0.2
t "[umask, rollback] el Caddyfile.api reescrito por el checkout queda 644" mode_is "$S/app/infra/caddy/Caddyfile.api" 644

# Primer despliegue: APP_VERSION=latest (la del .env de la transición) no es una etiqueta git.
first_scenario() { scenario "$1" v0.0.1; sed -i.bak 's/^APP_VERSION=.*/APP_VERSION=latest/' "$S/env/.env"; rm -f "$S/env/.env.bak"; }
first_scenario first-ok
run deploy.sh v0.0.2 --yes
t "[primer despliegue] despliega con 0" rc_is 0
t "[primer despliegue] APP_VERSION=v0.0.2" env_is v0.0.2
t "[primer despliegue] NO se escribe .previous=latest" test ! -e "$S/env/.previous"
t "[primer despliegue] avisa de que latest no es una etiqueta" out_has 'latest.*no es una etiqueta'
t "[primer despliegue] el resumen NO manda a rollback.sh latest" out_hasnt 'rollback\.sh latest'
t "[primer despliegue] el resumen da el comando manual con APP_VERSION=latest" out_has 'APP_VERSION=latest docker compose -f .* --env-file .* up -d --no-build --scale app=2'
t "[primer despliegue] el resumen dice que hay que volver a escribir APP_VERSION=latest en el .env" out_has 'vuelve a escribir APP_VERSION=latest en .*/\.env'
t "[primer despliegue] el resumen remite al paso 5 de la transición" out_has '6\.12'
first_scenario first-canary
EXTRA_ENV=(FAKE_READY_FAIL=1)
run deploy.sh v0.0.2 --yes
t "[primer despliegue, canario falla] sale distinto de 0" rc_not0
t "[primer despliegue, canario falla] NO imprime rollback.sh latest" out_hasnt 'rollback\.sh latest'
t "[primer despliegue, canario falla] imprime el comando manual de vuelta atrás" out_has 'APP_VERSION=latest docker compose -f .* --env-file .* up -d --no-build --scale app=2'
t "[primer despliegue, canario falla] pide volver a escribir APP_VERSION=latest en el .env" out_has 'vuelve a escribir APP_VERSION=latest en .*/\.env'
t "[primer despliegue, canario falla] no hay .previous" test ! -e "$S/env/.previous"
t "[primer despliegue, canario falla] el .env se queda en v0.0.2 (sin rollback automático)" env_is v0.0.2
first_scenario first-undo
EXTRA_ENV=(FAKE_BACKUP_FAIL=1)
run deploy.sh v0.0.2 --yes
t "[primer despliegue, respaldo falla] sale distinto de 0" rc_not0
t "[primer despliegue, respaldo falla] no intenta git checkout de latest" nolines 'checkout .*latest'
t "[primer despliegue, respaldo falla] no sugiere git checkout -f latest" out_hasnt 'checkout -f latest'
t "[primer despliegue, respaldo falla] no hay checkout: el árbol no cambia" nolines 'git .*checkout '
t "[primer despliegue, respaldo falla] el .env conserva latest" env_is latest

# rollback.sh con un .previous que no es etiqueta (restos de una versión anterior de deploy.sh).
scenario rb-prev-latest v0.0.2; with_tags
printf 'latest\n' > "$S/env/.previous"; FLYWAY=40
run rollback.sh
t "[rollback, .previous=latest] se niega" rc_not0
t "[rollback, .previous=latest] no manda a git fetch --tags (no es un problema de red)" out_hasnt 'git fetch'
t "[rollback, .previous=latest] explica que no es una etiqueta" out_has 'latest.*no es una etiqueta'
t "[rollback, .previous=latest] imprime el comando manual" out_has 'APP_VERSION=latest docker compose -f .* --env-file .* up -d --no-build --scale app=2'
t "[rollback, .previous=latest] sin checkout ni docker" nolines 'checkout|^docker'
t "[rollback, .previous=latest] el .env no cambia" env_is v0.0.2

# Migraciones en subdirectorios: deploy.sh las rechaza antes de tocar nada.
scenario nested
run deploy.sh v0.0.5 --yes
t "[subdirectorio] deploy.sh v0.0.5 se niega" rc_not0
t "[subdirectorio] el mensaje nombra sub/V50__anidada.sql" out_has 'sub/V50__anidada\.sql'
t "[subdirectorio] sin checkout, backup, build ni up" nolines 'checkout|^backup|^docker'
t "[subdirectorio] el .env no cambia" env_is v0.0.1
t "[subdirectorio] HEAD sigue en v0.0.1" head_is v0.0.1

# Versión no entera sin cabecera: deploy.sh --yes NO la deja pasar sin confirmación.
scenario nonint-deploy
printf 'ALTER TABLE a DROP COLUMN z;\n' > "$S/nonint.sql"
"$REAL_GIT" -C "$S/app" fetch -q "$ORIGIN" refs/tags/v0.0.2:refs/tags/v0.0.2
FLYWAY=40; STDIN_TEXT=""
# Se crea localmente una etiqueta v0.0.2-nonint con V41_1 sin cabecera sobre v0.0.2.
( cd "$S/app" && "$REAL_GIT" checkout -q --detach v0.0.2 \
  && cp "$S/nonint.sql" "$MIG/V41_1__x.sql" \
  && "$REAL_GIT" add -A && "$REAL_GIT" -c user.name=t -c user.email=t@t -c commit.gpgsign=false commit -q -m nonint \
  && "$REAL_GIT" tag v0.0.2-nonint && "$REAL_GIT" checkout -q --detach v0.0.1 )
run deploy.sh v0.0.2-nonint --yes
t "[V41_1 sin cabecera] --yes no lo deja pasar: aborta pidiendo confirmación" rc_not0
t "[V41_1 sin cabecera] lo lista" out_has 'V41_1__x\.sql'
t "[V41_1 sin cabecera] no hay build" nolines 'docker (compose .* build|pull)'

# === 7. el bloqueo ================================================================================================================
scenario lock
mkdir "$S/lock"
run deploy.sh v0.0.2 --yes
t "[bloqueo] deploy.sh con el bloqueo tomado se niega" rc_not0
t "[bloqueo] el mensaje lo explica" out_has -i 'bloqueo|en curso'
t "[bloqueo] no ejecuta nada" empty_log
t "[bloqueo] el bloqueo ajeno sigue ahí" test -d "$S/lock"
scenario lock-rb "v0.0.2"
mkdir "$S/lock"; printf 'v0.0.1\n' > "$S/env/.previous"; FLYWAY=40
run rollback.sh
t "[bloqueo] rollback.sh con el bloqueo tomado se niega" rc_not0
t "[bloqueo] rollback.sh no ejecuta nada" empty_log

# Segundo proceso concurrente de verdad: un `docker up` lento mantiene el primer despliegue dentro.
scenario concurrent
(
  env -u IMAGE_REGISTRY_REPO LC_ALL="$TEST_LOCALE" REAL_GIT="$REAL_GIT" APP_DIR="$S/app" ENV_DIR="$S/env" LOCK_DIR="$S/lock" BACKUP_SH="$FAKE/backup.sh" BACKUP_DIR="$S/backups" \
    BACKUP_ENV_FILE="$S/no-existe" CALLS_LOG="$S/calls.log" FLYWAY_VERSION_OVERRIDE=39 FAKE_UP_SLEEP=3 \
    WAIT_TIMEOUT=10 WAIT_INTERVAL=1 PATH="$FAKE:$PATH" bash "$BIN/deploy.sh" v0.0.2 --yes >"$S/first.out" 2>&1
) &
FIRST_PID=$!
for _ in $(seq 1 100); do [ -d "$S/lock" ] && break; sleep 0.1; done
t "[concurrente] el primer despliegue tiene el bloqueo" test -d "$S/lock"
run deploy.sh v0.0.2 --yes
t "[concurrente] el segundo despliegue se niega mientras el primero corre" rc_not0
t "[concurrente] el mensaje del segundo habla del bloqueo" out_has -i 'bloqueo|en curso'
wait "$FIRST_PID" && first_rc=0 || first_rc=$?
t "[concurrente] el primero termina bien" [ "$first_rc" = 0 ]
t "[concurrente] y libera el bloqueo" test ! -e "$S/lock"

# === 8. rollback.sh ==================================================================================================================
# 8.1 La versión actual aplicó una breaking (V41) y el destino llega hasta V40: se niega.
scenario rb-breaking "v0.0.3"; with_tags
printf 'v0.0.2\n' > "$S/env/.previous"; FLYWAY=41
: > "$S/backups/20260102T030405Z-pre-deploy-v0.0.3.dump.age"
: > "$S/backups/20251231T000000Z-pre-deploy-v0.0.2.dump.age"
run rollback.sh
t "[rollback breaking] se niega (sale distinto de 0)" rc_not0
t "[rollback breaking] nombra V41__rompe.sql" out_has 'V41__rompe\.sql'
t "[rollback breaking] imprime el comando restore.sh" out_has 'restore\.sh'
t "[rollback breaking] usa el dump pre-deploy-v0.0.3" out_has '20260102T030405Z-pre-deploy-v0\.0\.3\.dump\.age'
t "[rollback breaking] no menciona el dump de otra versión" out_hasnt 'pre-deploy-v0\.0\.2\.dump\.age'
t "[rollback breaking] no hay checkout" nolines 'checkout'
t "[rollback breaking] no hay up" nolines 'docker compose .* up '
t "[rollback breaking] el .env no cambia" env_is v0.0.3

# 8.2 Migración sin cabecera encima del destino: se niega también.
scenario rb-headerless "v0.0.4"; with_tags
FLYWAY=42
run rollback.sh v0.0.3
t "[rollback sin cabecera] V42 sin cabecera cuenta como breaking: se niega" rc_not0
t "[rollback sin cabecera] nombra V42__sin_cabecera.sql" out_has 'V42__sin_cabecera\.sql'
t "[rollback sin cabecera] sin checkout ni up" nolines 'checkout|docker compose .* up '

# 8.3 Solo hay aditivas por encima del destino: se hace.
scenario rb-additive "v0.0.2"; with_tags
FLYWAY=40
run rollback.sh v0.0.1
t "[rollback aditivo] sale con 0" rc_is 0
t "[rollback aditivo] checkout -f v0.0.1" has 'git .*checkout -f v0\.0\.1'
t "[rollback aditivo] APP_VERSION=v0.0.1 en el .env" env_is v0.0.1
t "[rollback aditivo] HEAD en v0.0.1" head_is v0.0.1
t "[rollback aditivo] up -d con --no-build y las réplicas" has 'docker compose .* up -d --no-build --scale app=2$'
t "[rollback aditivo] el up ve APP_VERSION=v0.0.1" has '^#state up: env=v0\.0\.1 proc=v0\.0\.1$'
t "[rollback aditivo] no reconstruye" nolines 'docker compose .* build'
t "[rollback aditivo] no hace respaldo" nolines '^backup'
t "[rollback aditivo] .previous pasa a ser la versión que se dejó" file_is "$S/env/.previous" v0.0.2
t "[rollback aditivo] comprueba que la imagen local existe" has 'docker image inspect aulasvirtuales/backend:v0\.0\.1'
t "[rollback aditivo] espera healthy" has 'docker inspect'
t "[rollback aditivo] el bloqueo se libera" test ! -e "$S/lock"

# 8.4 Sin argumento usa .previous; la breaking de la versión actual no llegó a aplicarse en la base.
scenario rb-notapplied "v0.0.3"; with_tags
printf 'v0.0.2\n' > "$S/env/.previous"; FLYWAY=40
run rollback.sh
t "[rollback con .previous] V41 no está aplicada (Flyway=40): se permite" rc_is 0
t "[rollback con .previous] vuelve a v0.0.2" env_is v0.0.2

# 8.5 Errores.
scenario rb-noprev "v0.0.2"; with_tags
run rollback.sh
t "[rollback sin destino] sin argumento ni .previous falla" rc_not0
t "[rollback sin destino] no ejecuta nada" nolines 'checkout|docker compose'
# Imagen local ausente: se descarga del registro (antes del checkout) y se comprueba.
scenario rb-descarga "v0.0.2"; with_tags
EXTRA_ENV=(FAKE_IMAGE_MISSING=1); FLYWAY=40
run rollback.sh v0.0.1
t "[rb-descarga] sale con 0" rc_is 0
t "[rb-descarga] descarga antes del checkout" before "docker pull $REG:v0\\.0\\.1" 'git .*checkout .*v0\.0\.1'
t "[rb-descarga] reetiqueta con el nombre local" has "docker tag $REG:v0\\.0\\.1 aulasvirtuales/backend:v0\\.0\\.1$"
t "[rb-descarga] APP_VERSION=v0.0.1" env_is v0.0.1
scenario rb-descarga-falla "v0.0.2"; with_tags
EXTRA_ENV=(FAKE_IMAGE_MISSING=1 FAKE_PULL_FAIL=1); FLYWAY=40
run rollback.sh v0.0.1
t "[rb-descarga-falla] se niega" rc_not0
t "[rb-descarga-falla] el .env no cambia" env_is v0.0.2
t "[rb-descarga-falla] el árbol sigue en v0.0.2" head_is v0.0.2
t "[rb-descarga-falla] no hay up" nolines 'docker compose .* up '
t "[rb-descarga-falla] ofrece --build" out_has -- '--build'
scenario rb-descarga-commit "v0.0.2"; with_tags
EXTRA_ENV=(FAKE_IMAGE_MISSING=1 FAKE_REVISION=deadbeef); FLYWAY=40
run rollback.sh v0.0.1
t "[rb-descarga-commit] descargada pero no pasa la comprobación: se niega" rc_not0
t "[rb-descarga-commit] sí descargó" has "docker pull $REG:v0\\.0\\.1"
t "[rb-descarga-commit] el mensaje no dice solo que no se pudo descargar" out_has 'no se pudo descargar o no pasó la comprobación'
t "[rb-descarga-commit] el .env no cambia" env_is v0.0.2
t "[rb-descarga-commit] el árbol sigue en v0.0.2" head_is v0.0.2
t "[rb-descarga-commit] no reetiqueta" nolines 'docker tag'
scenario rb-registro-mal "v0.0.2"; with_tags
set_registry 'ghcr.io/Test/Backend'
EXTRA_ENV=(FAKE_IMAGE_MISSING=1); FLYWAY=40
run rollback.sh v0.0.1
t "[rb-registro-mal] se niega" rc_not0
t "[rb-registro-mal] nombra IMAGE_REGISTRY_REPO" out_has 'IMAGE_REGISTRY_REPO'
t "[rb-registro-mal] no descarga" nolines 'docker pull'
t "[rb-registro-mal] antes del checkout" nolines 'checkout'
t "[rb-registro-mal] el .env no cambia" env_is v0.0.2
scenario rb-sin-registro "v0.0.2"; with_tags
set_registry
EXTRA_ENV=(FAKE_IMAGE_MISSING=1); FLYWAY=40
run rollback.sh v0.0.1
t "[rb-sin-registro] se niega" rc_not0
t "[rb-sin-registro] no descarga" nolines 'docker pull'
t "[rb-sin-registro] dice que no existe la imagen local" out_has 'no existe la imagen local'
t "[rb-sin-registro] ofrece --build" out_has -- '--build'
t "[rb-sin-registro] sugiere deploy.sh con --build" out_has 'deploy\.sh .*--build'
t "[rb-sin-registro] antes del checkout" nolines 'checkout'
t "[rb-sin-registro] el .env no cambia" env_is v0.0.2
# Imagen local presente: se comprueba (arquitectura siempre; commit solo si trae la marca).
scenario rb-local-arquitectura "v0.0.2"; with_tags
EXTRA_ENV=(FAKE_ARCH=arm64); FLYWAY=40
run rollback.sh v0.0.1
t "[rb-local-arquitectura] se niega" rc_not0
t "[rb-local-arquitectura] explica la arquitectura" out_has 'arquitectura'
t "[rb-local-arquitectura] el .env no cambia" env_is v0.0.2
t "[rb-local-arquitectura] el árbol sigue en v0.0.2" head_is v0.0.2
t "[rb-local-arquitectura] no descarga" nolines 'docker pull'
scenario rb-local-sin-marca "v0.0.2"; with_tags
EXTRA_ENV=(FAKE_REVISION=); FLYWAY=40
run rollback.sh v0.0.1
t "[rb-local-sin-marca] vuelve con 0 (avisa)" rc_is 0
t "[rb-local-sin-marca] no descarga" nolines 'docker pull'
t "[rb-local-sin-marca] APP_VERSION=v0.0.1" env_is v0.0.1
# La imagen base puede traer su propia org.opencontainers.image.revision: no cuenta como marca del proyecto.
scenario rb-local-oci-heredada "v0.0.2"; with_tags
EXTRA_ENV=(FAKE_REVISION= FAKE_OCI_REVISION=deadbeef); FLYWAY=40
run rollback.sh v0.0.1
t "[rb-local-oci-heredada] vuelve con 0 (la marca OCI heredada no cuenta)" rc_is 0
t "[rb-local-oci-heredada] avisa de que falta la marca propia" out_has 'no trae la marca cloud\.aulasvirtuales\.revision'
t "[rb-local-oci-heredada] APP_VERSION=v0.0.1" env_is v0.0.1
scenario rb-local-commit "v0.0.2"; with_tags
EXTRA_ENV=(FAKE_REVISION=deadbeef); FLYWAY=40
run rollback.sh v0.0.1
t "[rb-local-commit] se niega" rc_not0
t "[rb-local-commit] explica el commit" out_has 'commit'
t "[rb-local-commit] el .env no cambia" env_is v0.0.2
t "[rb-local-commit] el árbol sigue en v0.0.2" head_is v0.0.2
scenario rb-unknown "v0.0.2"; with_tags
FLYWAY=40
run rollback.sh v9.9.9
t "[rollback etiqueta inexistente] falla" rc_not0
t "[rollback etiqueta inexistente] sin checkout" nolines 'checkout'
t "[rollback etiqueta inexistente] da la orden literal git -C <clon> fetch --tags" out_has "git -C $S/app fetch --tags"
scenario rb-nested "v0.0.5"; with_tags
FLYWAY=50
run rollback.sh v0.0.4
t "[rollback, migración anidada en la versión actual] se niega" rc_not0
t "[rollback, migración anidada en la versión actual] explica los subdirectorios" out_has 'subdirectorios'
t "[rollback, migración anidada en la versión actual] sin checkout ni up" nolines 'checkout|docker compose .* up '
scenario rb-same "v0.0.2"; with_tags
FLYWAY=40
run rollback.sh v0.0.2
t "[rollback a la misma versión] falla" rc_not0
scenario rb-flyway-unknown-brk "v0.0.3"; with_tags
EXTRA_ENV=(PG_EXEC=false FLYWAY_VERSION_OVERRIDE=)
run rollback.sh v0.0.2
t "[rollback, Flyway ilegible, hay breaking en el árbol] se niega por prudencia" rc_not0
scenario rb-flyway-unknown-add "v0.0.2"; with_tags
EXTRA_ENV=(PG_EXEC=false FLYWAY_VERSION_OVERRIDE=)
run rollback.sh v0.0.1
t "[rollback, Flyway ilegible, solo aditivas] procede" rc_is 0

# === 9. validadores, directamente y con el locale UTF-8 de los escenarios ======================================================
( export LC_ALL="$TEST_LOCALE"
  # shellcheck source=../lib/common.sh
  source "$BIN/lib/common.sh"
  t "[valid_tag, UTF-8] rechaza vñ1" eval '! valid_tag vñ1'
  t "[valid_tag, UTF-8] acepta v0.0.2" valid_tag v0.0.2
  t "[valid_registry_repo, UTF-8] rechaza ghcr.io/tést/x" eval '! valid_registry_repo ghcr.io/tést/x'
  t "[valid_registry_repo, UTF-8] rechaza ghcr.io/Test/Backend" eval '! valid_registry_repo ghcr.io/Test/Backend'
  t "[valid_registry_repo, UTF-8] acepta ghcr.io/test/backend" valid_registry_repo ghcr.io/test/backend
  echo "$PASS $FAILS" > "$TMP/counts"
)
read -r PASS FAILS < "$TMP/counts"

# === 10. sintaxis ============================================================================================================================
for f in deploy.sh rollback.sh release.sh lib/deploy-lib.sh lib/migrations.sh; do
  t "bash -n $f" bash -n "$BIN/$f"
done

echo
echo "Resultado (deploy_test): $PASS PASS, $FAILS FAIL"
[ "$FAILS" = 0 ]
