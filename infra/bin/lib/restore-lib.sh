#!/usr/bin/env bash
# Funciones comunes de restore.sh y restore-check.sh. Se carga con `source`, después de
# common.sh. Variables que espera: BACKUP_REMOTE (puede ser vacía) y, opcionalmente,
# AGE_IDENTITY_FILE y RESTORE_JOBS (defecto 4).

RESTORE_JOBS="${RESTORE_JOBS:-4}"
WORK_DIR=""             # directorio temporal 0700 (descargas, identidad)
IDENTITY=""             # ruta de la identidad de age que se usa
IDENTITY_FROM_STDIN=0   # 1 si la identidad se leyó de stdin (entonces stdin ya no sirve para preguntar)
DUMP_PATH=""            # .dump.age local (el original o el descargado)
MANIFEST_PATH=""        # manifest local, vacío si no hay
CONTAINER_DUMP=""       # ruta del volcado descifrado dentro del contenedor de postgres

init_workdir() {
  WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/av-restore.XXXXXX")" || die "no se pudo crear un directorio temporal"
}

# Borra lo que dejó la restauración. Se llama desde el trap EXIT de cada script.
restore_lib_cleanup() {
  if [ -n "$CONTAINER_DUMP" ]; then pg rm -f "$CONTAINER_DUMP" </dev/null >/dev/null 2>&1 || true; fi
  if [ -n "$WORK_DIR" ]; then rm -rf "$WORK_DIR"; fi
}

# La identidad (clave privada) de age: AGE_IDENTITY_FILE o, si no está, stdin a un 0600 temporal.
setup_identity() {
  if [ -n "${AGE_IDENTITY_FILE:-}" ]; then
    [ -r "$AGE_IDENTITY_FILE" ] || die "no se puede leer AGE_IDENTITY_FILE=$AGE_IDENTITY_FILE"
    IDENTITY="$AGE_IDENTITY_FILE"
  else
    IDENTITY="$WORK_DIR/identity.txt"
    log "AGE_IDENTITY_FILE no definida: pega la identidad de age en la entrada estándar (termina con Ctrl-D)"
    cat > "$IDENTITY"
    chmod 600 "$IDENTITY"
    [ -s "$IDENTITY" ] || die "no se recibió ninguna identidad de age"
    IDENTITY_FROM_STDIN=1
  fi
}

# manifest_field <manifest> <campo>: valor de un campo simple (cadena o número) del manifest.
manifest_field() {
  sed -n 's/.*"'"$2"'": *"\{0,1\}\([^",]*\)"\{0,1\},\{0,1\} *$/\1/p' "$1" | head -n 1
}

# resolve_dump <ruta-o-nombre>: deja en DUMP_PATH / MANIFEST_PATH archivos locales.
# Si el argumento no es un archivo, es un nombre que se descarga de BACKUP_REMOTE.
resolve_dump() {
  local arg="$1" remote name
  if [ -f "$arg" ]; then
    DUMP_PATH="$arg"
    MANIFEST_PATH="${arg%.dump.age}.manifest.json"
    [ -f "$MANIFEST_PATH" ] || MANIFEST_PATH=""
  else
    [ -n "${BACKUP_REMOTE:-}" ] || die "no existe el archivo $arg y BACKUP_REMOTE está vacío"
    command -v rclone >/dev/null 2>&1 || die "falta rclone"
    case "$arg" in */*) die "para un nombre remoto no se admiten rutas: $arg" ;; esac
    remote="${BACKUP_REMOTE%/}"
    name="${arg%.dump.age}"
    log "descargando $remote/$arg"
    rclone copyto "$remote/$arg" "$WORK_DIR/$arg" || die "no se pudo descargar $remote/$arg"
    DUMP_PATH="$WORK_DIR/$arg"
    if rclone copyto "$remote/$name.manifest.json" "$WORK_DIR/$name.manifest.json" 2>/dev/null; then
      MANIFEST_PATH="$WORK_DIR/$name.manifest.json"
    else
      MANIFEST_PATH=""
    fi
  fi
  case "$DUMP_PATH" in *.dump.age) ;; *) die "se esperaba un archivo .dump.age: $DUMP_PATH" ;; esac
  if [ -n "$MANIFEST_PATH" ]; then
    local want got
    want="$(manifest_field "$MANIFEST_PATH" sha256)"
    got="$(sha256_of "$DUMP_PATH")"
    [ -z "$want" ] || [ "$want" = "$got" ] || die "el sha256 de $DUMP_PATH no coincide con el manifest (archivo corrupto o alterado)"
  else
    log "aviso: no hay manifest junto al dump; no se verifica el sha256 ni se conocen las versiones"
  fi
}

# restore_into_db <base>: descifra DUMP_PATH hacia un archivo DENTRO del contenedor y restaura
# desde ahí con pg_restore -j. Con -j hace falta un archivo en disco (se busca en él); una
# tubería no sirve. El texto plano nunca toca el disco del anfitrión. La base debe existir vacía.
restore_into_db() {
  local db="$1"
  CONTAINER_DUMP="/tmp/av-restore-$$-${RANDOM}.dump"
  log "descifrando $DUMP_PATH -> contenedor:$CONTAINER_DUMP"
  age -d -i "$IDENTITY" "$DUMP_PATH" | pg sh -c "umask 077; cat > '$CONTAINER_DUMP'" \
    || die "no se pudo descifrar el dump (¿la identidad corresponde al AGE_RECIPIENT?)"
  log "restaurando en $db (pg_restore -j $RESTORE_JOBS)"
  pg pg_restore -U aulas -j "$RESTORE_JOBS" --no-owner --role=aulas -d "$db" "$CONTAINER_DUMP" </dev/null \
    || die "pg_restore falló al restaurar en $db"
  pg rm -f "$CONTAINER_DUMP" </dev/null || true
  CONTAINER_DUMP=""
}

# psql_admin <sql>: SQL como `aulas` (superusuario) sobre la base de mantenimiento `postgres`.
psql_admin() {
  pg psql -U aulas -d postgres -v ON_ERROR_STOP=1 -qAtc "$1" </dev/null
}
