#!/usr/bin/env bash
# release.sh <etiqueta> [--force] [--dry-run]
#
# Publica en el registro la imagen del backend de una etiqueta git. Se ejecuta en la máquina del
# operador (no en el servidor): construye para RELEASE_PLATFORM aunque la máquina sea de otra
# arquitectura (p. ej. una Mac con Apple Silicon) y sube <registro>:<etiqueta>. Después, en el
# servidor, `deploy.sh <etiqueta>` la descarga, la comprueba y la activa.
#
# Pasos (cada uno aborta sin tocar el siguiente):
#   1. etiqueta, registro (IMAGE_REGISTRY_REPO), git, docker y docker buildx
#   2. git fetch --tags del remoto y la etiqueta local apunta al mismo commit que la del remoto
#   3. si la etiqueta ya está en el registro, se niega (--force la pisa)
#   4. copia limpia y desechable de la etiqueta (git worktree), que se borra al salir pase lo que pase
#   5. docker buildx build de backend/ con la marca propia de commit (cloud.aulasvirtuales.revision, la que
#      comprueba el servidor) y las marcas OCI de revisión, versión y origen
#   6. la imagen construida tiene la arquitectura pedida
#   7. docker push y resumen
#   --force    permite publicar una etiqueta que ya existe en el registro
#   --dry-run  imprime los pasos sin ejecutar nada (ni git fetch, ni docker)
#
# Entorno: IMAGE_REGISTRY_REPO (obligatoria, sin etiqueta: ghcr.io/cuenta/nombre), REPO_DIR (defecto:
# raíz git de este script), RELEASE_REMOTE (defecto origin), RELEASE_PLATFORM (defecto linux/amd64).
# No hace `docker login` ni crea credenciales; nunca imprime la URL del remoto (puede llevar clave).
# Se puede cargar con `source` (las pruebas lo hacen): solo ejecuta main si es el script principal.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
source "$SCRIPT_DIR/lib/common.sh"

# repo_https_url <url-de-remoto>: https://github.com/<cuenta>/<repo> si el remoto es de GitHub
# (git@github.com:c/r.git, ssh://git@github.com/c/r, https://[usuario[:clave]@]github.com/c/r[.git]);
# vacío para cualquier otra cosa. Nunca imprime usuario ni clave.
repo_https_url() {
  local url="$1" path rest auth
  case "$url" in
    git@github.com:*) path="${url#git@github.com:}" ;;
    ssh://*|https://*)
      rest="${url#*://}"
      auth="${rest%%/*}"
      [ "${auth##*@}" = github.com ] || return 0
      path="${rest#*/}" ;;
    *) return 0 ;;
  esac
  path="${path%/}"
  path="${path%.git}"
  case "$path" in
    ''|/*|*/|*/*/*|*[!A-Za-z0-9._/-]*) return 0 ;;
    */*) ;;
    *) return 0 ;;
  esac
  printf 'https://github.com/%s\n' "$path"
}

# scrub: quita usuario y clave de las URL que git pueda haber escrito en sus mensajes de error.
scrub() {
  sed -E 's#(://)[^/@ ]*@#\1#g'
}

WORK=""            # directorio temporal de esta ejecución (copia desechable y archivos auxiliares)
WT_ADDED=0         # ya se intentó crear la copia desechable en $WORK/src

# Se ejecuta al salir (también con Ctrl-C o TERM): quita la copia desechable y el directorio temporal,
# y conserva el código de salida con el que se iba a terminar.
cleanup() {
  local rc=$?
  trap - EXIT INT TERM
  if [ -n "$WORK" ]; then
    if [ "$WT_ADDED" = 1 ]; then
      git -C "$REPO_DIR" worktree remove --force "$WORK/src" >/dev/null 2>&1 || true
    fi
    rm -rf "$WORK"
    git -C "$REPO_DIR" worktree prune >/dev/null 2>&1 || true
  fi
  exit "$rc"
}

usage() {
  die "uso: release.sh <etiqueta> [--force] [--dry-run]"
}

main() {
  set -euo pipefail
  local TAG="" FORCE=0 DRY_RUN=0 arg
  for arg in "$@"; do
    case "$arg" in
      --force) FORCE=1 ;;
      --dry-run) DRY_RUN=1 ;;
      -*) usage ;;
      *) [ -z "$TAG" ] || usage; TAG="$arg" ;;
    esac
  done
  [ -n "$TAG" ] || usage

  # Por defecto, la raíz git del propio script (no la del directorio desde el que se invoca).
  if [ -z "${REPO_DIR:-}" ]; then
    REPO_DIR="$(git -C "$SCRIPT_DIR" rev-parse --show-toplevel 2>/dev/null || true)"
    [ -n "$REPO_DIR" ] || REPO_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"
  fi
  local REMOTE="${RELEASE_REMOTE:-origin}" PLATFORM="${RELEASE_PLATFORM:-linux/amd64}"
  local REGISTRY="${IMAGE_REGISTRY_REPO:-}"

  # 1. Validaciones (sin tocar nada).
  valid_tag "$TAG" || die "etiqueta no válida: $TAG"
  [ -n "$REGISTRY" ] || die "falta IMAGE_REGISTRY_REPO (p. ej. ghcr.io/cuenta/nombre, sin etiqueta); con make: REGISTRY_IMAGE=..."
  valid_registry_repo "$REGISTRY" || die "IMAGE_REGISTRY_REPO no válido: $REGISTRY (minúsculas, sin :etiqueta; p. ej. ghcr.io/cuenta/nombre)"
  local REF="$REGISTRY:$TAG"
  local ARCH="${PLATFORM#*/}"
  ARCH="${ARCH%%/*}"

  if [ "$DRY_RUN" = 1 ]; then
    log "--dry-run: no se ejecuta nada. Repositorio: $REPO_DIR, remoto: $REMOTE"
    log "1. comprueba git, docker y docker buildx"
    log "2. git fetch --tags $REMOTE y comprueba que $TAG apunta al mismo commit en el clon y en $REMOTE"
    log "3. docker manifest inspect $REF (si responde, se niega salvo --force)"
    log "4. copia desechable: git worktree add --detach <temporal>/src refs/tags/$TAG^{commit}"
    log "5. docker buildx build --platform $PLATFORM --provenance=false --sbom=false --label cloud.aulasvirtuales.revision=<commit> --label org.opencontainers.image.revision=<commit> --label org.opencontainers.image.version=$TAG [--label org.opencontainers.image.source=<url>] --load -t $REF <temporal>/src/backend"
    log "6. docker image inspect: la arquitectura de la imagen es $ARCH"
    log "7. docker push $REF"
    return 0
  fi

  command -v git >/dev/null 2>&1 || die "falta git"
  command -v docker >/dev/null 2>&1 || die "falta docker (instala Docker Desktop o Docker Engine)"
  docker buildx version >/dev/null 2>&1 || die "falta docker buildx (viene con Docker Desktop)"

  WORK="$(mktemp -d "${TMPDIR:-/tmp}/av-release.XXXXXX")" || die "no se pudo crear un directorio temporal"
  trap cleanup EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM

  # 2. La etiqueta local y la del remoto son el mismo commit.
  local err
  log "trayendo las etiquetas de $REMOTE"
  # Un fallo de fetch no es fatal (git se niega a pisar CUALQUIER etiqueta local que difiera de la remota,
  # aunque no sea la que se publica): la autoridad es la comparación de commits de abajo.
  err="$(git -C "$REPO_DIR" fetch -q --tags "$REMOTE" 2>&1)" ||
    log "aviso: git fetch --tags $REMOTE falló (se sigue y se compara la etiqueta con $REMOTE): $(printf '%s' "$err" | scrub)"
  local COMMIT
  COMMIT="$(git -C "$REPO_DIR" rev-parse --verify -q "refs/tags/$TAG^{commit}")" ||
    die "la etiqueta $TAG no existe en el clon local"
  local listing remote_commit
  listing="$(git -C "$REPO_DIR" ls-remote "$REMOTE" "refs/tags/$TAG" "refs/tags/$TAG^{}" 2>"$WORK/ls-remote.err")" ||
    die "no se pudo consultar $REMOTE: $(scrub < "$WORK/ls-remote.err")"
  # Una etiqueta anotada lista dos líneas: el objeto de la etiqueta y, con ^{}, el commit al que apunta.
  remote_commit="$(printf '%s\n' "$listing" | awk -v plain="refs/tags/$TAG" -v peeled="refs/tags/$TAG^{}" \
    '$2 == peeled { p = $1 } $2 == plain { q = $1 } END { print (p != "" ? p : q) }')"
  [ -n "$remote_commit" ] || die "la etiqueta $TAG no existe en $REMOTE: súbela antes (git push $REMOTE $TAG)"
  [ "$remote_commit" = "$COMMIT" ] ||
    die "la etiqueta $TAG no coincide: en el clon es $(printf '%.10s' "$COMMIT") y en $REMOTE es $(printf '%.10s' "$remote_commit"); si la buena es la de $REMOTE, borra la local (git tag -d $TAG) y repite"
  log "etiqueta $TAG = commit $COMMIT (igual en el clon y en $REMOTE)"

  # 3. No se pisa una etiqueta ya publicada.
  if docker manifest inspect "$REF" >/dev/null 2>&1; then
    [ "$FORCE" = 1 ] || die "$REF ya está publicada; no se pisa. Si de verdad hace falta, repite con --force"
    log "$REF ya está publicada: se pisa por --force"
  else
    log "$REF no está publicada (o no hay sesión/red para saberlo): se continúa"
  fi

  # 4. Copia limpia y desechable de la etiqueta.
  WT_ADDED=1
  git -C "$REPO_DIR" worktree add -q --detach "$WORK/src" "refs/tags/$TAG^{commit}" || die "no se pudo crear la copia desechable de $TAG"
  [ -f "$WORK/src/backend/Dockerfile" ] || die "$TAG no tiene backend/Dockerfile"

  # 5. Compilación.
  local remote_url source_url
  remote_url="$(git -C "$REPO_DIR" config --get "remote.$REMOTE.url" 2>/dev/null || true)"
  source_url="$(repo_https_url "$remote_url")"
  # cloud.aulasvirtuales.revision es la marca que comprueban deploy.sh y rollback.sh: es propia del
  # proyecto porque las OCI (org.opencontainers.image.*) las puede heredar la imagen base. Las OCI se
  # ponen igual (GHCR enlaza el paquete con el repositorio por image.source).
  local build=(buildx build --platform "$PLATFORM" --provenance=false --sbom=false
    --label "cloud.aulasvirtuales.revision=$COMMIT"
    --label "org.opencontainers.image.revision=$COMMIT"
    --label "org.opencontainers.image.version=$TAG")
  [ -z "$source_url" ] || build+=(--label "org.opencontainers.image.source=$source_url")
  build+=(--load -t "$REF" "$WORK/src/backend")
  log "compilando $REF para $PLATFORM (la primera vez descarga dependencias y tarda)"
  docker "${build[@]}" || die "la compilación falló; no se subió nada"

  # 6. La imagen construida es de la arquitectura pedida.
  local got
  got="$(docker image inspect --format '{{.Architecture}}' "$REF" 2>/dev/null || true)"
  [ "$got" = "$ARCH" ] || die "la arquitectura de la imagen es '${got:-desconocida}' y se esperaba '$ARCH'; no se sube"

  # 7. Subida.
  local host login
  host="${REGISTRY%%/*}"
  case "$host" in
    *.*|*:*|localhost) login="docker login $host" ;;
    *) login="docker login" ;;
  esac
  log "subiendo $REF"
  docker push "$REF" 2>&1 | tee "$WORK/push.out" ||
    die "docker push falló; si no hay sesión en el registro, ejecuta $login y repite"
  local digest
  digest="$(sed -n 's/.*digest: \(sha256:[0-9a-f]*\).*/\1/p' "$WORK/push.out" | tail -n 1)"
  log "publicada: $REF${digest:+ ($digest)}"
  log "En el servidor: infra/bin/deploy.sh $TAG"
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  main "$@"
fi
