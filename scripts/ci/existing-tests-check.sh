#!/usr/bin/env bash
# Fails when a pull request changes a test that already exists, so that change needs a maintainer's approval.
#
# Usage:
#   scripts/ci/existing-tests-check.sh <base-sha> <head-sha>   the check over a local clone (run inside the repository)
#   scripts/ci/existing-tests-check.sh --api-files <files.json>
#                                                               the same rules over GitHub's list of a pull request's
#                                                               changed files; needs jq, no clone and no network
#   scripts/ci/existing-tests-check.sh --list <rev>            print every test file in <rev>'s tree
#
# The check compares the pull request's head with the commit it branched from (the merge base of the two), so a test
# changed on the base branch after the branch point is never blamed on the pull request. It fails when a path that
# existed at the merge base and is a test file was modified (content or mode), deleted, renamed away or changed in
# type. A new test file passes: adding tests needs no extra approval. A test switch (below) fails when it is added too.
#
# --api-files reads the answer of GET /repos/{owner}/{repo}/pulls/{number}/files: one JSON array of
# {status, filename, previous_filename}, or several arrays one after another (the pages of a paginated read). GitHub
# builds that list against the merge base too. Its statuses map onto the same cases: added, removed, modified, renamed
# (previous_filename -> filename), copied, and changed (the mode or type changed, the content did not). Any other
# status on a test path counts as a change. The pull request's own code is never read.
#
# There is no other way through: a change to an existing test needs the owner's approval of the pull request's head,
# which scripts/ci/existing-tests-approval.sh reads; this script only says whether such a change is there.
#
# A test file is any path that matches one of the rules below. The rules apply ANYWHERE in the tree: a file named like
# a test is treated as one wherever it lives, so moving a test out of a test folder does not take it out of the check.
#
#   rule (glob)                        example
#   **/src/*test*/**, **/src/*Test*/** core/src/commonTest/kotlin/io/silencelen/andvari/core/crypto/<Name>Test.kt
#                                      server/src/test/resources/selfhost/<file>
#                                      app-android/src/androidTest/..., core/src/iosTest/..., src/jvmTest/...,
#                                      src/androidUnitTest/..., src/testFixtures/..., src/testStandIns/...
#                                      web/src/testing/..., web/src/testkit/..., extension/src/testing/...
#   **/src/jvmTripwire/**              core/src/jvmTripwire/kotlin/io/silencelen/andvari/tripwire/ZeroKeyTripwire.kt
#                                      (test machinery: added to the test source sets only)
#   **/*Tests/**                       app-ios/AndvariTests/..., app-ios/AndvariUITests/Tests/T1AppFlowTests.swift
#   **/test/**, **/tests/**            (none today; any such folder counts)
#   **/e2e/**                          web/src/e2e/live.e2e.test.ts
#   **/journeys/**                     web/src/journeys/harness.ts, web/src/journeys/SharePeer.java
#   **/uitest/**                       app-ios/uitest/site/login.html, app-ios/uitest/start-backend.sh
#   **/test-pages/**                   extension/test-pages/card-blend.html
#   **/fixture/**, **/fixtures/**      scripts/ci/fixtures/doc-leak/pass-clean/docs/<file>,
#                                      web/src/testkit/fixtures/parameters.fixture.ts
#   **/test-vectors/**                 spec/test-vectors/accountgenesis.json, spec/test-vectors/README.md
#   **/testdata/**, **/__tests__/**,   (none today; any such folder counts)
#   **/__snapshots__/**, **/golden/**
#   **/*Test.kt, **/*Tests.kt,         core/src/commonTest/.../FillSnapshotTest.kt (and the same name anywhere else)
#   **/*Test.java, **/*Test.swift,
#   **/*Tests.swift, **/*Test.kts
#   **/*.test.*                        web/src/ui/<name>.test.ts, scripts/ci/doc-leak-scan.test.sh,
#                                      scripts/ci/gen-notices.test.py, scripts/ci/msi-public-order.test.ps1,
#                                      tools/pq-vectors/node/engines.test.mjs
#   **/*.spec.*                        (none today; the same rule as .test.)
#   **/*.e2e.*                         scripts/ci/closed-test-passkeys.e2e.sh
#   **/*.testkit.*                     web/src/testing/operatorcard.testkit.ts
#   **/*.fixture.*                     web/src/testkit/fixtures/hook-kinds.fixture.ts
#   exact paths: test-only files      web/src/crypto/trust/vectors.ts (the tests' reader of spec/test-vectors)
#   with names like product code       the test contracts (the names the tests take from the product):
#                                      web/src/webCacheSeam.ts
#                                      web/src/export/backupDupRefsSeam.ts
#                                      web/src/import/importsKeepAndNameSeam.ts
#                                      web/src/ui/offlineCopyPerAccountSeam.ts
#                                      web/src/ui/sharedVaultOwnerSeam.ts
#                                      web/src/ui/shownNamesSeam.ts
#                                      web/src/vault/incomingUncomparedSeam.ts
#                                      web/src/vault/passkeyKeptSeam.ts
#                                      web/src/vault/policyWipeHeldSeam.ts
#                                      extension/src/sharedVaultOwnerSeam.ts
#                                      extension/src/shownNamesSeam.ts
#
# A test switch is a file that can turn existing tests off without touching them, and that no other review rule
# covers. It counts when it is ADDED as well as when it changes:
#
#   **/junit-platform.properties                    core/src/jvmTest/resources/junit-platform.properties
#   META-INF/services/org.junit.* in a test folder  server/src/test/resources/META-INF/services/
#                                                   org.junit.jupiter.api.extension.Extension (JUnit's extension
#                                                   autodetection)
#
# Build files and the test runners' configuration files (vitest, jest, *.config.mjs) are not counted here: they are
# code-owned, so a maintainer reviews every change to them anyway.
#
# Exit status: 0 no existing test changed; 1 an existing test changed (the paths are printed, one per line);
# 2 the check could not run (bad arguments, a commit missing from the clone, no merge base, a files list it cannot
# read). It never passes when it cannot tell.
#
# scripts/ci/existing-tests-check.test.sh proves each case in a throwaway repository.
set -euo pipefail

# One extended regular expression per rule above, matched against the whole path (git's form: forward slashes, no
# leading ./). Keep the table above and these lists in step.
TEST_PATH_RULES=(
  '(^|/)src/[A-Za-z0-9_]*[Tt]est[A-Za-z0-9_]*/'
  '(^|/)src/jvmTripwire/'
  '(^|/)[^/]*Tests/'
  '(^|/)(test|tests|e2e|journeys|uitest|test-pages|fixture|fixtures|test-vectors|testdata|__tests__|__snapshots__|golden)/'
  '(^|/)[^/]*Tests?\.(kt|kts|java|swift)$'
  '(^|/)[^/]+\.(test|spec|e2e|testkit|fixture)\.[^/]+$'
)
TEST_EXACT_PATHS=(
  'web/src/crypto/trust/vectors.ts'
  'web/src/webCacheSeam.ts'
  'web/src/export/backupDupRefsSeam.ts'
  'web/src/import/importsKeepAndNameSeam.ts'
  'web/src/ui/offlineCopyPerAccountSeam.ts'
  'web/src/ui/sharedVaultOwnerSeam.ts'
  'web/src/ui/shownNamesSeam.ts'
  'web/src/vault/incomingUncomparedSeam.ts'
  'web/src/vault/passkeyKeptSeam.ts'
  'web/src/vault/policyWipeHeldSeam.ts'
  'extension/src/sharedVaultOwnerSeam.ts'
  'extension/src/shownNamesSeam.ts'
)

is_test_path() {
  local p="$1" rule
  for rule in "${TEST_PATH_RULES[@]}"; do
    [[ "$p" =~ $rule ]] && return 0
  done
  for rule in "${TEST_EXACT_PATHS[@]}"; do
    [ "$p" = "$rule" ] && return 0
  done
  return 1
}

is_switch_path() {
  local p="$1"
  [[ "$p" =~ (^|/)junit-platform\.properties$ ]] && return 0
  [[ "$p" =~ (^|/)META-INF/services/org\.junit\.[^/]*$ ]] && is_test_path "$p" && return 0
  return 1
}

die() { echo "existing-tests-check: $*" >&2; exit 2; }

is_sha() { [[ "$1" =~ ^[0-9a-f]{7,64}$ ]]; }

offending=()
# classify <status> <path> [<to>]: one changed path, in git's --name-status terms (A added, C copied and R renamed with
# their source path first, M modified, D deleted, T type changed, anything else unreadable). Adds what counts to
# $offending.
classify() {
  local status="$1" path="$2" to="${3:-}"
  case "$status" in
    A)
      # A new file is free, unless it is a test switch.
      if is_switch_path "$path"; then offending+=("added test switch: $path"); fi
      ;;
    C*)
      # The copy is a new file and its source is unchanged; a copy that creates a test switch counts.
      if is_switch_path "$to"; then offending+=("added test switch: $to (copied from $path)"); fi
      ;;
    R*)
      if is_test_path "$path" || is_switch_path "$path"; then offending+=("renamed: $path -> $to")
      elif is_switch_path "$to"; then offending+=("added test switch: $to (renamed from $path)"); fi
      ;;
    M*|D|T)
      if is_test_path "$path" || is_switch_path "$path"; then
        case "$status" in
          D) offending+=("deleted: $path") ;;
          T) offending+=("type or mode changed: $path") ;;
          *) offending+=("modified: $path") ;;
        esac
      fi
      ;;
    *)
      # Unmerged, unknown or broken pairing: never pass what cannot be read.
      if is_test_path "$path" || is_switch_path "$path"; then offending+=("changed ($status): $path"); fi
      ;;
  esac
}

# report: prints the result and exits 1 when an existing test changed, 0 when none did.
report() {
  if [ ${#offending[@]} -gt 0 ]; then
    echo "This pull request changes tests that already exist:"
    printf '%s\n' "${offending[@]}"
    echo "Changes to existing tests need the owner's approval of the pull request's latest commit. New test files"
    echo "pass this check: to add coverage, add a new test file instead of editing or removing an existing one."
    exit 1
  fi
  echo "no existing test changed"
  exit 0
}

if [ "${1:-}" = "--api-files" ]; then
  [ $# = 2 ] || die "usage: $0 --api-files <files.json>"
  [ -s "$2" ] || die "no such file, or an empty one: $2"
  command -v jq >/dev/null || die "jq is needed to read $2"
  records=$(mktemp); trap 'rm -f "$records"' EXIT
  # Every page must be an array of objects with a string status and filename; a renamed or copied entry must name its
  # previous_filename. Anything else stops the check (exit 2) rather than reading as fewer changes. Records are
  # <status>\0<path>\0, or for a rename or copy <status>\0<from>\0<to>\0, as git diff -z --name-status writes them.
  # The NUL is built with implode so that no escape sequence sits in this file.
  # shellcheck disable=SC2016  # $nul and $s are jq variables
  jq -j -s '
    ([0] | implode) as $nul
    | if length > 0 and all(.[]; type == "array") then add // [] else error("no pages, or a page that is not an array") end
    | .[]
    | if type == "object" and (.status | type) == "string" and (.filename | type) == "string" then . else
        error("an entry without a status and a filename") end
    | .status as $s
    | if $s == "renamed" or $s == "copied" then
        if (.previous_filename | type) == "string" then
          (if $s == "renamed" then "R" else "C" end) + $nul + .previous_filename + $nul + .filename + $nul
        else error("a \($s) entry without previous_filename") end
      elif $s == "added" then "A" + $nul + .filename + $nul
      elif $s == "removed" then "D" + $nul + .filename + $nul
      elif $s == "modified" then "M" + $nul + .filename + $nul
      elif $s == "changed" then "T" + $nul + .filename + $nul
      else "?" + $s + $nul + .filename + $nul end
  ' "$2" >"$records" || die "could not read the changed-files list in $2"
  n=0
  while IFS= read -r -d '' status; do
    IFS= read -r -d '' path || die "short record from the files list"
    case "$status" in
      R|C) IFS= read -r -d '' to || die "short record from the files list"; classify "$status" "$path" "$to" ;;
      *) classify "$status" "$path" ;;
    esac
    n=$((n + 1))
  done <"$records"
  echo "read $n changed files from GitHub's list"
  report
fi

top=$(git rev-parse --show-toplevel) || die "not inside a git repository"
cd "$top"

if [ "${1:-}" = "--list" ]; then
  [ $# = 2 ] || die "usage: $0 --list <rev>"
  git rev-parse --verify --quiet "$2^{tree}" >/dev/null || die "no such revision in this clone: $2"
  listing=$(mktemp); trap 'rm -f "$listing"' EXIT
  git ls-tree -r -z --name-only "$2" >"$listing" || die "git ls-tree failed"
  n=0
  while IFS= read -r -d '' path; do
    if is_test_path "$path" || is_switch_path "$path"; then printf '%s\n' "$path"; n=$((n + 1)); fi
  done <"$listing"
  echo "$n test files" >&2
  exit 0
fi

[ $# = 2 ] || die "usage: $0 <base-sha> <head-sha>"
base="$1" head="$2"
is_sha "$base" || die "the base is not a commit id: '$base'"
is_sha "$head" || die "the head is not a commit id: '$head'"
git cat-file -e "$base^{commit}" 2>/dev/null || die "the base commit $base is not in this clone (fetch-depth 0?)"
git cat-file -e "$head^{commit}" 2>/dev/null || die "the head commit $head is not in this clone (fetch-depth 0?)"
mb=$(git merge-base "$base" "$head") || die "no merge base between $base and $head"

echo "comparing $head with the merge base $mb"

# -z keeps any path byte-exact. Records: <status>\0<path>\0, or for a rename or copy <status>\0<from>\0<to>\0.
# The diff goes to a file first so that a failing git stops the check instead of reading as an empty diff.
changes=$(mktemp); trap 'rm -f "$changes"' EXIT
git -c core.quotePath=false diff --no-ext-diff --no-textconv -z --name-status --find-renames "$mb" "$head" >"$changes" \
  || die "git diff failed"
while IFS= read -r -d '' status; do
  IFS= read -r -d '' path || die "short record from git diff"
  case "$status" in
    C*|R*) IFS= read -r -d '' to || die "short record from git diff"; classify "$status" "$path" "$to" ;;
    *) classify "$status" "$path" ;;
  esac
done <"$changes"

report
