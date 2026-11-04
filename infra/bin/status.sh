#!/usr/bin/env bash
# status.sh: resumen del estado del servidor y latido diario a Healthchecks.io.
#
# Imprime APP_VERSION, git describe, imágenes en ejecución, versión de Flyway, estado de
# salud de los servicios, df /, docker system df, la edad del último respaldo correcto y
# runc --version. Sale con 1 (y avisa con `ping_hc "$HC_STATUS_URL" fail`) si el disco `/`
# supera DF_LIMIT_PCT (defecto 75) %, `docker system df` suma más de RECLAIM_LIMIT_GB
# (defecto 5) GB recuperables (unidades decimales, como docker) o el último respaldo
# correcto tiene más de MAX_BACKUP_AGE_H (defecto 8) horas; si todo está bien, sale con 0 y envía el latido.
#
# «Último respaldo correcto» = el manifest con `finished_at` más reciente cuyo .dump.age
# existe junto a él (el manifest se escribe después del cifrado). La edad sale de
# `finished_at` (ISO-8601 UTC), no de la fecha de modificación de los archivos.
#
# Variables de entorno: BACKUP_DIR, HC_STATUS_URL, DF_LIMIT_PCT, RECLAIM_LIMIT_GB, MAX_BACKUP_AGE_H,
# ENV_FILE / APP_DIR / COMPOSE_FILE / PG_EXEC (ver backup.sh y lib/common.sh) y
# COMPOSE_CMD (defecto: docker compose -f $COMPOSE_FILE --env-file $ENV_FILE).
set -euo pipefail
umask 077

# shellcheck source=lib/common.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib/common.sh"

BACKUP_DIR="${BACKUP_DIR:-/var/backups/aulasvirtuales}"
HC_STATUS_URL="${HC_STATUS_URL:-}"
DF_LIMIT_PCT="${DF_LIMIT_PCT:-75}"
MAX_BACKUP_AGE_H="${MAX_BACKUP_AGE_H:-8}"
RECLAIM_LIMIT_GB="${RECLAIM_LIMIT_GB:-5}"
APP_DIR="${APP_DIR:-/opt/aulasvirtuales}"
COMPOSE_CMD="${COMPOSE_CMD:-docker compose -f ${COMPOSE_FILE} --env-file ${ENV_FILE}}"

# Cualquier salida distinta de 0 (problema detectado o error inesperado) avisa del fallo.
on_exit() {
  local rc=$?
  trap - EXIT
  if [ "$rc" -ne 0 ]; then ping_hc "$HC_STATUS_URL" fail; fi
  exit "$rc"
}
trap on_exit EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP

case "$DF_LIMIT_PCT$MAX_BACKUP_AGE_H$RECLAIM_LIMIT_GB" in ''|*[!0-9]*) die "DF_LIMIT_PCT, MAX_BACKUP_AGE_H y RECLAIM_LIMIT_GB deben ser enteros" ;; esac
command -v python3 >/dev/null 2>&1 || die "falta python3"

PROBLEMS=0
problem() { log "PROBLEMA: $*"; PROBLEMS=$((PROBLEMS + 1)); }

# Las secciones informativas nunca tumban el script: si algo no responde se dice y se sigue.
section() { printf '\n== %s ==\n' "$1"; }

section "Versión"
APP_VERSION=""
if [ -f "$ENV_FILE" ]; then
  APP_VERSION="$(grep -E '^APP_VERSION=' "$ENV_FILE" | tail -n 1 | cut -d= -f2- | tr -d "\"'" || true)"
fi
echo "APP_VERSION=${APP_VERSION:-desconocida}"
echo "git_describe=$(git -C "$APP_DIR" describe --tags --always 2>/dev/null || echo desconocido)"
FLYWAY_VERSION="$(pg psql -U aulas -d aulas -Atc 'SELECT max(version::int) FROM flyway_schema_history WHERE success' </dev/null 2>/dev/null || true)"
echo "flyway_version=${FLYWAY_VERSION:-desconocida}"

section "Contenedores en ejecución"
docker ps --format '{{.Names}}  {{.Image}}  {{.Status}}' 2>/dev/null || echo "docker ps no disponible"

section "Estado de salud"
# shellcheck disable=SC2086
${COMPOSE_CMD} ps 2>/dev/null </dev/null || echo "docker compose ps no disponible"

section "Disco"
echo "df /:"
df -P / || true
DF_USED="$(df -P / | awk 'NR == 2 { gsub("%", "", $5); print $5 }')"
case "$DF_USED" in
  ''|*[!0-9]*) problem "no se pudo leer el uso de df /" ;;
  *) if [ "$DF_USED" -gt "$DF_LIMIT_PCT" ]; then problem "df / al ${DF_USED} % (límite ${DF_LIMIT_PCT} %)"; fi ;;
esac
echo "docker system df:"
docker system df 2>/dev/null || echo "docker system df no disponible"
# Suma de «Reclaimable» de cada fila (p. ej. «1.2GB (30%)»); docker usa unidades decimales.
# Si docker no responde o la salida no se entiende, solo se avisa: nunca una falsa alarma.
RECLAIM_OUT="$(docker system df --format '{{.Reclaimable}}' 2>/dev/null </dev/null || true)"
RECLAIM_BYTES="$(printf '%s\n' "$RECLAIM_OUT" | python3 -I -c '
import re, sys
mult = {"B": 1, "kB": 10**3, "KB": 10**3, "MB": 10**6, "GB": 10**9, "TB": 10**12}
total, rows = 0, 0
for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    m = re.match(r"^([0-9]+(?:\.[0-9]+)?)\s*(B|kB|KB|MB|GB|TB)(?:\s+\(.*\))?$", line)
    if not m:
        print("ERR"); sys.exit(0)
    total += float(m.group(1)) * mult[m.group(2)]; rows += 1
print(int(total) if rows else "ERR")
' || true)"
case "$RECLAIM_BYTES" in
  ''|*[!0-9]*) log "aviso: no se pudo leer el espacio recuperable de docker system df; no se comprueba el límite de ${RECLAIM_LIMIT_GB} GB" ;;
  *)
    echo "docker_recuperable_bytes=$RECLAIM_BYTES"
    if [ "$RECLAIM_BYTES" -gt "$((RECLAIM_LIMIT_GB * 1000000000))" ]; then
      problem "docker system df: $((RECLAIM_BYTES / 1000000)) MB recuperables (límite ${RECLAIM_LIMIT_GB} GB)"
    fi
    ;;
esac

section "Último respaldo"
# Imprime «<segundos> <manifest>» del manifest más reciente que tiene su dump, o nada.
LAST="$(python3 -I - "$BACKUP_DIR" <<'PY' || true
import datetime, glob, json, os, sys
best = None
for mf in glob.glob(os.path.join(sys.argv[1], "*.manifest.json")):
    if not os.path.isfile(mf[:-len(".manifest.json")] + ".dump.age"):
        continue
    try:
        fin = json.load(open(mf))["finished_at"]
        when = datetime.datetime.strptime(fin, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=datetime.timezone.utc)
    except Exception:
        continue
    if best is None or when > best[0]:
        best = (when, mf)
if best:
    secs = (datetime.datetime.now(datetime.timezone.utc) - best[0]).total_seconds()
    print("%d %s" % (max(int(secs), 0), best[1]))
PY
)"
if [ -z "$LAST" ]; then
  echo "ultimo_respaldo_edad_h=ninguno"
  problem "ningún respaldo correcto en $BACKUP_DIR"
else
  AGE_S="${LAST%% *}"
  echo "ultimo_respaldo=$(basename "${LAST#* }")"
  echo "ultimo_respaldo_edad_h=$((AGE_S / 3600)).$(((AGE_S % 3600) * 10 / 3600))"
  if [ "$AGE_S" -gt "$((MAX_BACKUP_AGE_H * 3600))" ]; then
    problem "el último respaldo correcto tiene más de ${MAX_BACKUP_AGE_H} h"
  fi
fi

section "runc"
runc --version 2>/dev/null || echo "runc no disponible"

echo
if [ "$PROBLEMS" -gt 0 ]; then
  log "estado: $PROBLEMS problema(s)"
  exit 1
fi
ping_hc "$HC_STATUS_URL"
log "estado: correcto"
