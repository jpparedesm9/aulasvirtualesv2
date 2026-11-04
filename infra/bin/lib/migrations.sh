#!/usr/bin/env bash
# Detección de migraciones Flyway «breaking». Se carga con `source`; no depende de common.sh.
#
# Convención (desde V40): la primera línea de cada V<n>__*.sql es exactamente
# `-- compat: additive` o `-- compat: breaking`. Una cabecera ausente o distinta cuenta como
# breaking (falla seguro). Las migraciones <= V39 son anteriores a la convención y nunca
# cuentan. Compatible con bash 3.2 (macOS).

MIGRATIONS_PATH="${MIGRATIONS_PATH:-backend/src/main/resources/db/migration}"
MIGRATION_CONVENTION_FIRST=40

# breaking_pending <dir> <applied_version:int>
# Imprime, una por línea y en orden numérico, las migraciones de <dir> con versión >
# applied_version (y >= V40) cuya primera línea no es `-- compat: additive`.
breaking_pending() {
  local dir="${1:-}" applied="${2:-}" f name v first
  if [ ! -d "$dir" ]; then
    echo "breaking_pending: no existe el directorio '$dir'" >&2
    return 1
  fi
  case "$applied" in
    ''|*[!0-9]*) echo "breaking_pending: versión aplicada no numérica: '$applied'" >&2; return 1 ;;
  esac
  for f in "$dir"/V[0-9]*__*.sql; do
    [ -e "$f" ] || continue
    name="${f##*/}"
    v="${name#V}"; v="${v%%__*}"
    case "$v" in ''|*[!0-9]*) continue ;; esac
    v=$((10#$v))
    [ "$v" -gt "$applied" ] || continue
    [ "$v" -ge "$MIGRATION_CONVENTION_FIRST" ] || continue
    first=""
    IFS= read -r first < "$f" || true
    first="${first%$'\r'}"   # tolera archivos con fin de línea de Windows
    [ "$first" = "-- compat: additive" ] || printf '%s %s\n' "$v" "$name"
  done | sort -n | cut -d' ' -f2-
}

# migrations_max_version <dir>: la versión más alta presente (0 si no hay ninguna).
migrations_max_version() {
  local dir="${1:-}" f name v max=0
  [ -d "$dir" ] || { echo "migrations_max_version: no existe '$dir'" >&2; return 1; }
  for f in "$dir"/V[0-9]*__*.sql; do
    [ -e "$f" ] || continue
    name="${f##*/}"
    v="${name#V}"; v="${v%%__*}"
    case "$v" in ''|*[!0-9]*) continue ;; esac
    v=$((10#$v))
    [ "$v" -le "$max" ] || max="$v"
  done
  printf '%s\n' "$max"
}

# migration_version_of <nombre-de-archivo>: el número de versión de V<n>__x.sql.
migration_version_of() {
  local v="${1##*/}"
  v="${v#V}"; v="${v%%__*}"
  printf '%s\n' "$((10#$v))"
}

# migrations_export <repo> <etiqueta> <destino>: copia a <destino> las migraciones tal como
# están en la etiqueta (git ls-tree + git show), sin tocar el árbol de trabajo.
migrations_export() {
  local repo="${1:-}" tag="${2:-}" dest="${3:-}" f
  [ -n "$repo" ] && [ -n "$tag" ] && [ -n "$dest" ] || { echo "uso: migrations_export <repo> <etiqueta> <destino>" >&2; return 1; }
  git -C "$repo" rev-parse -q --verify "refs/tags/$tag^{commit}" >/dev/null || { echo "la etiqueta $tag no existe en $repo" >&2; return 1; }
  mkdir -p "$dest"
  git -C "$repo" ls-tree -r --name-only "refs/tags/$tag" -- "$MIGRATIONS_PATH" | while IFS= read -r f; do
    git -C "$repo" show "refs/tags/$tag:$f" > "$dest/${f##*/}"
  done
}
