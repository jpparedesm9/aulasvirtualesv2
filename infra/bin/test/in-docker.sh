#!/usr/bin/env bash
# Ejecuta el arnés (run.sh) y las pruebas migrations_test.sh, deploy_test.sh y release_test.sh dentro de un
# contenedor alpine desechable, para no instalar age/rclone en la máquina del programador.
# util-linux aporta el flock con -w que tiene el servidor (el de BusyBox no lo admite).
# El repositorio va montado de solo lectura en /w y el socket de Docker se comparte: los `docker run`/`docker exec`
# del arnés hablan con el Docker del anfitrión.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
IMAGE="${TEST_IMAGE:-alpine:latest}"
SOCK="${DOCKER_SOCK:-/var/run/docker.sock}"

command -v docker >/dev/null 2>&1 || { echo "Falta docker: instala Docker Desktop o Docker Engine." >&2; exit 1; }
[ -S "$SOCK" ] || { echo "No existe el socket de Docker en $SOCK (DOCKER_SOCK para cambiarlo)." >&2; exit 1; }

exec docker run --rm \
  -v "$ROOT":/w:ro \
  -v "$SOCK":/var/run/docker.sock \
  "$IMAGE" sh -c '
    out="$(apk add --no-cache -q bash coreutils util-linux age rclone docker-cli postgresql17-client python3 curl git 2>&1)" ||
      { echo "$out" >&2; exit 1; }
    rc=0
    for t in run.sh migrations_test.sh deploy_test.sh release_test.sh; do
      bash "/w/infra/bin/test/$t" || rc=1
    done
    exit "$rc"
  '
