#!/usr/bin/env bash
# Self-test for scripts/ci/existing-tests-approval.sh, the existing-tests decision for pull requests into main, and
# for the --api-files reading of scripts/ci/existing-tests-check.sh that it uses.
#
# Every case writes the JSON that GitHub's API would answer (the changed files, the reviews and the pull request) into
# a temporary directory and runs the decision over it. Each case names the exit status it must give: 0 passes, 1 an
# existing test changed and the owner has not approved this head, 2 the check could not tell. No network.
#
# Usage: scripts/ci/existing-tests-approval.test.sh
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$HERE/../.." && pwd)"
DECIDE="$HERE/existing-tests-approval.sh"
WORKFLOW="$REPO_DIR/.github/workflows/existing-tests.yml"

W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT

OWNER=88355883
HEAD=1111111111111111111111111111111111111111
OLD=2222222222222222222222222222222222222222

# file <status> <filename> [<previous_filename>]: one entry of the changed-files list.
file() {
  if [ $# = 3 ]; then printf '{"status":"%s","filename":"%s","previous_filename":"%s","additions":1}' "$1" "$2" "$3"
  else printf '{"status":"%s","filename":"%s","additions":1}' "$1" "$2"; fi
}
# review_entry <id> <login> <user-id> <user-type> <state> <commit> <submitted_at>: one review.
review_entry() {
  printf '{"id":%s,"user":{"login":"%s","id":%s,"type":"%s"},"body":"ok","state":"%s","commit_id":"%s","submitted_at":"%s"}' \
    "$1" "$2" "$3" "$4" "$5" "$6" "$7"
}
# page <entry>...: one page, a JSON array.
page() { local IFS=,; printf '[%s]\n' "$*"; }
# pull <head> <state> <base-ref> <changed_files>: the pull request object.
pull() {
  printf '{"number":7,"title":"x","head":{"sha":"%s","ref":"change/x"},"base":{"ref":"%s","sha":"%s"},"state":"%s","changed_files":%s}\n' \
    "$1" "$3" "$OLD" "$2" "$4"
}

OWN_OK=$(review_entry 10 silencelen "$OWNER" User APPROVED "$HEAD" 2026-12-16T10:00:00Z)
TEST_MOD=$(file modified core/src/commonTest/kotlin/a/CipherTest.kt)
NONTEST_MOD=$(file modified core/src/commonMain/kotlin/a/Cipher.kt)

# event <id> <event> <created_at>: one entry of the pull request's timeline or issue events.
event() { printf '{"id":%s,"event":"%s","actor":{"login":"someone","id":4242},"created_at":"%s"}' "$1" "$2" "$3"; }
# The pull request's events for the next cases: TIMELINE and ISSUE_EVENTS, each the content of one --events file.
TIMELINE='[]' ISSUE_EVENTS='[]'

fails=0 ran=0
# expect <want> <label> <files-content> <reviews-content> [extra args...]
expect() {
  local want="$1" label="$2" out rc
  printf '%s' "$3" >"$W/files.json"
  printf '%s' "$4" >"$W/reviews.json"
  printf '%s' "$TIMELINE" >"$W/timeline.json"
  printf '%s' "$ISSUE_EVENTS" >"$W/events.json"
  shift 4
  out=$(bash "$DECIDE" --files "$W/files.json" --reviews "$W/reviews.json" \
    --events "$W/timeline.json" --events "$W/events.json" --head "$HEAD" --owner "$OWNER" "$@" 2>&1); rc=$?
  ran=$((ran + 1))
  if [ "$rc" = "$want" ]; then
    echo "  ok   $label (exit $rc)"
  else
    echo "  FAIL $label: wanted exit $want, got $rc" >&2
    printf '%s\n' "$out" | sed 's/^/       /' >&2
    fails=$((fails + 1))
  fi
}

echo "==> existing-tests approval self-test"

NONE=$(page)

# The two ways through.
expect 0 "no existing test changed: passes with no review" "$(page "$NONTEST_MOD")" "$NONE"
expect 0 "an added test file: passes with no review" "$(page "$(file added core/src/commonTest/kotlin/a/NewTest.kt)")" "$NONE"
expect 1 "an existing test changed, no review: fails" "$(page "$TEST_MOD")" "$NONE"
expect 0 "an existing test changed, the owner approved this head: passes" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"

# What does not count as the owner's approval of this head.
expect 1 "approved on an older commit: fails" "$(page "$TEST_MOD")" \
  "$(page "$(review_entry 10 silencelen "$OWNER" User APPROVED "$OLD" 2026-12-16T10:00:00Z)")"
expect 1 "approved, then changes requested: fails" "$(page "$TEST_MOD")" \
  "$(page "$OWN_OK" "$(review_entry 11 silencelen "$OWNER" User CHANGES_REQUESTED "$HEAD" 2026-12-16T11:00:00Z)")"
expect 1 "an approval that was dismissed: fails" "$(page "$TEST_MOD")" \
  "$(page "$(review_entry 10 silencelen "$OWNER" User DISMISSED "$HEAD" 2026-12-16T10:00:00Z)")"
expect 1 "approved, then a later approval dismissed: fails" "$(page "$TEST_MOD")" \
  "$(page "$OWN_OK" "$(review_entry 11 silencelen "$OWNER" User DISMISSED "$HEAD" 2026-12-16T11:00:00Z)")"
expect 1 "an approval by another user id with the owner's login text: fails" "$(page "$TEST_MOD")" \
  "$(page "$(review_entry 10 silencelen 12345 User APPROVED "$HEAD" 2026-12-16T10:00:00Z)")"
expect 1 "an approval by a bot: fails" "$(page "$TEST_MOD")" \
  "$(page "$(review_entry 10 'some-reviewer[bot]' 175728472 Bot APPROVED "$HEAD" 2026-12-16T10:00:00Z)")"
expect 1 "an approval carrying the owner's id on an account that is not a user: fails" "$(page "$TEST_MOD")" \
  "$(page "$(review_entry 10 silencelen "$OWNER" Bot APPROVED "$HEAD" 2026-12-16T10:00:00Z)")"
expect 1 "another reviewer's approval of this head: fails" "$(page "$TEST_MOD")" \
  "$(page "$(review_entry 10 someone 4242 User APPROVED "$HEAD" 2026-12-16T10:00:00Z)")"
expect 1 "the owner's id written as text: fails" "$(page "$TEST_MOD")" \
  "$(page "$(review_entry 10 silencelen "\"$OWNER\"" User APPROVED "$HEAD" 2026-12-16T10:00:00Z)")"
expect 1 "a pending review is not an approval: fails" "$(page "$TEST_MOD")" \
  "$(page "$(review_entry 10 silencelen "$OWNER" User PENDING "$HEAD" 2026-12-16T10:00:00Z)")"
expect 1 "changes requested later by time, with a lower review id (a pending review submitted late): fails" \
  "$(page "$TEST_MOD")" \
  "$(page "$(review_entry 9 silencelen "$OWNER" User CHANGES_REQUESTED "$HEAD" 2026-12-16T12:00:00Z)" "$OWN_OK")"

# What does count.
expect 0 "the login text is never compared: the owner's id under a new login passes" "$(page "$TEST_MOD")" \
  "$(page "$(review_entry 10 renamed-owner "$OWNER" User APPROVED "$HEAD" 2026-12-16T10:00:00Z)")"
expect 0 "changes requested, then approved on this head: passes" "$(page "$TEST_MOD")" \
  "$(page "$(review_entry 9 silencelen "$OWNER" User CHANGES_REQUESTED "$OLD" 2026-12-16T09:00:00Z)" "$OWN_OK")"
expect 0 "approved, then a plain comment review: the approval stands" "$(page "$TEST_MOD")" \
  "$(page "$OWN_OK" "$(review_entry 11 silencelen "$OWNER" User COMMENTED "$HEAD" 2026-12-16T11:00:00Z)")"
expect 0 "another reviewer's later request for changes does not cancel the owner's approval" "$(page "$TEST_MOD")" \
  "$(page "$OWN_OK" "$(review_entry 11 someone 4242 User CHANGES_REQUESTED "$HEAD" 2026-12-16T11:00:00Z)")"

# Review pagination: the deciding review on the second page.
OTHERS=()
for i in $(seq 1 100); do OTHERS+=("$(review_entry "$i" "user$i" $((1000 + i)) User COMMENTED "$OLD" 2026-12-16T08:00:00Z)"); done
expect 0 "reviews over two pages: the owner's approval on page two passes" "$(page "$TEST_MOD")" \
  "$(page "${OTHERS[@]}")$(page "$(review_entry 200 silencelen "$OWNER" User APPROVED "$HEAD" 2026-12-16T10:00:00Z)")"
expect 1 "reviews over two pages: an approval on page one, changes requested on page two: fails" "$(page "$TEST_MOD")" \
  "$(page "$OWN_OK" "${OTHERS[@]:1}")$(page "$(review_entry 200 silencelen "$OWNER" User CHANGES_REQUESTED "$HEAD" 2026-12-16T11:00:00Z)")"

# Files pagination: the existing test on the second page.
MANY=()
for i in $(seq 1 100); do MANY+=("$(file modified "docs/page$i.md")"); done
expect 1 "files over two pages: a changed test on page two fails" "$(page "${MANY[@]}")$(page "$TEST_MOD")" "$NONE"
expect 0 "files over two pages: the same with the owner's approval passes" "$(page "${MANY[@]}")$(page "$TEST_MOD")" \
  "$(page "$OWN_OK")"
expect 0 "files over two pages: nothing on either page is a test" "$(page "${MANY[@]}")$(page "$NONTEST_MOD")" "$NONE"

# The kinds of change, as GitHub's list names them.
RENAME=$(file renamed core/src/commonTest/kotlin/a/CipherRenamedTest.kt core/src/commonTest/kotlin/a/CipherTest.kt)
MODE=$(file changed scripts/ci/tool.test.sh)
expect 1 "a renamed test needs the approval" "$(page "$RENAME")" "$NONE"
expect 0 "a renamed test with the owner's approval passes" "$(page "$RENAME")" "$(page "$OWN_OK")"
expect 1 "a test moved out of the test folders needs the approval" \
  "$(page "$(file renamed core/src/commonMain/kotlin/b/Cipher2.kt core/src/commonTest/kotlin/a/CipherTest.kt)")" "$NONE"
expect 1 "a test's mode change (status changed) needs the approval" "$(page "$MODE")" "$NONE"
expect 0 "a test's mode change with the owner's approval passes" "$(page "$MODE")" "$(page "$OWN_OK")"
expect 1 "a removed test needs the approval" "$(page "$(file removed server/src/test/kotlin/a/RouteTest.kt)")" "$NONE"
expect 1 "an added junit-platform.properties needs the approval" \
  "$(page "$(file added core/src/jvmTest/resources/junit-platform.properties)")" "$NONE"
expect 0 "a non-test file renamed into a test folder (a new test) passes" \
  "$(page "$(file renamed core/src/commonTest/kotlin/a/MovedTest.kt core/src/commonMain/kotlin/a/Cipher.kt)")" "$NONE"
expect 0 "a copied test (a new file; its source unchanged) passes" \
  "$(page "$(file copied core/src/commonTest/kotlin/a/CopyTest.kt core/src/commonTest/kotlin/a/CipherTest.kt)")" "$NONE"
expect 1 "an unknown status on a test path needs the approval" \
  "$(page "$(file unchanged core/src/commonTest/kotlin/a/CipherTest.kt)")" "$NONE"
expect 1 "a modified test-named file outside the test folders needs the approval" \
  "$(page "$(file modified tools/x/src/main/kotlin/a/HelperTest.kt)")" "$NONE"

# Retargets: an approval counts only when submitted after the pull request's last change of base branch (OWN_OK is at
# 10:00). Two sources are read; a base change in either counts.
RETARGET_0900=$(event 501 base_ref_changed 2026-12-16T09:00:00Z)
RETARGET_1100=$(event 502 base_ref_changed 2026-12-16T11:00:00Z)
TIMELINE=$(page "$RETARGET_1100")
expect 1 "approved, then the pull request was retargeted: fails" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
expect 0 "approved before a retarget, but no existing test changed: passes" "$(page "$NONTEST_MOD")" "$(page "$OWN_OK")"
TIMELINE=$(page "$RETARGET_0900")
expect 0 "retargeted, then approved: passes" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
TIMELINE=$(page "$RETARGET_0900" "$RETARGET_1100")
expect 1 "two retargets, the approval between them: fails" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
TIMELINE=$(page "$RETARGET_1100" "$RETARGET_0900")
expect 1 "two retargets listed out of order, the approval between them: fails" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
TIMELINE=$(page "$(event 503 base_ref_changed 2026-12-16T10:00:00Z)")
expect 1 "retargeted in the same second as the approval: fails (it must be strictly later)" \
  "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
TIMELINE='[]' ISSUE_EVENTS=$(page "$RETARGET_1100")
expect 1 "a retarget only the issue events list shows still cancels the approval" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
ISSUE_EVENTS='[]'
# Events pagination: the retarget on the second page.
OTHER_EVENTS=()
for i in $(seq 1 100); do OTHER_EVENTS+=("$(event "$i" labeled 2026-12-16T08:00:00Z)"); done
TIMELINE="$(page "${OTHER_EVENTS[@]}")$(page "$RETARGET_1100")"
expect 1 "events over two pages: a retarget on page two cancels the approval" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
TIMELINE="$(page "$RETARGET_0900" "${OTHER_EVENTS[@]:1}")$(page "$(event 600 labeled 2026-12-16T11:00:00Z)")"
expect 0 "events over two pages: the retarget on page one is before the approval: passes" \
  "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
# Other events after the approval change nothing, whatever their shape.
TIMELINE=$(page "$(event 701 labeled 2026-12-16T11:00:00Z)" "$(event 702 head_ref_force_pushed 2026-12-16T11:00:00Z)" \
  "$(event 703 renamed 2026-12-16T11:00:00Z)" "$(event 704 automatic_base_change_succeeded 2026-12-16T11:00:00Z)" \
  '{"event":"committed","sha":"abc","message":"m"}' \
  '{"id":705,"event":"reviewed","state":"commented","submitted_at":"2026-12-16T11:00:00Z"}' \
  '{"id":706,"event":"line-commented"}')
expect 0 "other events after the approval are ignored: passes" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
# Events it cannot read stop the check, approved or not, and whether or not a test changed.
TIMELINE='{"message":"Resource not accessible by integration"}'
expect 2 "a timeline that is not an array: fails" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
expect 2 "a timeline that is not an array, no test changed: still fails" "$(page "$NONTEST_MOD")" "$NONE"
TIMELINE=''
expect 2 "an empty timeline file: fails" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
TIMELINE='[]' ISSUE_EVENTS="$(page "$RETARGET_0900")"'{"truncated'
expect 2 "an issue events list cut short mid-page: fails" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
ISSUE_EVENTS='[]' TIMELINE=$(page '{"id":801,"event":"base_ref_changed"}')
expect 2 "a base change without a time: fails" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
TIMELINE=$(page '{"id":802,"event":"base_ref_changed","created_at":"yesterday"}')
expect 2 "a base change with a time it cannot read: fails" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
TIMELINE=$(page '"base_ref_changed"')
expect 2 "an event that is not an object: fails" "$(page "$TEST_MOD")" "$(page "$OWN_OK")"
TIMELINE='[]'

# The pull request, read before and after the lists.
FILES_ONE=$(page "$TEST_MOD")
pull "$HEAD" open main 1 >"$W/pr-ok.json"
pull "$OLD" open main 1 >"$W/pr-moved.json"
pull "$HEAD" closed main 1 >"$W/pr-closed.json"
pull "$HEAD" open other-branch 1 >"$W/pr-other-base.json"
pull "$HEAD" open main 3001 >"$W/pr-3001.json"
expect 0 "the pull request at this head, into main, its files all listed, approved: passes" "$FILES_ONE" \
  "$(page "$OWN_OK")" --pr "$W/pr-ok.json" --pr "$W/pr-ok.json"
expect 2 "the pull request moved to a newer head between the reads: never passes, approved or not" "$FILES_ONE" \
  "$(page "$OWN_OK")" --pr "$W/pr-ok.json" --pr "$W/pr-moved.json"
expect 2 "a closed pull request: never passes" "$FILES_ONE" "$(page "$OWN_OK")" --pr "$W/pr-closed.json"
expect 2 "a pull request into another branch: never passes" "$FILES_ONE" "$(page "$OWN_OK")" --pr "$W/pr-other-base.json"
expect 2 "more changed files than listed (over 3000): no test seen, still cannot pass unapproved" \
  "$(page "$NONTEST_MOD")" "$NONE" --pr "$W/pr-3001.json"
expect 0 "more changed files than listed, but the owner approved this head: passes" \
  "$(page "$NONTEST_MOD")" "$(page "$OWN_OK")" --pr "$W/pr-3001.json"
expect 0 "every changed file listed, none a test: passes" "$(page "$NONTEST_MOD")" "$NONE" --pr "$W/pr-ok.json"

# It never passes what it cannot read.
expect 2 "a files list that is not an array" '{"message":"Not Found"}' "$NONE"
expect 2 "an empty files list file" '' "$NONE"
expect 2 "a renamed entry without previous_filename" "$(page "$(file renamed core/src/commonTest/kotlin/a/X.kt)")" "$NONE"
expect 2 "a files entry without a filename" '[{"status":"modified"}]' "$NONE"
expect 2 "reviews that are not an array" "$(page "$NONTEST_MOD")" '{"message":"Bad credentials"}'
expect 2 "a review without a state" "$(page "$NONTEST_MOD")" '[{"id":1,"user":{"id":88355883,"type":"User"}}]'
expect 2 "a head that is not a full commit id" "$(page "$NONTEST_MOD")" "$NONE" --head main
expect 2 "an owner that is not a numeric id" "$(page "$NONTEST_MOD")" "$NONE" --owner silencelen
expect 2 "an unknown argument" "$(page "$NONTEST_MOD")" "$NONE" --label approved
out=$(bash "$DECIDE" --files "$W/files.json" --reviews "$W/reviews.json" --events "$W/events.json" --head "$HEAD" 2>&1)
rc=$?; ran=$((ran + 1))
if [ "$rc" = 2 ]; then echo "  ok   a missing --owner (exit 2)"; else
  echo "  FAIL a missing --owner: wanted exit 2, got $rc" >&2; printf '%s\n' "$out" >&2; fails=$((fails + 1)); fi
out=$(bash "$DECIDE" --files "$W/files.json" --reviews "$W/reviews.json" --head "$HEAD" --owner "$OWNER" 2>&1)
rc=$?; ran=$((ran + 1))
if [ "$rc" = 2 ]; then echo "  ok   no --events at all (exit 2)"; else
  echo "  FAIL no --events at all: wanted exit 2, got $rc" >&2; printf '%s\n' "$out" >&2; fails=$((fails + 1)); fi

# The workflow's shape: it reads the base commit's scripts only and never the pull request's code.
ran=$((ran + 1))
wf_bad=()
grep -qE '^  pull_request:' "$WORKFLOW" && wf_bad+=("it is triggered by pull_request (which runs the pull request's workflow and code)")
grep -qE '^  pull_request_target:' "$WORKFLOW" || wf_bad+=("no pull_request_target trigger")
grep -qE '^  pull_request_review:' "$WORKFLOW" || wf_bad+=("no pull_request_review trigger")
[ "$(grep -cE 'uses: actions/checkout@' "$WORKFLOW")" = 1 ] || wf_bad+=("not exactly one checkout")
# shellcheck disable=SC2016  # the workflow's own expression text, matched literally
grep -qF 'ref: ${{ github.event.pull_request.base.sha }}' "$WORKFLOW" || wf_bad+=("the checkout is not of the base commit")
grep -qE 'persist-credentials: false' "$WORKFLOW" || wf_bad+=("the checkout keeps credentials")
grep -qE 'uses: [^ ]+@[0-9a-f]{40}( |$)' "$WORKFLOW" || wf_bad+=("an action not pinned by commit")
grep -E 'uses: ' "$WORKFLOW" | grep -vqE '@[0-9a-f]{40}( |$)' && wf_bad+=("an action not pinned by commit")
grep -qE 'head\.(ref|label)|\.title|\.body|commits' "$WORKFLOW" && wf_bad+=("it reads pull-request text")
grep -qE 'secrets\.|actions/cache' "$WORKFLOW" && wf_bad+=("a secret or a cache")
grep -qF "'existing-tests'" "$WORKFLOW" || wf_bad+=("the job is not named existing-tests")
grep -qE '^\s+(contents|pull-requests|issues|[a-z-]+): write' "$WORKFLOW" && wf_bad+=("a write permission")
grep -qE '^    types: \[opened, edited, synchronize, reopened\]$' "$WORKFLOW" \
  || wf_bad+=("pull_request_target does not run on opened, edited (a retarget), synchronize and reopened")
# shellcheck disable=SC2016  # the workflow's own shell text, matched literally
grep -qF 'issues/$PR_NUMBER/timeline' "$WORKFLOW" && grep -qF 'issues/$PR_NUMBER/events' "$WORKFLOW" \
  && grep -qF -- '--events "$d/timeline.json" --events "$d/events.json"' "$WORKFLOW" \
  || wf_bad+=("the pull request's base changes are not read from both the timeline and the issue events")
if [ ${#wf_bad[@]} = 0 ]; then echo "  ok   the workflow checks out only the base commit's scripts, read-only"; else
  printf '  FAIL the workflow: %s\n' "${wf_bad[@]}" >&2; fails=$((fails + 1)); fi

if [ "$fails" != 0 ]; then echo "existing-tests approval self-test: $fails of $ran checks FAILED" >&2; exit 1; fi
echo "existing-tests approval self-test: $ran checks passed"
