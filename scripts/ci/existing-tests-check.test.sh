#!/usr/bin/env bash
# Self-test for scripts/ci/existing-tests-check.sh, the pull-request check that fails when an existing test changes.
#
# Builds a throwaway git repository with one base commit that holds a test file in each kind of test location, then
# makes one branch per case and runs the check over it. Every case names the exit status it must give: 0 passes, 1 an
# existing test changed, 2 the check could not run. No network, nothing outside a temporary directory.
#
# Usage: scripts/ci/existing-tests-check.test.sh
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$HERE/../.." && pwd)"
CHECK="$HERE/existing-tests-check.sh"

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
R="$WORK/repo"

# The throwaway repository ignores the caller's git configuration: no hooks, no signing, a fixed identity.
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1
# SYNC_REF named a carve-out that is gone; one case below proves the variable is ignored.
unset SYNC_REF
SYNC=
export GIT_AUTHOR_NAME=test GIT_AUTHOR_EMAIL=test@example.com GIT_COMMITTER_NAME=test GIT_COMMITTER_EMAIL=test@example.com
g() { git -C "$R" -c commit.gpgsign=false -c init.defaultBranch=main "$@"; }

put() {  # put <path> <content>
  mkdir -p "$R/$(dirname "$1")"
  printf '%s\n' "$2" >"$R/$1"
}

# Existing files at the base. Each test location the check names has one file here.
EXISTING_TESTS=(
  "core/src/commonTest/kotlin/a/CipherTest.kt"
  "core/src/jvmTest/kotlin/a/StoreJvmTest.kt"
  "server/src/test/kotlin/a/RouteTest.kt"
  "server/src/test/resources/selfhost/config.txt"
  "core/src/jvmTripwire/kotlin/a/Tripwire.kt"
  "app-ios/AndvariUITests/Tests/T1AppFlowTests.swift"
  "app-ios/AndvariTests/EngineTests.swift"
  "app-ios/uitest/site/login.html"
  "web/src/ui/view.test.ts"
  "web/src/journeys/harness.ts"
  "web/src/testing/kit.testkit.ts"
  "extension/src/testing/seam.ts"
  "extension/test-pages/card.html"
  "scripts/ci/tool.test.sh"
  "scripts/ci/fixtures/case/input.txt"
  "spec/test-vectors/vectors.json"
  "tools/x/src/main/kotlin/a/HelperTest.kt"
  "web/src/crypto/trust/vectors.ts"
  "web/src/ui/shownNamesSeam.ts"
  "extension/src/sharedVaultOwnerSeam.ts"
)
put core/src/commonMain/kotlin/a/Cipher.kt "class Cipher"
put core/src/commonMain/kotlin/a/Contest.kt "class Contest"
put scripts/ci/test-helpers.sh "echo helper"
put app-android/src/main/kotlin/a/TrustSeam.kt "class TrustSeam"
put README.md "readme"
for f in "${EXISTING_TESTS[@]}"; do
  put "$f" "existing test $f: line one
line two
line three
line four"
done
g init -q
g add -A
g commit -q -m base
BASE=$(g rev-parse HEAD)

fails=0 ran=0
expect() {  # expect <want-exit> <label> <base> <head>
  local want="$1" label="$2" out rc
  out=$(cd "$R" && SYNC_REF="$SYNC" bash "$CHECK" "$3" "$4" 2>&1); rc=$?
  ran=$((ran + 1))
  if [ "$rc" = "$want" ]; then
    echo "  ok   $label (exit $rc)"
  else
    echo "  FAIL $label: wanted exit $want, got $rc" >&2
    printf '%s\n' "$out" | sed 's/^/       /' >&2
    fails=$((fails + 1))
  fi
}

# case <want-exit> <label> <shell function that changes the work tree>: one branch from the base, one commit.
n=0
case_() {
  local want="$1" label="$2" change="$3"
  n=$((n + 1))
  g checkout -q -b "case-$n" "$BASE"
  "$change"
  g add -A
  g commit -q --allow-empty -m "case $n"
  expect "$want" "$label" "$BASE" "$(g rev-parse HEAD)"
}

echo "==> existing-tests check self-test"

c_add_test()        { put core/src/commonTest/kotlin/a/NewTest.kt "new"; put web/src/ui/new.test.ts "new";
                      put app-ios/AndvariUITests/Tests/T9NewTests.swift "new"; put spec/test-vectors/new.json "{}"; }
c_nontest()         { put core/src/commonMain/kotlin/a/Cipher.kt "class Cipher2"; put README.md "readme 2"; }
c_nontest_named()   { put core/src/commonMain/kotlin/a/Contest.kt "class Contest2"; put scripts/ci/test-helpers.sh "echo 2";
                      put app-android/src/main/kotlin/a/TrustSeam.kt "class TrustSeam2"; }
c_add_junit_props() { put core/src/jvmTest/resources/junit-platform.properties "junit.jupiter.conditions.deactivate=*"; }
c_add_junit_svc()   { put server/src/test/resources/META-INF/services/org.junit.jupiter.api.extension.Extension "a.Off"; }
c_add_other_svc()   { put server/src/test/resources/META-INF/services/a.Plugin "a.Impl"; }
c_rename_into()     { g mv core/src/commonMain/kotlin/a/Cipher.kt core/src/commonTest/kotlin/a/CipherMovedTest.kt; }
c_mode()            { chmod +x "$R/scripts/ci/tool.test.sh"; }
c_type()            { rm "$R/web/src/journeys/harness.ts"; ln -s ../ui/view.test.ts "$R/web/src/journeys/harness.ts"; }
c_rename_test()     { g mv core/src/commonTest/kotlin/a/CipherTest.kt core/src/commonTest/kotlin/a/CipherRenamedTest.kt; }
c_move_out()        { mkdir -p "$R/core/src/commonMain/kotlin/b"
                      g mv core/src/commonTest/kotlin/a/CipherTest.kt core/src/commonMain/kotlin/b/Cipher2.kt; }
c_delete_test()     { g rm -q server/src/test/kotlin/a/RouteTest.kt; }
c_outside_named()   { put tools/x/src/main/kotlin/a/HelperTest.kt "changed"; }

case_ 0 "an added test file passes"                                   c_add_test
case_ 0 "a change to non-test files passes"                           c_nontest
case_ 0 "non-test files whose names merely contain 'test' pass"       c_nontest_named
case_ 0 "a non-test file renamed into a test folder (a new test) passes" c_rename_into
case_ 1 "a renamed test fails"                                        c_rename_test
case_ 1 "a test moved out of the test folder fails"                   c_move_out
case_ 1 "a deleted test fails"                                        c_delete_test
case_ 1 "a test's mode change fails"                                  c_mode
case_ 1 "a test turned into a symlink fails"                          c_type
case_ 1 "a test-named file outside the test folders counts as a test" c_outside_named
case_ 1 "an ADDED junit-platform.properties fails"                    c_add_junit_props
case_ 1 "an ADDED JUnit service file in a test folder fails"          c_add_junit_svc
case_ 0 "an added non-JUnit service file in a test folder passes"     c_add_other_svc

# One modification per existing test location: each must fail on its own.
MOD_PATH=
c_mod() { printf 'changed\n' >>"$R/$MOD_PATH"; }
for MOD_PATH in "${EXISTING_TESTS[@]}"; do
  case_ 1 "a modified test fails: $MOD_PATH" c_mod
done

# The comparison is from the merge base. The base branch changes a test after the branch point, the pull request
# changes only a non-test file: the pull request is not blamed for the base's change.
g checkout -q -b moved-base "$BASE"
printf 'changed on the base\n' >>"$R/core/src/commonTest/kotlin/a/CipherTest.kt"
g commit -q -am "base moves on"
MOVED=$(g rev-parse HEAD)
g checkout -q -b pr-from-old-base "$BASE"
put README.md "readme 3"
g commit -q -am "pr"
expect 0 "a test changed on the base after the branch point is not blamed on the pull request" "$MOVED" "$(g rev-parse HEAD)"

# No carried changes: a sync from the review branch that brings test changes needs the owner's approval like any other
# pull request (scripts/ci/existing-tests-approval.sh). The review branch changes tests over two commits and adds a
# test switch; main is BASE, then moves on with a non-test change.
g checkout -q -b review "$BASE"
printf 'changed on the review branch\n' >>"$R/core/src/commonTest/kotlin/a/CipherTest.kt"
g commit -q -am "review one"
printf 'changed again on the review branch\n' >>"$R/core/src/commonTest/kotlin/a/CipherTest.kt"
g rm -q server/src/test/kotlin/a/RouteTest.kt
put core/src/jvmTest/resources/junit-platform.properties "junit.jupiter.execution.parallel.enabled=true"
g add -A
g commit -q -m "review two"
REVIEW_TIP=$(g rev-parse HEAD)
g checkout -q -b main-moved "$BASE"
put README.md "readme on main"
g commit -q -am "main moves on"
MAIN=$(g rev-parse HEAD)
# The sync branch shape: main's tip with the review branch merged in.
g checkout -q -b sync-round "$MAIN"
g merge -q --no-edit review
SYNC_BRANCH=$(g rev-parse HEAD)

expect 1 "a sync whose head is the review branch's tip, carrying test changes, fails" "$BASE" "$REVIEW_TIP"
expect 1 "a sync branch merging the review branch's tip, carrying test changes, fails" "$MAIN" "$SYNC_BRANCH"
# The variable the old carve-out read is ignored now.
SYNC=refs/heads/review
expect 1 "SYNC_REF in the environment changes nothing" "$MAIN" "$SYNC_BRANCH"
SYNC=

# The check never passes when it cannot tell.
expect 2 "refuses a missing commit" "$BASE" "0123456789abcdef0123456789abcdef01234567"
expect 2 "refuses something that is not a commit id" "$BASE" "main"
out=$(cd "$R" && bash "$CHECK" "$BASE" 2>&1); rc=$?; ran=$((ran + 1))
if [ "$rc" = 2 ]; then echo "  ok   refuses a missing argument (exit 2)"; else echo "  FAIL missing argument: got $rc" >&2; fails=$((fails + 1)); fi

# The live tree: the rules must still find the repository's tests. A floor, so a rule that stops matching fails here.
if live=$(cd "$REPO_DIR" && bash "$CHECK" --list HEAD 2>/dev/null | wc -l); then
  ran=$((ran + 1))
  if [ "$live" -ge 2000 ]; then echo "  ok   the live tree has $live test files"; else
    echo "  FAIL the live tree has only $live test files, expected 2000+: did a rule stop matching?" >&2; fails=$((fails + 1)); fi
fi

if [ "$fails" != 0 ]; then echo "existing-tests check self-test: $fails of $ran checks FAILED" >&2; exit 1; fi
echo "existing-tests check self-test: $ran checks passed"
