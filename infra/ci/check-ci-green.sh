#!/usr/bin/env bash
# File: check-ci-green.sh
# Release gate: refuses to continue unless the commit a vX.Y.Z tag points to already has a
# successful run of the CI workflow (.github/workflows/ci.yml). release.yml runs it in `meta`, before
# the image is built, so a tag on a commit with red, missing or still-running CI never deploys.
#
# Usage: check-ci-green.sh vX.Y.Z [dry-run]
#
# Environment:
#   GITHUB_REPOSITORY   required; owner/name of the repository (set by GitHub Actions).
#   GH_TOKEN            required by `gh`; the job needs `actions: read`.
#   CI_WORKFLOW_FILE    (ci.yml) workflow file whose runs are inspected.
#   GH_BIN              (gh) the GitHub CLI; overridden by the tests.
#
# Behavior: any run of the workflow for the tag's commit that finished with `success` passes. In
# dry-run mode every problem is reported as a warning and the exit code is 0, so a rehearsal
# (workflow_dispatch with dry_run=true) works on old tags that never had CI.
#
# Exit codes: 0 gate passed (or dry run); 1 no green CI for the commit, or the GitHub API failed
# (the gate fails closed); 2 invalid arguments or environment.

set -uo pipefail
set -f

# Function: err
# Prints an error message to stderr.
err() {
  printf 'ERROR: %s\n' "$*" >&2
}

# Function: valid_tag
# Returns 0 only for exactly vMAJOR.MINOR.PATCH (digits only); same rule as release.yml.
valid_tag() {
  local LC_ALL=C
  printf '%s' "$1" | grep -Eq '^v[0-9]+\.[0-9]+\.[0-9]+$'
}

# Function: problem
# Reports why the gate did not pass: a warning in dry-run mode, an error otherwise.
# Parameters:
#   $1 - message
problem() {
  if [ "$dry_run" = "1" ]; then
    printf '::warning::%s (ensayo: se continúa)\n' "$1"
  else
    printf '::error::%s\n' "$1"
  fi
}

tag="${1:-}"
dry_run=0
case "${2:-}" in
  '') ;;
  dry-run) dry_run=1 ;;
  *) err "segundo argumento inválido: use 'dry-run' o nada"; exit 2 ;;
esac

valid_tag "$tag" || { err "etiqueta inválida (se espera vX.Y.Z): $tag"; exit 2; }

repo="${GITHUB_REPOSITORY:-}"
printf '%s' "$repo" | grep -Eq '^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$' \
  || { err "GITHUB_REPOSITORY inválido o vacío"; exit 2; }

workflow="${CI_WORKFLOW_FILE:-ci.yml}"
printf '%s' "$workflow" | grep -Eq '^[A-Za-z0-9._-]+\.ya?ml$' \
  || { err "CI_WORKFLOW_FILE inválido"; exit 2; }

gh_bin="${GH_BIN:-gh}"

sha="$(git rev-list -n 1 "refs/tags/${tag}^{commit}" 2>/dev/null)" \
  || { err "la etiqueta $tag no existe en este clon"; exit 2; }
printf '%s' "$sha" | grep -Eq '^[0-9a-f]{40}$' || { err "no se pudo resolver el commit de $tag"; exit 2; }

# One line per run: "<status> <conclusion>" (conclusion is "null" until the run finishes).
if ! runs="$("$gh_bin" api "repos/${repo}/actions/workflows/${workflow}/runs?head_sha=${sha}&per_page=100" \
      --jq '.workflow_runs[] | "\(.status) \(.conclusion)"' 2>&1)"; then
  problem "No se pudo consultar la CI de $tag ($sha): $runs"
  [ "$dry_run" = "1" ] && exit 0
  exit 1
fi

if printf '%s\n' "$runs" | grep -qx 'completed success'; then
  echo "CI en verde para $tag ($sha)."
  exit 0
fi

if printf '%s\n' "$runs" | grep -Eqx '(queued|in_progress|waiting|pending|requested) .*'; then
  problem "La CI del commit de $tag ($sha) sigue en curso: espere a que termine en verde y vuelva a lanzar."
elif [ -n "$runs" ]; then
  problem "La CI del commit de $tag ($sha) no terminó en verde (${runs//$'\n'/, }): arréglela antes de desplegar."
else
  problem "El commit de $tag ($sha) no tiene ninguna ejecución de $workflow: solo se despliega lo que la CI ya probó."
fi
[ "$dry_run" = "1" ] && exit 0
exit 1
