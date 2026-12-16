#!/usr/bin/env bash
# codeowners-match.sh - fails when .github/CODEOWNERS is not what scripts/ci/gen-codeowners.sh makes from the
# security-path list in docs/REVIEWING.md.
#
# docs/REVIEWING.md is the one source of the list, and .github/CODEOWNERS is made from it. This makes the file again
# into a temporary file and compares the two byte for byte, so a list changed without the file, the file edited by
# hand, or a new tracked file whose name needs a new spelling all fail here.
#
#   Usage: scripts/ci/codeowners-match.sh
#   Exit:  0 = they match
#          1 = they differ, or .github/CODEOWNERS is missing (the diff is printed; to fix, run
#              bash scripts/ci/gen-codeowners.sh and commit .github/CODEOWNERS)
#          2 = an error: the generator failed (a missing marker, an empty list, a git failure, ...) or no
#              temporary file could be made
set -uo pipefail

script_dir="."
case "${BASH_SOURCE[0]}" in */*) script_dir="${BASH_SOURCE[0]%/*}" ;; esac
REPO_DIR=$(git -C "$script_dir" rev-parse --show-toplevel) || { echo "codeowners-match: not inside a git work tree" >&2; exit 2; }
COMMITTED="$REPO_DIR/.github/CODEOWNERS"

tmp=$(mktemp) || { echo "codeowners-match: cannot make a temporary file" >&2; exit 2; }
trap 'rm -f "$tmp"' EXIT

if ! bash "$script_dir/gen-codeowners.sh" "$tmp"; then
  echo "codeowners-match: scripts/ci/gen-codeowners.sh failed, so .github/CODEOWNERS cannot be checked" >&2
  exit 2
fi

if [ ! -f "$COMMITTED" ]; then
  echo "codeowners-match: .github/CODEOWNERS is missing; run bash scripts/ci/gen-codeowners.sh and commit it" >&2
  exit 1
fi

diff -u --label ".github/CODEOWNERS (committed)" --label ".github/CODEOWNERS (made from docs/REVIEWING.md)" \
  "$COMMITTED" "$tmp"
rc=$?
case "$rc" in
  0)
    echo "    .github/CODEOWNERS matches the security-path list in docs/REVIEWING.md"
    exit 0
    ;;
  1)
    echo "codeowners-match: .github/CODEOWNERS differs from the list in docs/REVIEWING.md (diff above);" >&2
    echo "    run bash scripts/ci/gen-codeowners.sh and commit .github/CODEOWNERS" >&2
    exit 1
    ;;
  *)
    echo "codeowners-match: diff failed (exit $rc)" >&2
    exit 2
    ;;
esac
