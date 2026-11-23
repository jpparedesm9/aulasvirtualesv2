#!/usr/bin/env bash
# Tests for infra/ci/check-ci-green.sh (the release gate that requires a green CI run for the
# commit of a tag). They need neither network nor a real `gh`: a fake `gh` prints what the test asks.
#   bash infra/ci/test/check-ci-green_test.sh
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="$(dirname "$HERE")/check-ci-green.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

PASS=0
FAILS=0
t() { # t "description" command...
  local desc="$1"; shift
  if "$@" >/dev/null 2>&1; then
    echo "PASS: $desc"; PASS=$((PASS + 1))
  else
    echo "FAIL: $desc"; FAILS=$((FAILS + 1))
  fi
}

# A throwaway repository with one tag; the script resolves the tag to a commit with git.
REPO_DIR="$TMP/repo"
mkdir -p "$REPO_DIR"
git -C "$REPO_DIR" init -q
git -C "$REPO_DIR" -c user.name=t -c user.email=t@example.com commit -q --allow-empty -m one
git -C "$REPO_DIR" tag v1.2.3
SHA="$(git -C "$REPO_DIR" rev-parse HEAD)"

# Fake gh: records its arguments, prints $FAKE_RUNS, fails when FAKE_GH_FAIL=1.
FAKE="$TMP/gh"
cat > "$FAKE" <<'STUB'
#!/usr/bin/env bash
echo "$*" >> "$GH_LOG"
if [ "${FAKE_GH_FAIL:-}" = "1" ]; then echo "HTTP 502" ; exit 1; fi
printf '%s' "${FAKE_RUNS:-}"
STUB
chmod +x "$FAKE"
export GH_LOG="$TMP/gh.calls"
export GH_BIN="$FAKE"
export GITHUB_REPOSITORY="owner/repo"

# run <runs-output> <args...>: runs the gate inside the throwaway repository.
run() {
  local runs="$1"; shift
  ( cd "$REPO_DIR" && FAKE_RUNS="$runs" bash "$SCRIPT" "$@" )
}
code() { # code <expected> <runs-output> <args...>
  local want="$1"; shift
  local got=0
  run "$@" >"$TMP/out" 2>"$TMP/err" || got=$?
  [ "$got" = "$want" ]
}

t "a successful run passes" code 0 $'completed success\n' v1.2.3
t "success among failures passes" code 0 $'completed failure\ncompleted success\n' v1.2.3
t "only failures block" code 1 $'completed failure\n' v1.2.3
t "a run in progress blocks" code 1 $'in_progress null\n' v1.2.3
t "a queued run blocks" code 1 $'queued null\n' v1.2.3
t "cancelled blocks" code 1 $'completed cancelled\n' v1.2.3
t "no run at all blocks" code 1 '' v1.2.3
t "dry run: no run is only a warning" code 0 '' v1.2.3 dry-run
t "dry run: red CI is only a warning" code 0 $'completed failure\n' v1.2.3 dry-run
t "dry run prints a warning" bash -c "grep -q '::warning::' '$TMP/out'"
t "real run prints an error" bash -c "cd '$REPO_DIR' && ! FAKE_RUNS='' bash '$SCRIPT' v1.2.3 >'$TMP/out' 2>&1; grep -q '::error::' '$TMP/out'"

t "an API failure blocks (fails closed)" bash -c "cd '$REPO_DIR' && ! FAKE_GH_FAIL=1 bash '$SCRIPT' v1.2.3"
t "an API failure in a dry run is a warning" bash -c "cd '$REPO_DIR' && FAKE_GH_FAIL=1 bash '$SCRIPT' v1.2.3 dry-run"

t "asks the API for the tag's commit" bash -c "grep -q 'head_sha=$SHA' '$GH_LOG'"
t "asks for the right workflow file" bash -c "grep -q 'actions/workflows/ci.yml/runs' '$GH_LOG'"

t "rejects a bad tag" code 2 '' v1.2
t "rejects a tag with injection" code 2 '' 'v1.2.3;id'
t "rejects an unknown second argument" code 2 '' v1.2.3 now
t "rejects a missing tag" code 2 ''
t "rejects a tag that does not exist" code 2 '' v9.9.9
t "rejects an invalid repository" bash -c "cd '$REPO_DIR' && ! GITHUB_REPOSITORY='a b' bash '$SCRIPT' v1.2.3"

echo
echo "Passed: $PASS  Failed: $FAILS"
[ "$FAILS" -eq 0 ]
