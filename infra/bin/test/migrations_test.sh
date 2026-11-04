#!/usr/bin/env bash
# Pruebas de lib/migrations.sh (breaking_pending y ayudantes). No necesita Docker ni red:
#   bash infra/bin/test/migrations_test.sh
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BIN="$(dirname "$HERE")"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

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

# bp <dir> <applied>: salida de breaking_pending en una línea separada por espacios.
bp() { bash -c 'source "$1/lib/migrations.sh"; breaking_pending "$2" "$3"' _ "$BIN" "$1" "$2" | tr '\n' ' ' | sed 's/ $//'; }
is() { [ "$(bp "$2" "$3")" = "$1" ]; } # is <esperado> <dir> <applied>

mk() { # mk <dir> <archivo> <contenido con \n>
  mkdir -p "$1"
  printf -- "$3" > "$1/$2"
}

# --- fixtures -----------------------------------------------------------------------------
D="$TMP/m"
mk "$D" V1__init.sql             'CREATE TABLE a();\n'
mk "$D" V39__event_meeting.sql   'ALTER TABLE a ADD COLUMN x int;\n'
mk "$D" V40__aditiva.sql         '-- compat: additive\nALTER TABLE a ADD COLUMN y int;\n'
mk "$D" V41__sin_cabecera.sql    'ALTER TABLE a DROP COLUMN x;\n'
mk "$D" V42__rompe.sql           '-- compat: breaking\nALTER TABLE a DROP COLUMN y;\n'
mk "$D" V43__otra_aditiva.sql    '-- compat: additive\nCREATE TABLE b();\n'
mk "$D" V44__crlf.sql            '-- compat: additive\r\nCREATE TABLE c();\r\n'
mk "$D" V45__cabecera_segunda.sql '\n-- compat: additive\nCREATE TABLE d();\n'
mk "$D" V46__mayuscula.sql       '-- compat: Additive\nCREATE TABLE e();\n'
mk "$D" V47__sin_espacio.sql     '--compat: additive\nCREATE TABLE f();\n'
mk "$D" V100__tres_cifras.sql    '-- compat: breaking\nDROP TABLE a;\n'
mk "$D" V9__vieja.sql            'CREATE TABLE z();\n'
mk "$D" README.txt               'no es una migración\n'

# --- casos del brief --------------------------------------------------------------------------
mkdir -p "$TMP/c1" "$TMP/c2" "$TMP/c3" "$TMP/c4"
mk "$TMP/c1" V40__a.sql '-- compat: additive\nSELECT 1;\n'
t "V40 aditiva con applied=39 -> vacío" is "" "$TMP/c1" 39
mk "$TMP/c2" V41__a.sql 'SELECT 1;\n'
t "V41 sin cabecera con applied=40 -> la lista" is "V41__a.sql" "$TMP/c2" 40
mk "$TMP/c3" V42__a.sql '-- compat: breaking\nSELECT 1;\n'
t "V42 breaking con applied=41 -> la lista" is "V42__a.sql" "$TMP/c3" 41
mk "$TMP/c4" V39__a.sql 'SELECT 1;\n'
t "V39 sin cabecera con applied=39 -> vacío" is "" "$TMP/c4" 39
t "V39 sin cabecera con applied=10 -> vacío (anterior a la convención)" is "" "$TMP/c4" 10
t "V39 sin cabecera con applied=0 -> vacío" is "" "$TMP/c4" 0

# --- reglas finas ------------------------------------------------------------------------------
t "solo cuenta lo posterior a applied (applied=41)" is "V42__rompe.sql V45__cabecera_segunda.sql V46__mayuscula.sql V47__sin_espacio.sql V100__tres_cifras.sql" "$D" 41
t "con applied=39 salen V41, V42, V45, V46, V47 y V100 en orden numérico" is "V41__sin_cabecera.sql V42__rompe.sql V45__cabecera_segunda.sql V46__mayuscula.sql V47__sin_espacio.sql V100__tres_cifras.sql" "$D" 39
t "applied alto (100) -> vacío" is "" "$D" 100
t "CRLF en la cabecera no la invalida (V44 no aparece)" bash -c '! printf "%s" "$1" | grep -q V44' _ "$(bp "$D" 39)"
t "cabecera en la segunda línea cuenta como breaking" bash -c 'printf "%s" "$1" | grep -q V45' _ "$(bp "$D" 39)"
t "cabecera con mayúscula cuenta como breaking" bash -c 'printf "%s" "$1" | grep -q V46' _ "$(bp "$D" 39)"
t "cabecera sin espacio cuenta como breaking" bash -c 'printf "%s" "$1" | grep -q V47' _ "$(bp "$D" 39)"
t "V43 aditiva no aparece" bash -c '! printf "%s" "$1" | grep -q V43' _ "$(bp "$D" 39)"
t "V9 y V1 (anteriores a V40) nunca aparecen" bash -c '! printf "%s" "$1" | grep -qE "V9__|V1__"' _ "$(bp "$D" 0)"
t "README.txt se ignora" bash -c '! printf "%s" "$1" | grep -q README' _ "$(bp "$D" 0)"

t "directorio inexistente -> error" bash -c 'source "$1/lib/migrations.sh"; ! breaking_pending "$2/no-existe" 39' _ "$BIN" "$TMP"
t "applied no numérico -> error" bash -c 'source "$1/lib/migrations.sh"; ! breaking_pending "$2" abc' _ "$BIN" "$D"
t "applied vacío -> error" bash -c 'source "$1/lib/migrations.sh"; ! breaking_pending "$2" ""' _ "$BIN" "$D"
mkdir -p "$TMP/vacio"
t "directorio vacío -> salida vacía y éxito" bash -c 'source "$1/lib/migrations.sh"; [ -z "$(breaking_pending "$2" 39)" ]' _ "$BIN" "$TMP/vacio"

# --- migrations_max_version -----------------------------------------------------------------------
mv_() { bash -c 'source "$1/lib/migrations.sh"; migrations_max_version "$2"' _ "$BIN" "$1"; }
t "migrations_max_version: máximo numérico (100, no 9)" [ "$(mv_ "$D")" = 100 ]
t "migrations_max_version: directorio vacío -> 0" [ "$(mv_ "$TMP/vacio")" = 0 ]

# --- migrations_export desde una etiqueta de git ------------------------------------------------------
if command -v git >/dev/null 2>&1; then
  R="$TMP/repo"
  export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_SYSTEM=/dev/null
  git init -q "$R"
  mkdir -p "$R/backend/src/main/resources/db/migration"
  cp "$TMP/c1/V40__a.sql" "$TMP/c2/V41__a.sql" "$R/backend/src/main/resources/db/migration/"
  git -C "$R" add -A
  git -C "$R" -c user.name=t -c user.email=t@t commit -q -m uno
  git -C "$R" tag v1
  t "migrations_export copia las migraciones de la etiqueta" bash -c 'source "$1/lib/migrations.sh"; migrations_export "$2" v1 "$3/out" && [ "$(ls "$3/out" | tr "\n" " ")" = "V40__a.sql V41__a.sql " ]' _ "$BIN" "$R" "$TMP"
  t "migrations_export falla con una etiqueta que no existe" bash -c 'source "$1/lib/migrations.sh"; ! migrations_export "$2" nada "$3/out2"' _ "$BIN" "$R" "$TMP"
fi

# --- sintaxis -------------------------------------------------------------------------------------------
t "bash -n lib/migrations.sh" bash -n "$BIN/lib/migrations.sh"

echo
echo "Resultado (migrations_test): $PASS PASS, $FAILS FAIL"
[ "$FAILS" = 0 ]
