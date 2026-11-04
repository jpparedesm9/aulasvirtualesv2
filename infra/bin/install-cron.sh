#!/usr/bin/env bash
# install-cron.sh: instala las tareas programadas de respaldo en /etc/cron.d/aulasvirtuales.
# Se ejecuta como root en el servidor. Es idempotente: siempre reescribe el mismo archivo.
#
#   backup.sh scheduled   cada 6 h, minuto 17
#   restore-check.sh      domingos 03:30 (con la identidad de verificación del servidor)
#   status.sh             diario 07:00
#   limpieza de imágenes  domingos 04:15: docker image prune y borrado de todas las
#                         aulasvirtuales/backend salvo las tres más recientes
#
# Variables de entorno (para pruebas): CRON_FILE (defecto /etc/cron.d/aulasvirtuales),
# BACKUP_ENV_FILE (defecto /etc/default/aulasvirtuales-backup: ahí van AGE_RECIPIENT,
# BACKUP_REMOTE, SECRETS_FILES, HC_*...), CHECK_KEY_FILE (defecto /etc/aulasvirtuales/age-check.key).
set -euo pipefail
umask 022   # los archivos de /etc/cron.d no pueden ser escribibles por grupo/otros

CRON_FILE="${CRON_FILE:-/etc/cron.d/aulasvirtuales}"
BACKUP_ENV_FILE="${BACKUP_ENV_FILE:-/etc/default/aulasvirtuales-backup}"
CHECK_KEY_FILE="${CHECK_KEY_FILE:-/etc/aulasvirtuales/age-check.key}"
LOG_FILE="${LOG_FILE:-/var/log/aulasvirtuales-backup.log}"
BIN_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

for v in "$BIN_DIR" "$CRON_FILE" "$BACKUP_ENV_FILE" "$CHECK_KEY_FILE" "$LOG_FILE"; do
  case "$v" in
    *[!A-Za-z0-9._/-]*) echo "ERROR: ruta con caracteres no admitidos en cron: $v" >&2; exit 1 ;;
  esac
done

# Cada tarea carga las variables del archivo de entorno (set -a las exporta) y escribe en el log.
LOAD="set -a; . $BACKUP_ENV_FILE || exit 1; set +a;"
REDIR=">> $LOG_FILE 2>&1"
# `docker images` lista de la más nueva a la más antigua: se saltan las 3 primeras y se borra el resto.
# Las que usa un contenedor no se borran (docker rmi falla y se ignora); las <none> ya las trata prune.
# Entre llaves para que el log recoja todos los comandos y no solo el último.
PRUNE='{ docker image prune -f; docker images aulasvirtuales/backend --format "{{.Repository}}:{{.Tag}}" | grep -v "<none>" | tail -n +4 | xargs -r -n 1 docker rmi || true; }'

mkdir -p "$(dirname "$CRON_FILE")"
TMP_CRON="$CRON_FILE.tmp.$$"
trap 'rm -f "$TMP_CRON"' EXIT
cat > "$TMP_CRON" <<CRON
# Gestionado por infra/bin/install-cron.sh: no editar a mano (se sobrescribe).
SHELL=/bin/bash
PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin

# Respaldo cada 6 horas.
17 */6 * * * root $LOAD $BIN_DIR/backup.sh scheduled $REDIR
# Prueba de restauración semanal (domingo 03:30) con la identidad de verificación del servidor.
30 3 * * 0 root $LOAD AGE_IDENTITY_FILE=$CHECK_KEY_FILE $BIN_DIR/restore-check.sh $REDIR
# Estado diario.
0 7 * * * root $LOAD $BIN_DIR/status.sh $REDIR
# Limpieza semanal de imágenes (domingo 04:15): se conservan las tres últimas aulasvirtuales/backend.
15 4 * * 0 root $LOAD $PRUNE $REDIR
CRON
chmod 644 "$TMP_CRON"
mv "$TMP_CRON" "$CRON_FILE"
trap - EXIT
echo "Escrito $CRON_FILE"
[ -f "$BACKUP_ENV_FILE" ] || echo "AVISO: aún no existe $BACKUP_ENV_FILE (las tareas fallarán hasta crearlo; ver infra/bin/README.md)" >&2
[ -f "$CHECK_KEY_FILE" ] || echo "AVISO: aún no existe $CHECK_KEY_FILE (restore-check.sh no podrá descifrar; ver infra/bin/README.md)" >&2
