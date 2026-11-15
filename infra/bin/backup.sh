#!/usr/bin/env bash
# backup.sh <etiqueta>: respaldo cifrado de la base `aulas`, manifest y secretos.
#
# Variables de entorno:
#   BACKUP_DIR      directorio local (defecto /var/backups/aulasvirtuales)
#   BACKUP_REMOTE   destino de rclone, p. ej. r2:aulasvirtuales-backups (vacío = solo local)
#   AGE_RECIPIENT   clave PÚBLICA age (obligatoria); la privada nunca está en el servidor
#   AGE_RECIPIENT_CHECK  (opcional) segunda clave PÚBLICA age, solo para el DUMP: su mitad privada
#                   vive en el servidor y la usa restore-check.sh desde cron. Los secretos
#                   (SETTINGS_MASTER_KEY) NUNCA se cifran a esta clave.
#   SECRETS_FILES   rutas absolutas separadas por espacios que van al secrets-<fecha>.tar.age
#   KEEP_LOCAL      respaldos normales que se conservan en local (defecto 1)
#   KEEP_PREDEPLOY  respaldos pre-deploy-* que se conservan en local (defecto 3; los remotos no se tocan)
#   BACKUP_LOCK_WAIT  segundos que se espera a otro respaldo en curso (defecto 3600)
#   BACKUP_LOCK_FILE  candado compartido (defecto /run/lock/aulasvirtuales-backup.lock)
#   HC_BACKUP_URL   URL de Healthchecks.io (vacío = sin latido)
#   ENV_FILE / APP_DIR   .env (de ahí APP_VERSION) y clon del repositorio (git describe)
#   PG_EXEC         ver lib/common.sh
#
# El volcado se hace SIEMPRE como `aulas` (superusuario del contenedor, por el socket
# local): casi todas las tablas tienen FORCE ROW LEVEL SECURITY y un rol sin BYPASSRLS
# (aulas_app) vuelca cero filas o falla. Imprime en stdout la ruta del dump cifrado.
set -euo pipefail
umask 077

# shellcheck source=lib/common.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib/common.sh"

BACKUP_DIR="${BACKUP_DIR:-/var/backups/aulasvirtuales}"
BACKUP_REMOTE="${BACKUP_REMOTE:-}"
AGE_RECIPIENT="${AGE_RECIPIENT:-}"
AGE_RECIPIENT_CHECK="${AGE_RECIPIENT_CHECK:-}"
SECRETS_FILES="${SECRETS_FILES:-}"
KEEP_LOCAL="${KEEP_LOCAL:-1}"
KEEP_PREDEPLOY="${KEEP_PREDEPLOY:-3}"
BACKUP_LOCK_WAIT="${BACKUP_LOCK_WAIT:-3600}"
BACKUP_LOCK_FILE="${BACKUP_LOCK_FILE:-/run/lock/aulasvirtuales-backup.lock}"
HC_BACKUP_URL="${HC_BACKUP_URL:-}"
APP_DIR="${APP_DIR:-/opt/aulasvirtuales}"

LABEL="${1:-}"
TMP_FILES=()

# Cualquier salida distinta de 0 (die, error inesperado, señal) borra los temporales
# y avisa a Healthchecks del fallo. Un .dump.age solo existe si el respaldo es bueno.
on_exit() {
  local rc=$?
  trap - EXIT
  if [ "${#TMP_FILES[@]}" -gt 0 ]; then rm -f "${TMP_FILES[@]}"; fi
  if [ "$rc" -ne 0 ]; then ping_hc "$HC_BACKUP_URL" fail; fi
  exit "$rc"
}
trap on_exit EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP

[ -n "$LABEL" ] || die "uso: backup.sh <etiqueta>"
case "$LABEL" in
  *[!A-Za-z0-9._-]*) die "etiqueta no válida: $LABEL (solo letras, números, punto, guion y guion bajo)" ;;
esac
[ -n "$AGE_RECIPIENT" ] || die "AGE_RECIPIENT es obligatoria (clave pública age)"
case "$KEEP_LOCAL" in
  ''|*[!0-9]*) die "KEEP_LOCAL debe ser un entero >= 1" ;;
esac
[ "$KEEP_LOCAL" -ge 1 ] || die "KEEP_LOCAL debe ser un entero >= 1"
case "$KEEP_PREDEPLOY" in
  ''|*[!0-9]*) die "KEEP_PREDEPLOY debe ser un entero >= 1" ;;
esac
[ "$KEEP_PREDEPLOY" -ge 1 ] || die "KEEP_PREDEPLOY debe ser un entero >= 1"
case "$BACKUP_LOCK_WAIT" in
  ''|*[!0-9]*) die "BACKUP_LOCK_WAIT debe ser un entero de segundos" ;;
esac
command -v age >/dev/null 2>&1 || die "falta age"
command -v flock >/dev/null 2>&1 || die "falta flock"
if [ -n "$BACKUP_REMOTE" ]; then command -v rclone >/dev/null 2>&1 || die "falta rclone"; fi

mkdir -p "$BACKUP_DIR"
# Un solo respaldo a la vez: el pre-deploy y el de cron podrían coincidir y la rotación de uno
# borraría el dump que el otro acaba de escribir. El segundo espera a que termine el primero.
exec 9>>"$BACKUP_LOCK_FILE" || die "no se puede abrir el candado $BACKUP_LOCK_FILE"
flock -w "$BACKUP_LOCK_WAIT" 9 || die "otro respaldo sigue en curso tras ${BACKUP_LOCK_WAIT}s; no se genera respaldo"
# Una ejecución anterior muerta sin pasar por on_exit (SIGKILL, OOM, corte de luz) deja su volcado
# en claro (.<base>.dump.tmp) y otros temporales como dot-files que la rotación nunca ve: se borran
# aquí. Solo los de más de una hora: backup.sh no tiene bloqueo y un respaldo concurrente (cron
# mientras corre el pre-deploy) está usando los suyos, recién creados. Los respaldos reales no
# empiezan por punto ni terminan en .tmp.
find "$BACKUP_DIR" -maxdepth 1 -type f -name '.*.tmp' -mmin +60 -exec rm -f {} + 2>/dev/null || true
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
BASE="$STAMP-$LABEL"
DUMP="$BACKUP_DIR/$BASE.dump.age"
MANIFEST="$BACKUP_DIR/$BASE.manifest.json"
SECRETS="$BACKUP_DIR/secrets-$(date -u +%Y%m%d).tar.age"
PLAIN_TMP="$BACKUP_DIR/.$BASE.dump.tmp"
DUMP_TMP="$BACKUP_DIR/.$BASE.dump.age.tmp"
SECRETS_TMP="$BACKUP_DIR/.secrets-$STAMP.tar.age.tmp"
TMP_FILES=("$PLAIN_TMP" "$DUMP_TMP" "$SECRETS_TMP" "$MANIFEST.tmp")
STARTED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

# Tamaño del último dump: base para exigir espacio libre y para avisar de un volcado anómalo.
PREV_BYTES=0
prev_dump="$(ls -1 "$BACKUP_DIR" | grep -E '^[0-9]{8}T[0-9]{6}Z-.*\.dump\.age$' | LC_ALL=C sort -r | head -n 1 || true)"
if [ -n "$prev_dump" ]; then PREV_BYTES="$(bytes_of "$BACKUP_DIR/$prev_dump")"; fi
# Con el disco lleno pg_dump puede dejar un archivo truncado que aún pasa pg_restore --list:
# se exige sitio para el volcado en claro más el cifrado (2x el anterior) y 64 MiB de margen.
free_kb="$(df -Pk "$BACKUP_DIR" | awk 'NR==2 {print $4}')"
need_kb=$(( PREV_BYTES * 2 / 1024 + 65536 ))
case "$free_kb" in
  ''|*[!0-9]*) log "aviso: no se pudo leer el espacio libre de $BACKUP_DIR" ;;
  *) [ "$free_kb" -ge "$need_kb" ] \
       || die "espacio insuficiente en $BACKUP_DIR: libres ${free_kb} KiB, hacen falta ${need_kb} KiB" ;;
esac

# 1. Volcado a un temporal y verificación (archivo completo y legible).
log "volcando la base aulas -> $PLAIN_TMP"
if ! pg pg_dump -U aulas -Fc aulas > "$PLAIN_TMP"; then
  die "pg_dump falló; no se genera respaldo"
fi
[ -s "$PLAIN_TMP" ] || die "pg_dump produjo un archivo vacío"
if ! pg pg_restore --list < "$PLAIN_TMP" > /dev/null; then
  die "el volcado no pasa pg_restore --list (truncado o corrupto)"
fi

# 2. Cifrado: el texto plano sale de disco en cuanto el cifrado existe.
dump_recipients=(-r "$AGE_RECIPIENT")
if [ -n "$AGE_RECIPIENT_CHECK" ]; then dump_recipients+=(-r "$AGE_RECIPIENT_CHECK"); fi
age "${dump_recipients[@]}" -o "$DUMP_TMP" "$PLAIN_TMP" || die "falló el cifrado con age"
rm -f "$PLAIN_TMP"
mv "$DUMP_TMP" "$DUMP"
NEW_BYTES="$(bytes_of "$DUMP")"
if [ "$PREV_BYTES" -gt 0 ] && [ $(( NEW_BYTES * 2 )) -lt "$PREV_BYTES" ]; then
  log "aviso: el respaldo ocupa $NEW_BYTES bytes, menos de la mitad que el anterior ($PREV_BYTES): revisa que la base no haya perdido datos"
fi
FINISHED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

# 3. Manifest.
APP_VERSION=""
if [ -f "$ENV_FILE" ]; then
  APP_VERSION="$(grep -E '^APP_VERSION=' "$ENV_FILE" | tail -n 1 | cut -d= -f2- | tr -d "\"'" || true)"
fi
GIT_DESCRIBE="$(git -C "$APP_DIR" describe --tags --always 2>/dev/null || true)"
FLYWAY_VERSION="$(pg psql -U aulas -d aulas -Atc 'SELECT max(version::int) FROM flyway_schema_history WHERE success' < /dev/null || true)"
case "$FLYWAY_VERSION" in ''|*[!0-9]*) FLYWAY_JSON="null" ;; *) FLYWAY_JSON="$FLYWAY_VERSION" ;; esac
cat > "$MANIFEST.tmp" <<JSON
{
  "file": "$(json_str "$BASE.dump.age")",
  "sha256": "$(sha256_of "$DUMP")",
  "bytes": $(bytes_of "$DUMP"),
  "started_at": "$STARTED_AT",
  "finished_at": "$FINISHED_AT",
  "app_version": "$(json_str "${APP_VERSION:-unknown}")",
  "git_describe": "$(json_str "${GIT_DESCRIBE:-unknown}")",
  "flyway_version": $FLYWAY_JSON
}
JSON
mv "$MANIFEST.tmp" "$MANIFEST"

# 4. Secretos (tar cifrado). Rutas absolutas; en el tar quedan sin la barra inicial.
UPLOAD_SECRETS=0
if [ -n "$SECRETS_FILES" ]; then
  members=()
  for f in $SECRETS_FILES; do
    case "$f" in /*) ;; *) die "SECRETS_FILES: la ruta debe ser absoluta: $f" ;; esac
    [ -f "$f" ] || die "SECRETS_FILES: no existe $f"
    members+=("${f#/}")
  done
  tar -cf - -C / "${members[@]}" | age -r "$AGE_RECIPIENT" -o "$SECRETS_TMP" \
    || die "falló el tar cifrado de secretos"
  mv "$SECRETS_TMP" "$SECRETS"
  UPLOAD_SECRETS=1
else
  log "SECRETS_FILES vacío: no se respaldan secretos"
fi

# 5. Subida fuera del servidor: dump, manifest (su presencia marca el respaldo completo) y secretos.
if [ -n "$BACKUP_REMOTE" ]; then
  remote="${BACKUP_REMOTE%/}"
  log "subiendo a $remote"
  rclone copyto "$DUMP" "$remote/$BASE.dump.age" || die "falló la subida del dump"
  rclone copyto "$MANIFEST" "$remote/$BASE.manifest.json" || die "falló la subida del manifest"
  if [ "$UPLOAD_SECRETS" = 1 ]; then
    # Nombre con solo la fecha y varios respaldos al día: con Bucket Lock no se puede
    # sobrescribir, así que si ya existe en el remoto no se vuelve a subir.
    rclone copyto --ignore-existing "$SECRETS" "$remote/$(basename "$SECRETS")" \
      || die "falló la subida de los secretos"
  fi
else
  log "BACKUP_REMOTE vacío: solo copia local"
fi

# 6. Rotación local: los normales conservan KEEP_LOCAL y los pre-deploy-* KEEP_PREDEPLOY; el borrado
#    remoto no es cosa del servidor (lo hacen las reglas de ciclo de vida del bucket).
old_pre="$(ls -1 "$BACKUP_DIR" | grep -E '^[0-9]{8}T[0-9]{6}Z-pre-deploy-.*\.dump\.age$' \
  | LC_ALL=C sort -r | tail -n +"$((KEEP_PREDEPLOY + 1))" || true)"
for f in $old_pre; do
  rm -f "$BACKUP_DIR/$f" "$BACKUP_DIR/${f%.dump.age}.manifest.json"
done
old_dumps="$(ls -1 "$BACKUP_DIR" | grep -E '^[0-9]{8}T[0-9]{6}Z-.*\.dump\.age$' | grep -v -- '-pre-deploy-' \
  | LC_ALL=C sort -r | tail -n +"$((KEEP_LOCAL + 1))" || true)"
for f in $old_dumps; do
  rm -f "$BACKUP_DIR/$f" "$BACKUP_DIR/${f%.dump.age}.manifest.json"
done
old_secrets="$(ls -1 "$BACKUP_DIR" | grep -E '^secrets-[0-9]{8}\.tar\.age$' \
  | LC_ALL=C sort -r | tail -n +"$((KEEP_LOCAL + 1))" || true)"
for f in $old_secrets; do
  rm -f "$BACKUP_DIR/$f"
done

ping_hc "$HC_BACKUP_URL"
log "respaldo completo: $DUMP"
printf '%s\n' "$DUMP"
