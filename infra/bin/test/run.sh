#!/usr/bin/env bash
# Arnés de prueba de los scripts de infra/bin. Levanta un postgres:17 desechable
# (av-bkp-test), una clave age desechable y un directorio local como «remoto» de rclone.
# Sin age/rclone en la máquina: `bash infra/bin/test/in-docker.sh` (lo ejecuta en alpine).
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BIN="$(dirname "$HERE")"
CT=av-bkp-test

# --- requisitos ----------------------------------------------------------------
missing=()
for tool in docker age age-keygen rclone python3 curl; do
  command -v "$tool" >/dev/null 2>&1 || missing+=("$tool")
done
if [ "${#missing[@]}" -gt 0 ]; then
  echo "Faltan herramientas: ${missing[*]}" >&2
  echo "  Linux (Debian/Ubuntu): apt install age rclone docker.io python3 curl" >&2
  echo "  macOS:                 brew install age rclone python3 && instala Docker Desktop" >&2
  echo "  Sin instalar nada:     bash infra/bin/test/in-docker.sh" >&2
  exit 1
fi

# --- limpieza garantizada --------------------------------------------------------
TMP="$(mktemp -d)"
HC_PID=""
POOL_PID=""
cleanup() {
  [ -z "$POOL_PID" ] || kill "$POOL_PID" 2>/dev/null || true
  [ -z "$HC_PID" ] || kill "$HC_PID" 2>/dev/null || true
  docker rm -f "$CT" >/dev/null 2>&1 || true
  rm -rf "$TMP"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# --- aserciones --------------------------------------------------------------------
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
files_in() { find "$1" -maxdepth 1 -type f -name "$2" 2>/dev/null | wc -l | tr -d ' '; }
all_files_in() { find "$1" -type f 2>/dev/null | wc -l | tr -d ' '; }
hits() { grep -cx -- "$1" "$HC_LOG" || true; }
psql_su() { docker exec -i "$CT" psql -U aulas -d "${DB:-aulas}" -v ON_ERROR_STOP=1 -q -Atc "$1"; }

# --- postgres de prueba --------------------------------------------------------------
docker rm -f "$CT" >/dev/null 2>&1 || true
docker run -d --name "$CT" -e POSTGRES_USER=aulas -e POSTGRES_PASSWORD=test -e POSTGRES_DB=aulas \
  postgres:17 >/dev/null
# El entrypoint arranca un servidor temporal solo por socket y luego reinicia: se espera al definitivo (TCP).
ready=0
for _ in $(seq 1 90); do
  if docker exec -e PGPASSWORD=test "$CT" psql -h 127.0.0.1 -U aulas -d aulas -Atc 'select 1' >/dev/null 2>&1; then
    ready=1; break
  fi
  sleep 1
done
[ "$ready" = 1 ] || { echo "postgres de prueba no arrancó" >&2; docker logs "$CT" >&2 || true; exit 1; }
docker exec -i "$CT" psql -U aulas -d aulas -v ON_ERROR_STOP=1 -q < "$HERE/fixture.sql" >/dev/null

# --- clave age, secretos, remoto y latido -----------------------------------------------
age-keygen -o "$TMP/key.txt" >/dev/null 2>&1
AGE_RECIPIENT="$(age-keygen -y "$TMP/key.txt")"
mkdir -p "$TMP/secrets" "$TMP/remote"
printf 'APP_VERSION=1.2.3\nOTRA=valor\n' > "$TMP/secrets/.env"
printf 'clave-ssh-falsa\n' > "$TMP/secrets/deploy_key"
cp "$TMP/secrets/.env" "$TMP/env"
: > "$TMP/rclone.conf"

HC_LOG="$TMP/hc.log"; : > "$HC_LOG"
cat > "$TMP/hc.py" <<'PY'
import http.server, sys
log = sys.argv[2]
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        with open(log, "a") as f:
            f.write(self.path + "\n")
        self.send_response(200); self.end_headers(); self.wfile.write(b"OK")
    def log_message(self, *a):
        pass
http.server.HTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
PY
PORT="$(python3 -c 'import socket; s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])')"
python3 "$TMP/hc.py" "$PORT" "$HC_LOG" &
HC_PID=$!
for _ in $(seq 1 30); do curl -fs "http://127.0.0.1:$PORT/ready" >/dev/null 2>&1 && break; sleep 0.2; done
: > "$HC_LOG"

export PG_EXEC="docker exec -i $CT"
export AGE_RECIPIENT
export BACKUP_DIR="$TMP/backups"
export BACKUP_REMOTE="$TMP/remote"
export SECRETS_FILES="$TMP/secrets/.env $TMP/secrets/deploy_key"
export KEEP_LOCAL=1
export BACKUP_LOCK_FILE="$TMP/backup.lock"
export HC_BACKUP_URL="http://127.0.0.1:$PORT/hc"
export ENV_FILE="$TMP/env"
export APP_DIR="$TMP/no-hay-clon"
export RCLONE_CONFIG="$TMP/rclone.conf"

LAST_OUT=""; LAST_RC=0
run_backup() { # run_backup <label>
  if LAST_OUT="$(bash "$BIN/backup.sh" "$1" 2>"$TMP/backup.err")"; then LAST_RC=0; else LAST_RC=$?; fi
}

# === 1. Respaldo correcto ===================================================================
run_backup test
DUMP="$LAST_OUT"
t "backup.sh test sale con 0" [ "$LAST_RC" = 0 ]
t "imprime la ruta de un .dump.age existente" test -f "$DUMP"
t "la ruta termina en -test.dump.age" [ "${DUMP##*-}" = "test.dump.age" ]
MANIFEST="${DUMP%.dump.age}.manifest.json"
t "existe el manifest local" test -f "$MANIFEST"
t "existe secrets-<fecha>.tar.age local" [ "$(files_in "$BACKUP_DIR" 'secrets-????????.tar.age')" = 1 ]
t "el dump está también en el remoto" test -f "$BACKUP_REMOTE/$(basename "$DUMP")"
t "el manifest está también en el remoto" test -f "$BACKUP_REMOTE/$(basename "$MANIFEST")"
t "secrets está también en el remoto" [ "$(files_in "$BACKUP_REMOTE" 'secrets-????????.tar.age')" = 1 ]
t "el dump remoto es idéntico al local" cmp "$DUMP" "$BACKUP_REMOTE/$(basename "$DUMP")"
t "el manifest remoto es idéntico al local" cmp "$MANIFEST" "$BACKUP_REMOTE/$(basename "$MANIFEST")"
t "no quedan temporales en BACKUP_DIR" [ "$(files_in "$BACKUP_DIR" '*.tmp')" = 0 ]
t "se envió un latido de éxito" [ "$(hits /hc)" = 1 ]
t "no se envió latido de fallo" [ "$(hits /hc/fail)" = 0 ]

manifest_ok() {
  python3 -I - "$MANIFEST" "$DUMP" <<'PY'
import hashlib, json, os, re, sys
m = json.load(open(sys.argv[1])); dump = sys.argv[2]
assert set(m) == {"file", "sha256", "bytes", "started_at", "finished_at",
                  "app_version", "git_describe", "flyway_version"}, sorted(m)
assert m["file"] == os.path.basename(dump)
assert m["sha256"] == hashlib.sha256(open(dump, "rb").read()).hexdigest()
assert int(m["bytes"]) == os.path.getsize(dump)
iso = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$")
assert iso.match(m["started_at"]) and iso.match(m["finished_at"])
assert m["started_at"] <= m["finished_at"]
assert m["app_version"] == "1.2.3"
assert isinstance(m["git_describe"], str) and m["git_describe"]
assert str(m["flyway_version"]) == "39", m["flyway_version"]   # 40 está con success=false
PY
}
t "manifest: 8 campos, sha256/bytes correctos, fechas ISO, app_version y flyway_version=39" manifest_ok

age -d -i "$TMP/key.txt" -o "$TMP/plain.dump" "$DUMP" 2>/dev/null || true
docker exec -i "$CT" pg_restore --list < "$TMP/plain.dump" > "$TMP/toc.txt" 2>/dev/null || true
toc_has() { grep -q " TABLE public $1 " "$TMP/toc.txt" && grep -q " TABLE DATA public $1 " "$TMP/toc.txt"; }
for tbl in tenant course asset event; do
  t "age -d + pg_restore --list lista la tabla $tbl y sus datos" toc_has "$tbl"
done

secrets_ok() {
  local sf; sf="$(find "$BACKUP_DIR" -maxdepth 1 -name 'secrets-????????.tar.age' | head -n 1)"
  age -d -i "$TMP/key.txt" "$sf" | tar -tf - > "$TMP/secrets.lst" &&
    grep -q 'deploy_key$' "$TMP/secrets.lst" && grep -q '\.env$' "$TMP/secrets.lst"
}
t "secrets-*.tar.age se descifra y contiene .env y deploy_key" secrets_ok

# === 2. Volcado vacío por RLS (Review Focus 2) ===============================================
restore_into() { # restore_into <db> <dump>
  docker exec "$CT" psql -U aulas -d aulas -q -c "CREATE DATABASE $1" >/dev/null &&
    docker exec -i "$CT" pg_restore -U aulas -d "$1" --no-owner < "$2" >/dev/null 2>&1
}
counts() {
  DB="$1" psql_su 2>/dev/null "select (select count(*) from tenant)||','||(select count(*) from course)||','||(select count(*) from asset)||','||(select count(*) from event)"
}

restore_into restore_a "$TMP/plain.dump" || true
t "el dump de backup.sh restaura con filas (3 por tabla), no vacío" [ "$(counts restore_a)" = "3,3,3,3" ]

# Por qué se vuelca como `aulas`: pg_dump trabaja con row_security=off; un rol sin
# BYPASSRLS falla, y con --enable-row-security vuelca solo lo visible: cero filas.
if docker exec -i "$CT" pg_dump -U aulas_app -Fc aulas > "$TMP/app.dump" 2>/dev/null; then app_rc=0; else app_rc=$?; fi
t "pg_dump como aulas_app falla (RLS forzada); por eso se usa aulas" [ "$app_rc" != 0 ]
if docker exec -i "$CT" pg_dump -U aulas_app --enable-row-security -Fc aulas > "$TMP/app2.dump" 2>/dev/null; then
  restore_into restore_b "$TMP/app2.dump" || true
  t "pg_dump --enable-row-security como aulas_app restaura tablas SIN filas" [ "$(counts restore_b)" = "0,0,0,0" ]
else
  t "pg_dump --enable-row-security como aulas_app produce un volcado" false
fi

# === 3. Fallos (Review Focus 1) ============================================================
make_wrapper() { # make_wrapper <ruta> <código de salida tras cortar pg_dump>
  cat > "$1" <<WRAP
#!/usr/bin/env bash
if [ "\$1" = pg_dump ]; then
  docker exec -i $CT "\$@" | head -c 2000
  exit $2
fi
exec docker exec -i $CT "\$@"
WRAP
  chmod +x "$1"
}
make_wrapper "$TMP/pg-falla" 1       # pg_dump muere a mitad y devuelve error
make_wrapper "$TMP/pg-trunca" 0      # pg_dump entrega un archivo truncado y dice que fue bien

run_failure() { # run_failure <nombre> <PG_EXEC>
  local name="$1" pgx="$2" ok0 fail0 rc
  ok0="$(hits /hc)"; fail0="$(hits /hc/fail)"
  if PG_EXEC="$pgx" BACKUP_DIR="$TMP/f-$name" BACKUP_REMOTE="$TMP/f-remote-$name" \
       bash "$BIN/backup.sh" test >"$TMP/f-$name.out" 2>"$TMP/f-$name.err"; then rc=0; else rc=$?; fi
  t "[$name] sale distinto de 0" [ "$rc" != 0 ]
  t "[$name] no deja .dump.age" [ "$(files_in "$TMP/f-$name" '*.dump.age')" = 0 ]
  t "[$name] no deja archivos en BACKUP_DIR (ni .tmp)" [ "$(all_files_in "$TMP/f-$name")" = 0 ]
  t "[$name] no sube nada al remoto" [ "$(all_files_in "$TMP/f-remote-$name")" = 0 ]
  t "[$name] no envía el latido de éxito" [ "$(hits /hc)" = "$ok0" ]
  t "[$name] envía el latido de fallo" [ "$(hits /hc/fail)" = "$((fail0 + 1))" ]
}
run_failure contenedor-inexistente "docker exec -i av-bkp-no-existe"
run_failure pg_dump-falla-a-mitad "$TMP/pg-falla"
run_failure dump-truncado-con-exit-0 "$TMP/pg-trunca"

if AGE_RECIPIENT="" BACKUP_DIR="$TMP/f-sinclave" BACKUP_REMOTE="$TMP/f-remote-sinclave" \
     bash "$BIN/backup.sh" test >/dev/null 2>&1; then rc=0; else rc=$?; fi
t "sin AGE_RECIPIENT sale distinto de 0" [ "$rc" != 0 ]
t "sin AGE_RECIPIENT no deja dump ni sube nada" [ "$(all_files_in "$TMP/f-sinclave")$(all_files_in "$TMP/f-remote-sinclave")" = 00 ]

# === 4. Rotación local y secretos ===========================================================
sum_of() { cksum < "$1" 2>/dev/null || echo "sin-archivo"; }
SECRETS_REMOTE="$(find "$BACKUP_REMOTE" -maxdepth 1 -name 'secrets-????????.tar.age' | head -n 1)"
SECRETS_SUM1="$(sum_of "$SECRETS_REMOTE")"
sleep 1; run_backup test2
t "segundo respaldo sale con 0" [ "$LAST_RC" = 0 ]
t "KEEP_LOCAL=1: queda un solo dump local (el nuevo)" [ "$(files_in "$BACKUP_DIR" '*.dump.age')" = 1 ]
t "KEEP_LOCAL=1: el dump que queda es el nuevo" test -f "$LAST_OUT"
t "KEEP_LOCAL=1: el manifest del dump rotado también se borra" [ "$(files_in "$BACKUP_DIR" '*.manifest.json')" = 1 ]
t "el remoto conserva ambos dumps (el servidor no borra nada remoto)" [ "$(files_in "$BACKUP_REMOTE" '*.dump.age')" = 2 ]
t "el secrets remoto del día no se sobrescribe (Bucket Lock)" [ "$(sum_of "$SECRETS_REMOTE")" = "$SECRETS_SUM1" ]
sleep 1; run_backup pre-deploy-v1
PRE="$LAST_OUT"
# Restos (de más de una hora) de una ejecución anterior muerta por SIGKILL/reinicio: el volcado en
# claro (dot-file) no puede sobrevivir; los respaldos reales, los archivos que no son .tmp y los
# temporales recientes (un respaldo concurrente) no se tocan.
printf 'texto plano de una ejecucion muerta\n' > "$BACKUP_DIR/.20200101T000000Z-x.dump.tmp"
printf 'cifrado a medias\n' > "$BACKUP_DIR/.20200101T000000Z-x.dump.age.tmp"
printf 'ajeno\n' > "$BACKUP_DIR/.no-es-temporal"
printf 'de un respaldo concurrente\n' > "$BACKUP_DIR/.99990101T000000Z-vivo.dump.tmp"   # recién creado: está en uso
touch -t 202001010000 "$BACKUP_DIR/.20200101T000000Z-x.dump.tmp" "$BACKUP_DIR/.20200101T000000Z-x.dump.age.tmp"
PRE_SUM="$(sum_of "$PRE")"
sleep 1; run_backup test3
t "un .x.dump.tmp huérfano (volcado en claro) se borra al empezar el siguiente respaldo" test ! -e "$BACKUP_DIR/.20200101T000000Z-x.dump.tmp"
t "un .dump.age.tmp huérfano también se borra" test ! -e "$BACKUP_DIR/.20200101T000000Z-x.dump.age.tmp"
t "un dot-file que no es .tmp no se toca" test -f "$BACKUP_DIR/.no-es-temporal"
t "el dump pre-deploy real queda intacto tras la limpieza" [ "$(sum_of "$PRE")" = "$PRE_SUM" ]
t "un temporal reciente (de un respaldo concurrente) no se borra" test -f "$BACKUP_DIR/.99990101T000000Z-vivo.dump.tmp"
rm -f "$BACKUP_DIR/.no-es-temporal" "$BACKUP_DIR/.99990101T000000Z-vivo.dump.tmp"
t "pre-deploy-* no se rota al hacer un respaldo normal" test -f "$PRE"
t "tras pre-deploy y test3 quedan 2 dumps locales: pre-deploy y el último" [ "$(files_in "$BACKUP_DIR" '*.dump.age')" = 2 ]
t "el último respaldo normal está en local" test -f "$LAST_OUT"
t "no queda ningún .tmp en BACKUP_DIR" [ "$(files_in "$BACKUP_DIR" '*.tmp')" = 0 ]

# Rotación de pre-deploy-*: se conservan los KEEP_PREDEPLOY (3) más recientes, con su manifest.
: > "$BACKUP_DIR/20200101T000001Z-pre-deploy-va.dump.age"
: > "$BACKUP_DIR/20200101T000001Z-pre-deploy-va.manifest.json"
: > "$BACKUP_DIR/20200102T000001Z-pre-deploy-vb.dump.age"
: > "$BACKUP_DIR/20200103T000001Z-pre-deploy-vc.dump.age"
OLDEST_PRE="$(ls -1 "$BACKUP_DIR" | grep -E '^2020.*-pre-deploy-.*\.dump\.age$' | LC_ALL=C sort | head -n 1)"
sleep 1; run_backup pre-deploy-v2
t "[rotación pre-deploy] sale con 0" [ "$LAST_RC" = 0 ]
t "[rotación pre-deploy] quedan 3 pre-deploy locales" [ "$(files_in "$BACKUP_DIR" '*-pre-deploy-*.dump.age')" = 3 ]
t "[rotación pre-deploy] se borra el más antiguo" test ! -e "$BACKUP_DIR/$OLDEST_PRE"
t "[rotación pre-deploy] y su manifest" test ! -e "$BACKUP_DIR/${OLDEST_PRE%.dump.age}.manifest.json"
t "[rotación pre-deploy] el nuevo y el anterior real se conservan" test -f "$LAST_OUT" -a -f "$PRE"
t "[rotación pre-deploy] el respaldo normal no se toca" [ "$(files_in "$BACKUP_DIR" '*Z-test3.dump.age')" = 1 ]
rm -f "$BACKUP_DIR"/2020*-pre-deploy-*

# Candado: con otro respaldo en curso, el segundo espera y, pasado BACKUP_LOCK_WAIT, falla sin escribir nada.
ok0="$(hits /hc)"; fail0="$(hits /hc/fail)"; n0="$(files_in "$BACKUP_DIR" '*.dump.age')"
flock "$BACKUP_LOCK_FILE" sleep 5 &
LOCK_PID=$!
sleep 0.5
if BACKUP_LOCK_WAIT=1 bash "$BIN/backup.sh" bloqueado >/dev/null 2>"$TMP/lock.err"; then rc=0; else rc=$?; fi
t "[candado] con otro respaldo en curso sale distinto de 0" [ "$rc" != 0 ]
t "[candado] el mensaje explica que otro respaldo sigue en curso" grep -q 'otro respaldo sigue en curso' "$TMP/lock.err"
t "[candado] no escribe ningún dump" [ "$(files_in "$BACKUP_DIR" '*.dump.age')" = "$n0" ]
t "[candado] envía el latido de fallo" [ "$(hits /hc/fail)" = "$((fail0 + 1))" ]
t "[candado] no envía el de éxito" [ "$(hits /hc)" = "$ok0" ]
wait "$LOCK_PID" || true
run_backup tras-candado
t "[candado] liberado, el siguiente respaldo sale con 0" [ "$LAST_RC" = 0 ]

# Aviso de tamaño: un dump nuevo de menos de la mitad que el anterior se avisa (sin fallar).
# (con la fecha de ahora: es «el anterior», el más reciente, y la rotación de KEEP_LOCAL=1 lo borra, no al nuevo)
sleep 1; GRANDE="$BACKUP_DIR/$(date -u +%Y%m%dT%H%M%SZ)-grande.dump.age"
truncate -s 100M "$GRANDE"
sleep 1; run_backup test-pequeno
t "[tamaño] un dump mucho menor que el anterior no falla" [ "$LAST_RC" = 0 ]
t "[tamaño] avisa de que ocupa menos de la mitad" grep -q 'menos de la mitad que el anterior' "$TMP/backup.err"
t "[tamaño] el dump nuevo se conserva en local" test -f "$LAST_OUT"
rm -f "$GRANDE"

# Espacio libre: si el anterior pide más sitio del que hay, se aborta antes de volcar.
GOOD_OUT="$LAST_OUT"   # el último respaldo bueno: la sección 5 lo restaura
truncate -s 4T "$BACKUP_DIR/29990101T000000Z-enorme.dump.age"
fail0="$(hits /hc/fail)"
sleep 1; run_backup sin-espacio
t "[espacio] sin sitio para el volcado sale distinto de 0" [ "$LAST_RC" != 0 ]
t "[espacio] el mensaje habla de espacio insuficiente" grep -q 'espacio insuficiente' "$TMP/backup.err"
t "[espacio] no deja temporales" [ "$(files_in "$BACKUP_DIR" '*.tmp')" = 0 ]
t "[espacio] envía el latido de fallo" [ "$(hits /hc/fail)" = "$((fail0 + 1))" ]
rm -f "$BACKUP_DIR/29990101T000000Z-enorme.dump.age"
LAST_OUT="$GOOD_OUT"

# === 5. restore.sh (Task 2) =================================================================
# Cada ejecución usa su propio TMPDIR para comprobar que no quedan temporales (la identidad
# de age leída de stdin vive en un 0600 y se borra al salir).
KEY="$TMP/key.txt"
RESTORE_LAST="$LAST_OUT"                       # último respaldo normal, aún en local
FIRST_NAME="$(basename "$DUMP")"               # el primero: rotado en local, solo en el remoto
PG_LOG="$TMP/pg-calls.log"; : > "$PG_LOG"
cat > "$TMP/pg-log" <<WRAP
#!/usr/bin/env bash
printf '%s\n' "\$*" >> "$PG_LOG"
exec docker exec -i $CT "\$@"
WRAP
chmod +x "$TMP/pg-log"

RID="$KEY"   # AGE_IDENTITY_FILE de cada ejecución; vacío = la identidad llega por stdin
run_restore() { # run_restore <tmpdir> <stdin-file> <args...>   (PG_EXEC heredado)
  local tdir="$1" in="$2"; shift 2
  mkdir -p "$tdir"
  if AGE_IDENTITY_FILE="$RID" TMPDIR="$tdir" bash "$BIN/restore.sh" "$@" < "$in" >"$TMP/restore.out" 2>"$TMP/restore.err"; then RRC=0; else RRC=$?; fi
}
no_db() { ! db_exists "$1"; }
db_exists() { [ "$(docker exec "$CT" psql -U aulas -d postgres -Atc "select count(*) from pg_database where datname like '$1'")" != 0 ]; }
old_dbs() { docker exec "$CT" psql -U aulas -d postgres -Atc "select datname from pg_database where datname like 'aulas\_old\_%'"; }
cnt() { DB="$2" psql_su "select count(*) from $1"; }

# Marca en «producción» para distinguir lo restaurado de lo que había (el dump no la tiene).
DB=aulas psql_su "insert into tenant values (99, 99)" >/dev/null

# (a) confirmación incorrecta: sale != 0 y no cambia nada
run_restore "$TMP/rt-a1" /dev/null "$RESTORE_LAST" --yes-database otra
t "restore.sh con --yes-database incorrecto sale != 0" [ "$RRC" != 0 ]
t "...por la confirmación, no por otra causa" grep -q 'confirmación incorrecta' "$TMP/restore.err"
run_restore "$TMP/rt-a2" /dev/null "$RESTORE_LAST"
t "restore.sh sin confirmación (sin tty ni stdin) sale != 0" [ "$RRC" != 0 ]
t "...por la confirmación, no por otra causa" grep -q 'confirmación incorrecta' "$TMP/restore.err"
echo prod > "$TMP/typed-prod"
run_restore "$TMP/rt-a3" "$TMP/typed-prod" "$RESTORE_LAST"
t "restore.sh con el nombre de base mal escrito sale != 0" [ "$RRC" != 0 ]
t "...por la confirmación, no por otra causa" grep -q 'confirmación incorrecta' "$TMP/restore.err"
t "tras confirmación incorrecta, aulas conserva su marca (4 tenants)" [ "$(cnt tenant aulas)" = 4 ]
t "tras confirmación incorrecta no hay aulas_old_*" [ -z "$(old_dbs)" ]
t "tras confirmación incorrecta no hay base temporal" no_db 'aulas\_restoring'

# (a2) identidad equivocada: falla al descifrar, antes de tocar nada
age-keygen -o "$TMP/otra-key.txt" >/dev/null 2>&1
RID="$TMP/otra-key.txt" run_restore "$TMP/rt-a4" /dev/null "$RESTORE_LAST" --yes-database aulas
t "restore.sh con otra identidad de age sale != 0" [ "$RRC" != 0 ]
t "...por no poder descifrar" grep -q 'no se pudo descifrar' "$TMP/restore.err"
t "...y aulas sigue intacta (marca presente)" [ "$(cnt tenant aulas)" = 4 ]
t "...sin aulas_old_*" [ -z "$(old_dbs)" ]
t "...sin base temporal" no_db 'aulas\_restoring'
t "...ni volcado temporal en el contenedor" [ -z "$(docker exec "$CT" sh -c 'ls /tmp/av-restore-* 2>/dev/null')" ]
t "...ni temporales en TMPDIR" [ -z "$(find "$TMP/rt-a4" -mindepth 1)" ]

# (a3) el segundo renombrado falla: nunca se queda sin `aulas`, y la copia restaurada se conserva
cat > "$TMP/pg-falla-swap" <<WRAP
#!/usr/bin/env bash
# El SQL de cambio de nombres va por stdin a psql: se sabotea el segundo ALTER (renombra a
# una base que ya existe). El resto de invocaciones pasan tal cual (pg_restore lee un archivo).
if [ "\$1" = psql ]; then
  sed 's/RENAME TO aulas;/RENAME TO postgres;/' | docker exec -i $CT "\$@"
  exit "\${PIPESTATUS[1]}"
fi
exec docker exec -i $CT "\$@"
WRAP
chmod +x "$TMP/pg-falla-swap"
PG_EXEC="$TMP/pg-falla-swap" run_restore "$TMP/rt-a5" /dev/null "$RESTORE_LAST" --yes-database aulas
t "restore.sh con el segundo renombrado roto sale != 0" [ "$RRC" != 0 ]
t "...aulas existe y conserva sus datos originales (marca)" [ "$(cnt tenant aulas)" = 4 ]
t "...no queda aulas_old_*" [ -z "$(old_dbs)" ]
t "...se conserva la copia restaurada aulas_restoring" db_exists 'aulas\_restoring'
t "...aulas admite conexiones otra vez" [ "$(docker exec "$CT" psql -U aulas -d postgres -Atc "select count(*) from pg_database where datname like 'aulas%' and not datallowconn")" = 0 ]
t "...falló realmente en el cambio de nombres" grep -q 'el cambio de nombres no terminó' "$TMP/restore.err"
t "...imprime cómo terminar a mano" grep -q 'ALTER DATABASE aulas_restoring RENAME TO aulas' "$TMP/restore.err"

# (b) restauración real desde un archivo local, identidad por stdin, con registro de las llamadas a pg
# Una sesión abierta a `aulas` y un «pool» que reconecta sin parar mientras se restaura (STOP_SERVICES=0).
docker exec -d "$CT" psql -U aulas -d aulas -c 'select pg_sleep(300)'
( while :; do docker exec "$CT" psql -U aulas -d aulas -qAtc 'select pg_sleep(0.2)' >/dev/null 2>&1 || sleep 0.1; done ) &
POOL_PID=$!
sleep 1
RID="" PG_EXEC="$TMP/pg-log" run_restore "$TMP/rt-b" "$KEY" "$RESTORE_LAST" --yes-database aulas
kill "$POOL_PID" 2>/dev/null || true; wait "$POOL_PID" 2>/dev/null || true; POOL_PID=""
t "con sesión abierta y pool reconectando, la restauración sale con 0" [ "$RRC" = 0 ]
t "ninguna base aulas* quedó con las conexiones cerradas" [ "$(docker exec "$CT" psql -U aulas -d postgres -Atc "select count(*) from pg_database where datname like 'aulas%' and not datallowconn")" = 0 ]
t "restore.sh <ruta> --yes-database aulas (identidad por stdin) sale con 0" [ "$RRC" = 0 ]
t "queda una base aulas_old_<fecha>" [ "$(old_dbs | wc -l | tr -d ' ')" = 1 ]
t "aulas_old_* conserva el estado previo (marca incluida)" [ "$(cnt tenant "$(old_dbs | head -n 1)")" = 4 ]
t "aulas tiene los recuentos del fixture (3,3,3,3), sin la marca" [ "$(counts aulas)" = "3,3,3,3" ]
t "aulas pertenece al rol aulas" [ "$(docker exec "$CT" psql -U aulas -d postgres -Atc "select pg_get_userbyid(datdba) from pg_database where datname='aulas'")" = aulas ]
t "no queda la base temporal de restauración" no_db 'aulas\_restoring'
t "pg_restore se lanzó con -j 4 y sobre un archivo (no por stdin)" grep -Eq 'pg_restore .*-j 4 .*/tmp/av-restore-[^ ]+\.dump$' "$PG_LOG"
t "pg_restore usó --no-owner --role=aulas" grep -Eq 'pg_restore .*--no-owner --role=aulas' "$PG_LOG"
t "el volcado temporal ya no existe dentro del contenedor" [ -z "$(docker exec "$CT" sh -c 'ls /tmp/av-restore-* 2>/dev/null')" ]
t "no quedan temporales (ni la identidad) en TMPDIR" [ -z "$(find "$TMP/rt-b" -mindepth 1 2>/dev/null)" ]
t "imprime app_version del manifest" grep -qx 'app_version=1.2.3' "$TMP/restore.out"
t "imprime flyway_version del manifest" grep -qx 'flyway_version=39' "$TMP/restore.out"

# (b2) por nombre remoto (el primer dump ya no está en local), confirmación escrita, segunda vez el mismo día
echo aulas > "$TMP/typed-aulas"
( cd "$TMP" && run_restore "$TMP/rt-b2" "$TMP/typed-aulas" "$FIRST_NAME" && echo "$RRC" > "$TMP/rrc" ) || true
RRC="$(cat "$TMP/rrc")"
t "restore.sh <nombre-remoto> con el nombre escrito a mano sale con 0" [ "$RRC" = 0 ]
t "segunda restauración el mismo día: dos aulas_old_*, sin colisión" [ "$(old_dbs | wc -l | tr -d ' ')" = 2 ]
t "tras la restauración remota, aulas vuelve a 3,3,3,3" [ "$(counts aulas)" = "3,3,3,3" ]
run_restore "$TMP/rt-b3" /dev/null nada.dump.age --yes-database aulas
t "un nombre remoto inexistente sale != 0" [ "$RRC" != 0 ]
t "...por no poder descargarlo" grep -q 'no se pudo descargar' "$TMP/restore.err"

# (c) restore-check
export AGE_IDENTITY_FILE="$KEY"
export HC_RESTORECHECK_URL="http://127.0.0.1:$PORT/rc"
rc_run() { # rc_run <args...>
  if TMPDIR="$TMP/rt-c" bash "$BIN/restore-check.sh" "$@" >"$TMP/rc.out" 2>"$TMP/rc.err" </dev/null; then CRC=0; else CRC=$?; fi
}
mkdir -p "$TMP/rt-c"
rc_run
t "restore-check.sh (último dump de BACKUP_DIR) sale con 0" [ "$CRC" = 0 ]
t "restore-check.sh no deja aulas_restorecheck" no_db 'aulas\_restorecheck'
t "restore-check.sh no deja temporales" [ -z "$(find "$TMP/rt-c" -mindepth 1)" ]
t "restore-check.sh envía el latido de éxito" [ "$(hits /rc)" = 1 ]
t "restore-check.sh no envía latido de fallo" [ "$(hits /rc/fail)" = 0 ]
t "restore-check.sh no tocó aulas" [ "$(counts aulas)" = "3,3,3,3" ]

# (d) un dump sin filas de event mientras producción las tiene: debe fallar
t "preparación: noevent_src se restaura desde el dump" restore_into noevent_src "$TMP/plain.dump"
DB=noevent_src psql_su "truncate event" >/dev/null
t "preparación: noevent_src tiene event vacía y tenant con filas" [ "$(counts noevent_src)" = "3,3,3,0" ]
mkdir -p "$TMP/bk-noevent"
docker exec -i "$CT" pg_dump -U aulas -Fc noevent_src | age -r "$AGE_RECIPIENT" -o "$TMP/bk-noevent/20990101T000000Z-noevent.dump.age"
BACKUP_DIR="$TMP/bk-noevent" BACKUP_REMOTE="" rc_run
t "restore-check.sh con un dump sin filas de event sale != 0" [ "$CRC" != 0 ]
t "...y dice qué tabla falló" grep -q 'la tabla event tiene' "$TMP/rc.err"
t "...y tampoco deja aulas_restorecheck" no_db 'aulas\_restorecheck'
t "...y envía el latido de fallo" [ "$(hits /rc/fail)" = 1 ]

# (e) versión restaurada mayor que la de producción: debe fallar
DB=aulas psql_su "update flyway_schema_history set success = false where version = '39'" >/dev/null
rc_run
t "restore-check.sh con max(version) restaurado > producción sale != 0" [ "$CRC" != 0 ]
t "...por la versión" grep -q 'es mayor que la de producción' "$TMP/rc.err"
t "...y no deja aulas_restorecheck" no_db 'aulas\_restorecheck'
DB=aulas psql_su "update flyway_schema_history set success = true where version = '39'" >/dev/null

# (f) sin identidad: falla limpio
if env -u AGE_IDENTITY_FILE bash "$BIN/restore-check.sh" >/dev/null 2>&1 </dev/null; then rc=0; else rc=$?; fi
t "restore-check.sh sin identidad age (stdin vacío) sale != 0" [ "$rc" != 0 ]
t "...por falta de identidad" bash -c 'env -u AGE_IDENTITY_FILE bash "$0" 2>&1 </dev/null | grep -q "ninguna identidad"' "$BIN/restore-check.sh"
t "...y sin dejar aulas_restorecheck" no_db 'aulas\_restorecheck'

# === 6. Segundo destinatario age para la verificación (Task 3) =============================
# El dump se cifra a AGE_RECIPIENT (clave del usuario) y, si existe, a AGE_RECIPIENT_CHECK (clave
# del servidor para restore-check.sh). Los secretos SOLO a AGE_RECIPIENT: llevan SETTINGS_MASTER_KEY.
age-keygen -o "$TMP/check-key.txt" >/dev/null 2>&1
AGE_RECIPIENT_CHECK="$(age-keygen -y "$TMP/check-key.txt")"
if AGE_RECIPIENT_CHECK="$AGE_RECIPIENT_CHECK" BACKUP_DIR="$TMP/bk-two" BACKUP_REMOTE="" \
     bash "$BIN/backup.sh" two >"$TMP/two.out" 2>"$TMP/two.err"; then rc=0; else rc=$?; fi
TWO_DUMP="$(cat "$TMP/two.out")"
TWO_SECRETS="$(find "$TMP/bk-two" -maxdepth 1 -name 'secrets-????????.tar.age' | head -n 1)"
t "con AGE_RECIPIENT_CHECK backup.sh sale con 0" [ "$rc" = 0 ]
t "el dump se descifra con la clave del usuario" age -d -i "$TMP/key.txt" -o "$TMP/two-user.dump" "$TWO_DUMP"
t "el dump se descifra con la clave de verificación" age -d -i "$TMP/check-key.txt" -o "$TMP/two-check.dump" "$TWO_DUMP"
t "...y ambos descifrados son idénticos y no vacíos" bash -c 'test -s "$0" && cmp "$0" "$1"' "$TMP/two-user.dump" "$TMP/two-check.dump"
t "los secretos se descifran con la clave del usuario" bash -c 'age -d -i "$0" "$1" | tar -tf - | grep -q "\.env$"' "$TMP/key.txt" "$TWO_SECRETS"
if age -d -i "$TMP/check-key.txt" "$TWO_SECRETS" >/dev/null 2>&1; then rc=0; else rc=$?; fi
t "los secretos NO se descifran con la clave de verificación" [ "$rc" != 0 ]
if age -d -i "$TMP/check-key.txt" "$DUMP" >/dev/null 2>&1; then rc=0; else rc=$?; fi
t "sin AGE_RECIPIENT_CHECK el dump solo es para la clave del usuario (comportamiento intacto)" [ "$rc" != 0 ]
t "restore-check.sh descifra con la clave de verificación (como en cron)" \
  env AGE_IDENTITY_FILE="$TMP/check-key.txt" BACKUP_DIR="$TMP/bk-two" BACKUP_REMOTE="" HC_RESTORECHECK_URL="" \
  TMPDIR="$TMP/rt-c" bash "$BIN/restore-check.sh" </dev/null
t "...y no deja aulas_restorecheck" no_db 'aulas\_restorecheck'

# === 7. status.sh (Task 3) ===================================================================
export HC_STATUS_URL="http://127.0.0.1:$PORT/st"
run_status() { # run_status <BACKUP_DIR> [VAR=valor...]
  local bdir="$1"; shift
  # RECLAIM_LIMIT_GB enorme por defecto: lo recuperable del Docker real del anfitrión no debe influir.
  if env BACKUP_DIR="$bdir" RECLAIM_LIMIT_GB=1000000 "$@" bash "$BIN/status.sh" >"$TMP/status.out" 2>"$TMP/status.err" </dev/null; then SRC=0; else SRC=$?; fi
}
age_manifests() { # age_manifests <dir> <horas>: reescribe finished_at de cada manifest a «ahora - horas»
  python3 -I - "$1" "$2" <<'PY'
import datetime, glob, json, os, sys
d, h = sys.argv[1], float(sys.argv[2])
ts = (datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(hours=h)).strftime("%Y-%m-%dT%H:%M:%SZ")
for f in glob.glob(os.path.join(d, "*.manifest.json")):
    m = json.load(open(f)); m["finished_at"] = ts
    json.dump(m, open(f, "w"))
PY
}
copy_backups() { rm -rf "$2"; cp -R "$1" "$2"; }
st0="$(hits /st)"; sf0="$(hits /st/fail)"
run_status "$BACKUP_DIR" DF_LIMIT_PCT=100
t "status.sh con un respaldo reciente sale con 0" [ "$SRC" = 0 ]
t "...envía el latido de éxito" [ "$(hits /st)" = "$((st0 + 1))" ]
t "...y ningún latido de fallo" [ "$(hits /st/fail)" = "$sf0" ]
t "...imprime APP_VERSION" grep -q 'APP_VERSION=1.2.3' "$TMP/status.out"
t "...imprime la versión de Flyway" grep -q 'flyway_version=39' "$TMP/status.out"
t "...imprime df /" grep -qi 'df /' "$TMP/status.out"
t "...imprime la edad del último respaldo correcto" grep -q 'ultimo_respaldo_edad_h=' "$TMP/status.out"
t "...imprime git describe" grep -q 'git_describe=' "$TMP/status.out"
t "...imprime la versión de runc" grep -q 'runc' "$TMP/status.out"

copy_backups "$BACKUP_DIR" "$TMP/bk-old"; age_manifests "$TMP/bk-old" 10
st0="$(hits /st)"; sf0="$(hits /st/fail)"
run_status "$TMP/bk-old" DF_LIMIT_PCT=100
t "status.sh con el último respaldo de hace 10 h sale con 1" [ "$SRC" = 1 ]
t "...avisa que el respaldo es antiguo" grep -q 'más de 8 h' "$TMP/status.err"
t "...envía el latido de fallo" [ "$(hits /st/fail)" = "$((sf0 + 1))" ]
t "...y no el de éxito" [ "$(hits /st)" = "$st0" ]

copy_backups "$BACKUP_DIR" "$TMP/bk-7h"; age_manifests "$TMP/bk-7h" 7
run_status "$TMP/bk-7h" DF_LIMIT_PCT=100
t "status.sh con el último respaldo de hace 7 h (< 8 h) sale con 0" [ "$SRC" = 0 ]

t "preparación: df / usa más del 0 %" bash -c '[ "$(df -P / | awk "NR==2 {gsub(\"%\", \"\", \$5); print \$5}")" -gt 0 ]'
st0="$(hits /st)"; sf0="$(hits /st/fail)"
run_status "$BACKUP_DIR" DF_LIMIT_PCT=0
t "status.sh con df / por encima del límite sale con 1" [ "$SRC" = 1 ]
t "...avisa del disco" grep -q 'df /' "$TMP/status.err"
t "...envía el latido de fallo" [ "$(hits /st/fail)" = "$((sf0 + 1))" ]
t "...y no el de éxito" [ "$(hits /st)" = "$st0" ]

# --- espacio recuperable de docker system df (docker de mentira solo para esa consulta) ---
mkdir -p "$TMP/stub-df"
REAL_DOCKER="$(command -v docker)"
cat > "$TMP/stub-df/docker" <<STUB
#!/usr/bin/env bash
if [ "\$1 \$2 \$3" = "system df --format" ]; then
  [ -z "\${STUB_DF_FAIL:-}" ] || exit 1
  printf '%b' "\${STUB_DF:-}"
  exit 0
fi
exec "$REAL_DOCKER" "\$@"
STUB
chmod +x "$TMP/stub-df/docker"
run_reclaim() { # run_reclaim <STUB_DF> [VAR=valor...]
  local out="$1"; shift
  run_status "$BACKUP_DIR" DF_LIMIT_PCT=100 PATH="$TMP/stub-df:$PATH" STUB_DF="$out" RECLAIM_LIMIT_GB=5 "$@"
}
st0="$(hits /st)"; sf0="$(hits /st/fail)"
run_reclaim '6.2GB (31%)\n1GB (10%)\n0B\n'
t "docker: 7.2 GB recuperables (> 5 GB) -> status.sh sale con 1" [ "$SRC" = 1 ]
t "...avisa de los GB recuperables" grep -q 'recuperables' "$TMP/status.err"
t "...envía el latido de fallo" [ "$(hits /st/fail)" = "$((sf0 + 1))" ]
t "...y no el de éxito" [ "$(hits /st)" = "$st0" ]
run_reclaim '4.5GB (10%)\n600MB (5%)\n'
t "docker: 4.5 GB + 600 MB suman 5.1 GB (> 5 GB) -> sale con 1" [ "$SRC" = 1 ]
run_reclaim '2TB (50%)\n'
t "docker: 2 TB recuperables -> sale con 1" [ "$SRC" = 1 ]
run_reclaim '1.2GB (30%)\n800MB (10%)\n900kB\n12B\n'
t "docker: 2 GB recuperables (< 5 GB) -> status.sh sale con 0" [ "$SRC" = 0 ]
t "...y no avisa de recuperables" bash -c '! grep -q recuperables "$0"' "$TMP/status.err"
run_reclaim '2GB (50%)\n' RECLAIM_LIMIT_GB=1
t "RECLAIM_LIMIT_GB=1 con 2 GB recuperables sale con 1" [ "$SRC" = 1 ]
run_reclaim '2GB (50%)\n' RECLAIM_LIMIT_GB=2
t "el límite es estricto: exactamente 2 GB con RECLAIM_LIMIT_GB=2 sale con 0" [ "$SRC" = 0 ]
run_reclaim 'esto no es un tamaño\n'
t "docker: salida ininteligible no tumba status.sh (sale con 0)" [ "$SRC" = 0 ]
t "...ni da falsa alarma, pero deja un aviso" grep -q 'aviso: no se pudo leer el espacio recuperable' "$TMP/status.err"
run_reclaim ''
t "docker: salida vacía sale con 0 y avisa" bash -c '[ "$1" = 0 ] && grep -q "aviso: no se pudo leer el espacio recuperable" "$2"' _ "$SRC" "$TMP/status.err"
run_reclaim '' STUB_DF_FAIL=1
t "docker system df falla: sale con 0 y avisa" bash -c '[ "$1" = 0 ] && grep -q "aviso: no se pudo leer el espacio recuperable" "$2"' _ "$SRC" "$TMP/status.err"

mkdir -p "$TMP/bk-vacio"
run_status "$TMP/bk-vacio" DF_LIMIT_PCT=100
t "status.sh sin ningún respaldo sale con 1" [ "$SRC" = 1 ]
t "...lo dice" grep -q 'ningún respaldo correcto' "$TMP/status.err"
copy_backups "$BACKUP_DIR" "$TMP/bk-sindump"; rm -f "$TMP"/bk-sindump/*.dump.age
run_status "$TMP/bk-sindump" DF_LIMIT_PCT=100
t "un manifest sin su dump no cuenta como respaldo correcto" [ "$SRC" = 1 ]

# === 8. install-cron.sh (Task 3) =============================================================
CRON_FILE="$TMP/cron.d/aulasvirtuales"
: > "$TMP/env-default"
inst() { CRON_FILE="$CRON_FILE" BACKUP_ENV_FILE="$TMP/env-default" bash "$BIN/install-cron.sh" >"$TMP/inst.out" 2>"$TMP/inst.err"; }
t "install-cron.sh escribe el archivo de cron" inst
t "el archivo existe" test -f "$CRON_FILE"
cp "$CRON_FILE" "$TMP/cron.first"
t "install-cron.sh es idempotente: la segunda ejecución deja el mismo archivo" bash -c 'bash "$0" >/dev/null 2>&1 && cmp "$1" "$2"' "$BIN/install-cron.sh" "$CRON_FILE" "$TMP/cron.first"
cron_has() { grep -Eq -- "$1" "$CRON_FILE"; }
t "respaldo cada 6 h en el minuto 17, como root" cron_has '^17 \*/6 \* \* \* root .*/backup\.sh scheduled'
t "restore-check los domingos a las 03:30" cron_has '^30 3 \* \* 0 root .*/restore-check\.sh'
t "restore-check usa la identidad de verificación del servidor" cron_has '^30 3 .*AGE_IDENTITY_FILE=/etc/aulasvirtuales/age-check\.key .*restore-check\.sh'
t "status diario a las 07:00" cron_has '^0 7 \* \* \* root .*/status\.sh'
t "limpieza semanal de imágenes conservando las tres últimas aulasvirtuales/backend" \
  cron_has '^[0-9]+ [0-9]+ \* \* [0-6] root .*docker image prune.*aulasvirtuales/backend.*tail -n \+4'
t "la limpieza redirige TODOS sus comandos al log (entre llaves)" cron_has '^[0-9]+ [0-9]+ .* root .*\{ docker image prune .*docker rmi \|\| true; \} >> '
t "las cuatro tareas cargan /etc/default/aulasvirtuales-backup" bash -c '[ "$(grep -c "^[0-9].* root " "$0")" = 4 ]' "$CRON_FILE"
sed "s#$TMP/env-default#/etc/default/aulasvirtuales-backup#g" "$CRON_FILE" > "$TMP/cron.default"
t "...desde /etc/default/aulasvirtuales-backup por defecto" bash -c '[ "$(grep "^[0-9].* root " "$0" | grep -c "/etc/default/aulasvirtuales-backup")" = 4 ]' "$TMP/cron.default"
t "el archivo de cron termina en salto de línea" bash -c '[ -z "$(tail -c 1 "$0")" ]' "$CRON_FILE"
t "no contiene claves (AGE-SECRET-KEY)" bash -c '! grep -q "AGE-SECRET-KEY" "$0"' "$CRON_FILE"
t "permisos 644" bash -c '[ "$(find "$0" -perm 644 | wc -l | tr -d " ")" = 1 ]' "$CRON_FILE"
t "no quedan temporales junto al archivo de cron" [ "$(find "$TMP/cron.d" -type f | wc -l | tr -d ' ')" = 1 ]
cron_cmd() { grep -E "$1" "$CRON_FILE" | head -n 1 | cut -d' ' -f7-; }
for pat in 'backup\.sh scheduled' 'restore-check\.sh' 'status\.sh' 'docker image prune'; do
  t "sintaxis bash válida del comando: $pat" bash -c 'cmd="$(grep -E "$1" "$2" | head -n 1 | cut -d" " -f7-)"; [ -n "$cmd" ] && bash -n -c "$cmd"' _ "$pat" "$CRON_FILE"
done
# La limpieza de verdad, con un docker de mentira: 5 imágenes (la más nueva primero) -> se borran las 2 más viejas.
mkdir -p "$TMP/stub"
cat > "$TMP/stub/docker" <<'STUB'
#!/usr/bin/env bash
echo "$*" >> "$STUB_LOG"
case "$1" in
  images) printf 'aulasvirtuales/backend:v5\naulasvirtuales/backend:v4\naulasvirtuales/backend:v3\n<none>:<none>\naulasvirtuales/backend:v2\naulasvirtuales/backend:v1\n' ;;
esac
STUB
chmod +x "$TMP/stub/docker"
: > "$TMP/stub.log"
PRUNE_CMD="$(grep -E 'docker image prune' "$CRON_FILE" | head -n 1 | cut -d' ' -f7-)"
PATH="$TMP/stub:$PATH" STUB_LOG="$TMP/stub.log" bash -c "$PRUNE_CMD" >/dev/null 2>&1 || true
t "la limpieza hace docker image prune" grep -q '^image prune' "$TMP/stub.log"
t "la limpieza borra las imágenes backend más viejas (v2 y v1)" bash -c 'grep -q "^rmi aulasvirtuales/backend:v2$" "$0" && grep -q "^rmi aulasvirtuales/backend:v1$" "$0"' "$TMP/stub.log"
t "la limpieza conserva las tres últimas (v5, v4, v3) y no toca <none>" bash -c '! grep -E "^rmi .*(v5|v4|v3|none)" "$0"' "$TMP/stub.log"

for f in status.sh install-cron.sh; do
  t "bash -n $f" bash -n "$BIN/$f"
done
for f in restore.sh restore-check.sh lib/restore-lib.sh; do
  t "bash -n $f" bash -n "$BIN/$f"
done

echo
echo "Resultado: $PASS PASS, $FAILS FAIL"
[ "$FAILS" = 0 ]
