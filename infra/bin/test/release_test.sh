#!/usr/bin/env bash
# Pruebas de release.sh. No necesitan Docker ni red:
#   bash infra/bin/test/release_test.sh        (requiere bash y git)
#
# Se construye en un directorio temporal un repositorio git de verdad (el «origen») con un
# backend/Dockerfile, la etiqueta ligera v1.0.0 y la etiqueta ANOTADA v1.1.0 sobre un commit
# posterior. Cada escenario clona ese origen (con etiquetas) en REPO_DIR y ejecuta release.sh
# con un `docker` y un `git` (que delega en el real y deja huella) falsos que anotan cada
# llamada en $CALLS_LOG, en orden.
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

# --- el origen: un repositorio con Dockerfile y dos etiquetas ----------------------------------
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_SYSTEM=/dev/null
ORIGIN="$TMP/origin"
g() { "$REAL_GIT" -C "$ORIGIN" -c user.name=t -c user.email=t@t -c commit.gpgsign=false "$@"; }
"$REAL_GIT" init -q "$ORIGIN"
mkdir -p "$ORIGIN/backend"
printf 'FROM scratch\n' > "$ORIGIN/backend/Dockerfile"
g add -A; g commit -q -m uno; g tag v1.0.0
printf 'FROM scratch\nLABEL x=2\n' > "$ORIGIN/backend/Dockerfile"
g add -A; g commit -q -m dos; g tag -a v1.1.0 -m "versión 1.1.0"
SHA100="$(g rev-parse 'v1.0.0^{commit}')"
SHA110="$(g rev-parse 'v1.1.0^{commit}')"
OBJ110="$(g rev-parse v1.1.0)"          # el objeto de la etiqueta anotada: NO es el commit

# --- los falsos ------------------------------------------------------------------------------
FAKE="$TMP/fake"; mkdir -p "$FAKE"
cat > "$FAKE/docker" <<'STUB'
#!/usr/bin/env bash
echo "docker $*" >> "$CALLS_LOG"
case "${1:-}" in
  manifest) [ -z "${FAKE_MANIFEST_MISSING:-}" ] || exit 1 ;;
  buildx)
    if [ "${2:-}" = build ]; then
      [ -z "${FAKE_BUILD_SLEEP:-}" ] || sleep "$FAKE_BUILD_SLEEP"
      [ -z "${FAKE_BUILD_FAIL:-}" ] || exit 1
    fi ;;
  image)
    case "$*" in *Architecture*) echo "${FAKE_ARCH:-amd64}" ;; esac ;;
  push)
    [ -z "${FAKE_PUSH_FAIL:-}" ] || { echo "denied: requested access to the resource is denied" >&2; exit 1; }
    echo "v1: digest: sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef size: 1234" ;;
esac
exit 0
STUB
cat > "$FAKE/git" <<STUB
#!/usr/bin/env bash
echo "git \$*" >> "\$CALLS_LOG"
exec "$REAL_GIT" "\$@"
STUB
chmod +x "$FAKE"/*

# --- escenarios ----------------------------------------------------------------------------------
S=""; LAST_OUT=""; LAST_RC=0; EXTRA_ENV=()

# scenario <nombre>: REPO_DIR es un clon del origen, con etiquetas; el registro de prueba ya viene puesto.
scenario() {
  S="$TMP/s-$1"; rm -rf "$S"; mkdir -p "$S/tmp"
  "$REAL_GIT" clone -q "$ORIGIN" "$S/repo"
  : > "$S/calls.log"
  EXTRA_ENV=(IMAGE_REGISTRY_REPO=ghcr.io/test/backend)
}

# run <argumentos de release.sh>: deja LAST_OUT (stdout+stderr) y LAST_RC.
run() {
  LAST_RC=0
  LAST_OUT="$(env -u IMAGE_REGISTRY_REPO LC_ALL="$TEST_LOCALE" \
    REPO_DIR="$S/repo" CALLS_LOG="$S/calls.log" TMPDIR="$S/tmp" PATH="$FAKE:$PATH" \
    ${EXTRA_ENV[@]+"${EXTRA_ENV[@]}"} \
    bash "$BIN/release.sh" "$@" 2>&1)" || LAST_RC=$?
}

has() { grep -qE -- "$1" "$S/calls.log"; }
nolines() { ! grep -qE -- "$1" "$S/calls.log"; }
line_of() { grep -nE -- "$1" "$S/calls.log" | head -n 1 | cut -d: -f1; }
before() { # before <patrón a> <patrón b>: ambas existen y a aparece antes que b
  local a b; a="$(line_of "$1")"; b="$(line_of "$2")"
  [ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ]
}
out_has() { printf '%s' "$LAST_OUT" | grep -qE -- "$1"; }
out_hasnt() { ! printf '%s' "$LAST_OUT" | grep -qE -- "$1"; }
rc_is() { [ "$LAST_RC" = "$1" ]; }
rc_not0() { [ "$LAST_RC" != 0 ]; }
empty_log() { [ ! -s "$S/calls.log" ]; }
one_worktree() { [ "$("$REAL_GIT" -C "$S/repo" worktree list | wc -l | tr -d ' ')" = 1 ]; }
no_temps() { [ -z "$(find "$S/tmp" -mindepth 1 | head -n 1)" ]; }

# === 1. publicación correcta ===========================================================================
scenario ok
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1)
run v1.0.0
t "[ok] sale con 0" rc_is 0
t "[ok] comprueba el registro ANTES de compilar" before 'docker manifest inspect ghcr\.io/test/backend:v1\.0\.0$' 'docker buildx build'
t "[ok] comprueba docker buildx antes de compilar" before 'docker buildx version' 'docker buildx build'
t "[ok] compila para --platform linux/amd64" has 'docker buildx build .*--platform linux/amd64 '
t "[ok] sin procedencia (--provenance=false)" has 'docker buildx build .*--provenance=false'
t "[ok] sin SBOM (--sbom=false)" has 'docker buildx build .*--sbom=false'
t "[ok] marca revision = commit de la etiqueta" has "docker buildx build .*--label org\\.opencontainers\\.image\\.revision=$SHA100( |\$)"
t "[ok] marca propia cloud.aulasvirtuales.revision = commit de la etiqueta (la que comprueba el servidor)" has "docker buildx build .*--label cloud\\.aulasvirtuales\\.revision=$SHA100( |\$)"
t "[ok] marca version = etiqueta" has 'docker buildx build .*--label org\.opencontainers\.image\.version=v1\.0\.0( |$)'
t "[ok] -t registro:etiqueta" has 'docker buildx build .*-t ghcr\.io/test/backend:v1\.0\.0 '
t "[ok] --load (la imagen se comprueba antes de subirla)" has 'docker buildx build .*--load'
t "[ok] el contexto es backend/ de la copia desechable" has 'docker buildx build .* [^ ]+/backend$'
t "[ok] sin marca source (el origen es una ruta local)" nolines 'image\.source'
t "[ok] comprueba la arquitectura ANTES de subir" before 'docker image inspect .*Architecture' 'docker push'
t "[ok] compila ANTES de comprobar la arquitectura" before 'docker buildx build' 'docker image inspect .*Architecture'
t "[ok] sube registro:etiqueta" has 'docker push ghcr\.io/test/backend:v1\.0\.0$'
t "[ok] trae las etiquetas del origen antes de compilar" before 'git .*fetch .*--tags origin' 'docker buildx build'
t "[ok] la copia desechable se crea de la etiqueta (refs/tags/)" has 'git .*worktree add .*--detach .* refs/tags/v1\.0\.0\^\{commit\}$'
t "[ok] no queda ningún árbol de trabajo extra" one_worktree
t "[ok] no quedan temporales" no_temps
t "[ok] imprime el digest" out_has 'sha256:0123456789abcdef'
t "[ok] nombra el comando del servidor" out_has 'deploy\.sh v1\.0\.0'
t "[ok] nunca hace docker login" nolines 'docker login'

# === 2. etiqueta anotada: la marca es el commit, no el objeto de la etiqueta =========================
scenario anotada
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1)
run v1.1.0
t "[anotada] sale con 0" rc_is 0
t "[anotada] la marca revision es el commit" has "--label org\\.opencontainers\\.image\\.revision=$SHA110( |\$)"
t "[anotada] la marca propia es el commit" has "--label cloud\\.aulasvirtuales\\.revision=$SHA110( |\$)"
t "[anotada] no es el objeto de la etiqueta" nolines "$OBJ110"

# Una referencia refs/v1.0.0 (no una etiqueta) gana a la etiqueta si se resuelve «v1.0.0^{commit}» a secas.
scenario ref-ambigua
"$REAL_GIT" -C "$S/repo" update-ref refs/v1.0.0 "$SHA110"
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1)
run v1.0.0
t "[ref ambigua] publica la etiqueta (sale con 0)" rc_is 0
t "[ref ambigua] la marca es el commit de refs/tags/v1.0.0" has "--label cloud\\.aulasvirtuales\\.revision=$SHA100( |\$)"
t "[ref ambigua] nunca usa el commit de refs/v1.0.0" nolines "revision=$SHA110"

# === 3. la etiqueta no es la misma en origen ===============================================================
scenario distinta
"$REAL_GIT" -C "$S/repo" tag -f v1.0.0 "$SHA110" >/dev/null
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1)
run v1.0.0
t "[distinta en origen] se niega" rc_not0
t "[distinta en origen] dice que no coincide" out_has 'no coincide'
t "[distinta en origen] da el remedio (tag -d)" out_has 'tag -d v1\.0\.0'
t "[distinta en origen] no compila" nolines 'buildx build'
t "[distinta en origen] no sube" nolines 'docker push'
t "[distinta en origen] no deja árboles ni temporales" one_worktree
scenario solo-local
"$REAL_GIT" -C "$S/repo" tag v9.9.9
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1)
run v9.9.9
t "[solo local] se niega" rc_not0
t "[solo local] dice que no existe en origin" out_has 'no existe en origin'
t "[solo local] no compila" nolines 'buildx build'
t "[solo local] no sube" nolines 'docker push'
scenario ajena
"$REAL_GIT" -C "$S/repo" tag -f v1.1.0 "$SHA100" >/dev/null
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1)
run v1.0.0
t "[etiqueta ajena distinta] publica igualmente (sale con 0)" rc_is 0
t "[etiqueta ajena distinta] sube" has 'docker push ghcr\.io/test/backend:v1\.0\.0$'
t "[etiqueta ajena distinta] avisa del fetch" out_has 'aviso: git fetch'
scenario remoto-inalcanzable
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1 RELEASE_REMOTE=no-existe)
run v1.0.0
t "[remoto inalcanzable] se niega" rc_not0
t "[remoto inalcanzable] dice que no se pudo consultar" out_has 'no se pudo consultar no-existe'
t "[remoto inalcanzable] no compila" nolines 'buildx build'
t "[remoto inalcanzable] no consulta el registro ni sube" nolines 'docker (manifest|push)'
scenario inexistente
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1)
run v7.7.7
t "[inexistente] se niega" rc_not0
t "[inexistente] no compila" nolines 'buildx build'

# === 4. ya publicada =====================================================================================
scenario publicada
run v1.0.0
t "[ya publicada] se niega" rc_not0
t "[ya publicada] no compila" nolines 'buildx build'
t "[ya publicada] no sube" nolines 'docker push'
t "[ya publicada] sugiere --force" out_has -- '--force'
scenario publicada-force
run v1.0.0 --force
t "[ya publicada con --force] sale con 0" rc_is 0
t "[ya publicada con --force] sube" has 'docker push ghcr\.io/test/backend:v1\.0\.0$'
scenario force-antes
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1)
run --force v1.0.0
t "[--force antes de la etiqueta] sale con 0" rc_is 0

# === 5. fallos de compilación, de arquitectura y de subida =================================================
scenario arquitectura
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1 FAKE_ARCH=arm64)
run v1.0.0
t "[arquitectura] se niega" rc_not0
t "[arquitectura] explica la arquitectura" out_has 'arquitectura'
t "[arquitectura] no sube" nolines 'docker push'
t "[arquitectura] un solo árbol de trabajo" one_worktree
t "[arquitectura] sin temporales" no_temps
scenario compila-falla
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1 FAKE_BUILD_FAIL=1)
run v1.0.0
t "[compilación falla] se niega" rc_not0
t "[compilación falla] no sube" nolines 'docker push'
t "[compilación falla] un solo árbol de trabajo" one_worktree
t "[compilación falla] sin temporales" no_temps
scenario sube-falla
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1 FAKE_PUSH_FAIL=1)
run v1.0.0
t "[subida falla] se niega" rc_not0
t "[subida falla] nombra docker login ghcr.io" out_has 'docker login ghcr\.io'
t "[subida falla] no dice cómo desplegar" out_hasnt 'deploy\.sh v1\.0\.0'
t "[subida falla] un solo árbol de trabajo" one_worktree

# === 6. interrupción: la copia desechable se borra y el código de salida no se pierde ====================
scenario interrumpida
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1 FAKE_BUILD_SLEEP=2)
env -u IMAGE_REGISTRY_REPO LC_ALL="$TEST_LOCALE" REPO_DIR="$S/repo" CALLS_LOG="$S/calls.log" TMPDIR="$S/tmp" PATH="$FAKE:$PATH" \
  "${EXTRA_ENV[@]}" bash "$BIN/release.sh" v1.0.0 >"$S/out.txt" 2>&1 &
RPID=$!
i=0; while ! grep -q 'buildx build' "$S/calls.log" && [ "$i" -lt 100 ]; do sleep 0.1; i=$((i + 1)); done
kill -TERM "$RPID" 2>/dev/null || true
LAST_RC=0; wait "$RPID" || LAST_RC=$?
t "[interrumpida] sale con 143 (no enmascara la señal)" rc_is 143
t "[interrumpida] no sube" nolines 'docker push'
t "[interrumpida] un solo árbol de trabajo" one_worktree
t "[interrumpida] sin temporales" no_temps

# === 7. validaciones previas: no se ejecuta nada ===========================================================
scenario sin-registro
EXTRA_ENV=()
run v1.0.0
t "[sin registro] se niega" rc_not0
t "[sin registro] nombra IMAGE_REGISTRY_REPO" out_has 'IMAGE_REGISTRY_REPO'
t "[sin registro] no ejecuta nada" empty_log
scenario registro-mal
EXTRA_ENV=(IMAGE_REGISTRY_REPO=ghcr.io/Test/Backend)
run v1.0.0
t "[registro con mayúsculas] se niega" rc_not0
t "[registro con mayúsculas] no ejecuta nada" empty_log
: > "$S/calls.log"
EXTRA_ENV=(IMAGE_REGISTRY_REPO=ghcr.io/test/backend:v1)
run v1.0.0
t "[registro con etiqueta] se niega" rc_not0
t "[registro con etiqueta] no ejecuta nada" empty_log
for bad in 'ghcr.io/test/backend/' 'ghcr.io/test/back end' 'ghcr.io/tést/x' '-x/y' '/x/y' '.x/y' 'ghcr.io//x'; do
  : > "$S/calls.log"
  EXTRA_ENV=(IMAGE_REGISTRY_REPO="$bad")
  run v1.0.0
  t "[registro mal escrito: $bad] se niega" rc_not0
  t "[registro mal escrito: $bad] no ejecuta nada" empty_log
done
scenario tag-mala
run '../x'
t "[etiqueta inválida] se niega" rc_not0
t "[etiqueta inválida] no ejecuta nada" empty_log
for bad in 'v1 0' 'vñ1'; do
  scenario tag-rara
  run "$bad"
  t "[etiqueta no válida: $bad] se niega" rc_not0
  t "[etiqueta no válida: $bad] no ejecuta nada" empty_log
done
scenario tag-mala2
run
t "[sin etiqueta] se niega" rc_not0
t "[sin etiqueta] no ejecuta nada" empty_log
run v1.0.0 --nada
t "[opción desconocida] se niega" rc_not0
t "[opción desconocida] no ejecuta nada" empty_log
run v1.0.0 v1.1.0
t "[dos etiquetas] se niega" rc_not0
t "[dos etiquetas] no ejecuta nada" empty_log

# === 8. --dry-run ==========================================================================================
scenario dry
run v1.0.0 --dry-run
t "[dry-run] sale con 0" rc_is 0
t "[dry-run] no ejecuta nada (ni git fetch ni docker)" empty_log
t "[dry-run] imprime docker push" out_has 'docker push ghcr\.io/test/backend:v1\.0\.0'
t "[dry-run] imprime la compilación" out_has 'buildx build'
t "[dry-run] imprime la marca propia de commit" out_has 'cloud\.aulasvirtuales\.revision=<commit>'
t "[dry-run] no crea árboles ni temporales" no_temps
# Desde otro directorio y por ruta relativa: REPO_DIR por defecto es la raíz git del propio script.
LAST_RC=0
LAST_OUT="$(cd "$BIN/.." && env -u IMAGE_REGISTRY_REPO -u REPO_DIR LC_ALL="$TEST_LOCALE" CALLS_LOG="$S/calls.log" PATH="$FAKE:$PATH" \
  IMAGE_REGISTRY_REPO=ghcr.io/test/backend bash bin/release.sh v1.0.0 --dry-run 2>&1)" || LAST_RC=$?
# Si git falla aquí, que fallen las aserciones (no que set -e corte la suite sin resumen).
EXPECT_ROOT="$("$REAL_GIT" -C "$BIN" rev-parse --show-toplevel 2>/dev/null)" || EXPECT_ROOT=""
t "[dry-run, ruta relativa] sale con 0" rc_is 0
t "[dry-run, ruta relativa] se pudo calcular la raíz esperada" test -n "$EXPECT_ROOT"
t "[dry-run, ruta relativa] REPO_DIR es la raíz del repositorio del script" out_has "${EXPECT_ROOT:-(sin raíz esperada)}"

# === 9. marca source y credenciales ========================================================================
# El remoto «es» GitHub (con credenciales dentro de la URL) y git lo redirige al origen local con insteadOf.
scenario github
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1)
"$REAL_GIT" -C "$S/repo" config remote.origin.url 'https://u:secreto@github.com/c/r.git'
"$REAL_GIT" -C "$S/repo" config "url.$ORIGIN.insteadOf" 'https://u:secreto@github.com/c/r.git'
run v1.0.0
t "[github] sale con 0" rc_is 0
t "[github] lleva la marca source sin credenciales" has 'image\.source=https://github\.com/c/r( |$)'
t "[github] la salida no contiene la clave" out_hasnt 'secreto'
t "[github] el registro de llamadas no contiene la clave" nolines 'secreto'
scenario github-falla
EXTRA_ENV+=(FAKE_MANIFEST_MISSING=1)
"$REAL_GIT" -C "$S/repo" config remote.origin.url 'https://u:secreto@github.invalid/c/r.git'
run v1.0.0
t "[github, remoto inalcanzable] se niega" rc_not0
t "[github, remoto inalcanzable] no filtra la clave" out_hasnt 'secreto'

# === 10. repo_https_url ====================================================================================
( # shellcheck source=../release.sh
  source "$BIN/release.sh"
  check() { [ "$(repo_https_url "$1")" = "$2" ]; }
  nokey() { ! repo_https_url "$1" | grep -q secreto; }
  t "[repo_https_url] scp de GitHub" check 'git@github.com:c/r.git' 'https://github.com/c/r'
  t "[repo_https_url] ssh://" check 'ssh://git@github.com/c/r' 'https://github.com/c/r'
  t "[repo_https_url] ssh:// con .git" check 'ssh://git@github.com/c/r.git' 'https://github.com/c/r'
  t "[repo_https_url] https con .git" check 'https://github.com/c/r.git' 'https://github.com/c/r'
  t "[repo_https_url] https sin .git" check 'https://github.com/c/r' 'https://github.com/c/r'
  t "[repo_https_url] https con credenciales" check 'https://u:secreto@github.com/c/r.git' 'https://github.com/c/r'
  t "[repo_https_url] la salida no contiene la clave" nokey 'https://u:secreto@github.com/c/r.git'
  t "[repo_https_url] ruta local: vacío" check '/ruta/local' ''
  t "[repo_https_url] otro anfitrión: vacío" check 'https://gitlab.com/c/r.git' ''
  t "[repo_https_url] sin cuenta: vacío" check 'https://github.com/r.git' ''
  # scrub: quita usuario y clave de las URL que git escribe en sus errores.
  scrubbed() { [ "$(printf '%s\n' "$1" | scrub)" = "$2" ]; }
  t "[scrub] quita usuario y clave de la URL" scrubbed 'fatal: https://u:secreto@host/x no responde' 'fatal: https://host/x no responde'
  # Validadores, directamente y con el locale UTF-8 de los escenarios.
  export LC_ALL="$TEST_LOCALE"
  t "[valid_tag, UTF-8] rechaza vñ1" eval '! valid_tag vñ1'
  t "[valid_tag, UTF-8] rechaza mayúsculas acentuadas (vÁ1)" eval '! valid_tag vÁ1'
  t "[valid_tag, UTF-8] acepta v1.2.3-rc_1" valid_tag v1.2.3-rc_1
  t "[valid_registry_repo, UTF-8] rechaza ghcr.io/tést/x" eval '! valid_registry_repo ghcr.io/tést/x'
  t "[valid_registry_repo, UTF-8] rechaza ghcr.io/Test/Backend" eval '! valid_registry_repo ghcr.io/Test/Backend'
  t "[valid_registry_repo, UTF-8] acepta ghcr.io/cuenta/nombre" valid_registry_repo ghcr.io/cuenta/nombre
  t "[valid_registry_repo, UTF-8] acepta un host con puerto" valid_registry_repo localhost:5000/x/y
  echo "$PASS $FAILS" > "$TMP/counts"
)
read -r PASS FAILS < "$TMP/counts"

# === 11. sintaxis ============================================================================================
t "bash -n release.sh" bash -n "$BIN/release.sh"

echo
echo "Resultado (release_test): $PASS PASS, $FAILS FAIL"
[ "$FAILS" = 0 ]
