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
cleanup() {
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
sleep 1; run_backup test3
t "pre-deploy-* no se rota al hacer un respaldo normal" test -f "$PRE"
t "tras pre-deploy y test3 quedan 2 dumps locales: pre-deploy y el último" [ "$(files_in "$BACKUP_DIR" '*.dump.age')" = 2 ]
t "el último respaldo normal está en local" test -f "$LAST_OUT"
t "no queda ningún .tmp en BACKUP_DIR" [ "$(files_in "$BACKUP_DIR" '*.tmp')" = 0 ]

echo
echo "Resultado: $PASS PASS, $FAILS FAIL"
[ "$FAILS" = 0 ]
