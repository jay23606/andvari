#!/usr/bin/env bash
# The existing-tests decision for a pull request into main, from what GitHub's API says about it. It passes in two
# cases only:
#   - the pull request changes no existing test (scripts/ci/existing-tests-check.sh --api-files says so); or
#   - the owner approved the pull request's current head.
#
# Usage:
#   scripts/ci/existing-tests-approval.sh --files <files.json> --reviews <reviews.json> --events <events.json>...
#                                         --head <sha> --owner <user-id> [--pr <pull.json>]...
#
#   --files    GET /repos/{owner}/{repo}/pulls/{number}/files, every page (arrays one after another, as
#              gh api --paginate writes them).
#   --reviews  GET /repos/{owner}/{repo}/pulls/{number}/reviews, every page, the same way.
#   --events   the pull request's events, every page, the same way; at least one. The workflow gives two:
#              GET /repos/{owner}/{repo}/issues/{number}/timeline and GET /repos/{owner}/{repo}/issues/{number}/events.
#              Only base_ref_changed events (the pull request was retargeted) are used, from all of them together:
#              GitHub's list of issue event types marks base_ref_changed as carried by the issue events API, and not
#              by the timeline API, so the timeline alone could miss one.
#   --head     the commit this check reports on: the pull request's head when the event fired.
#   --owner    the owner's numeric GitHub user id.
#   --pr       GET /repos/{owner}/{repo}/pulls/{number}, read before and after the lists (give it twice). Each copy
#              must show the same head, an open pull request and main as the base; the last one's changed_files must
#              equal the number of files listed, or the list is treated as unreadable.
#
# The owner's approval is read from the reviews alone, and all of these must hold:
#   - the review is by the account whose NUMERIC id is --owner, an ordinary user account. The login text is never
#     compared, so a renamed account or a look-alike login gains nothing, and no App, bot or other reviewer counts;
#   - the owner's latest review that decides anything is in state APPROVED. Reviews in state APPROVED,
#     CHANGES_REQUESTED and DISMISSED decide; COMMENTED and PENDING do not, as on GitHub itself. "Latest" is by
#     submission time, then by review id. So a later request for changes cancels an approval, and so does a dismissal
#     (a dismissed review's state reads DISMISSED);
#   - that review's commit_id is --head, so an approval of an older commit never carries to a newer one;
#   - that review was submitted after the pull request's last change of base branch, if it ever had one (strictly
#     later, to the second). An approval given while the pull request targeted another branch judged a different
#     diff, so it never carries over a retarget to main. Events that cannot be read stop the check (exit 2).
# Nothing else is read: no label, no comment, no review text, and no text of the pull request (title, body, branch
# names, commit messages).
#
# Exit status: 0 passes; 1 an existing test changed and the owner has not approved this head; 2 the check could not
# tell (bad input, a list it cannot read, a pull request that moved on, is closed or is not into main) and the owner
# has not approved this head. Bad input, reviews or events it cannot read, or a pull request that moved on, is closed
# or is not into main never pass, approved or not.
#
# scripts/ci/existing-tests-approval.test.sh proves each case offline.
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

die() { echo "existing-tests-approval: $*" >&2; exit 2; }

files='' reviews='' head='' owner='' prs=() events=()
while [ $# -gt 0 ]; do
  [ $# -ge 2 ] || die "$1 needs a value"
  case "$1" in
    --files) files="$2" ;;
    --reviews) reviews="$2" ;;
    --events) events+=("$2") ;;
    --head) head="$2" ;;
    --owner) owner="$2" ;;
    --pr) prs+=("$2") ;;
    *) die "unknown argument: $1" ;;
  esac
  shift 2
done
if [ -z "$files" ] || [ -z "$reviews" ] || [ ${#events[@]} = 0 ] || [ -z "$head" ] || [ -z "$owner" ]; then
  die "usage: $0 --files <files.json> --reviews <reviews.json> --events <events.json>... --head <sha>" \
    "--owner <user-id> [--pr <pull.json>]..."
fi
[[ "$head" =~ ^([0-9a-f]{40}|[0-9a-f]{64})$ ]] || die "the head is not a full commit id: '$head'"
[[ "$owner" =~ ^[1-9][0-9]{0,18}$ ]] || die "the owner is not a numeric user id: '$owner'"
command -v jq >/dev/null || die "jq is needed"
for f in "$files" "$reviews" "${events[@]}" ${prs[@]+"${prs[@]}"}; do
  [ -s "$f" ] || die "no such file, or an empty one: $f"
done

# 1. The pull request itself, when given: still open, still into main, still at the head this check reports on.
listed=
for p in ${prs[@]+"${prs[@]}"}; do
  # shellcheck disable=SC2016  # $head is a jq variable
  why=$(jq -r --arg head "$head" '
    if type != "object" then "not a pull request object"
    elif (.head.sha | type) != "string" or .head.sha != $head then "its head is now \(.head.sha), not \($head): a newer run judges the new head"
    elif .state != "open" then "it is not open (state \(.state))"
    elif .base.ref != "main" then "it is not into main"
    elif (.changed_files | type) != "number" then "no changed_files count"
    else "" end' "$p") || die "could not read the pull request in $p"
  [ -z "$why" ] || { echo "existing-tests-approval: the pull request cannot be judged here: $why" >&2; exit 2; }
done
if [ ${#prs[@]} -gt 0 ]; then
  listed=$(jq -s 'map(length) | add // 0' "$files") || die "could not count the files in $files"
  want=$(jq '.changed_files' "${prs[-1]}") || die "could not read changed_files"
fi

# 2. The pull request's last change of base branch, in seconds since 1970; 0 when it never had one. Every page must be
# an array of objects, and every base_ref_changed event must carry a readable time, or the check stops.
since=0
for e in "${events[@]}"; do
  t=$(jq -s '
    if length > 0 and all(.[]; type == "array") then add // [] else error("no pages, or a page that is not an array") end
    | map(if type == "object" then . else error("an event that is not an object") end)
    | map(select(.event == "base_ref_changed")
          | if (.created_at | type) == "string" then .created_at | fromdateiso8601
            else error("a base change without a time") end)
    | max // 0 | floor' "$e") || die "could not read the pull request's events in $e"
  [[ "$t" =~ ^[0-9]+$ ]] || die "could not read the pull request's events in $e"
  [ "$t" -gt "$since" ] && since=$t
done
[ "$since" = 0 ] || echo "the pull request's base branch last changed at $(date -u -d "@$since" +%Y-%m-%dT%H:%M:%SZ)"

# 3. The owner's approval of this head.
# shellcheck disable=SC2016  # $owner, $head and $since are jq variables
approval=$(jq -r -s --arg owner "$owner" --arg head "$head" --argjson since "$since" '
  if length > 0 and all(.[]; type == "array") then add // [] else error("no pages, or a page that is not an array") end
  | map(if type == "object" and (.state | type) == "string" then . else error("a review without a state") end)
  | map(select(.state == "APPROVED" or .state == "CHANGES_REQUESTED" or .state == "DISMISSED"))
  | map(select((.user | type) == "object" and (.user.id | type) == "number" and .user.id == ($owner | tonumber)
               and .user.type == "User"))
  | sort_by([(.submitted_at // ""), (.id // 0)])
  | if length == 0 then "none: the owner has no approving or blocking review on this pull request"
    else last as $r
      | if $r.state != "APPROVED" then "none: the owner'"'"'s latest review is \($r.state)"
        elif $r.commit_id != $head then "none: the owner approved \($r.commit_id), not this head \($head)"
        elif $since > 0 and ((try ($r.submitted_at | fromdateiso8601) catch 0) <= $since) then
          "none: the owner approved this head at \($r.submitted_at), not after the last change of base branch"
        else "approved" end
    end' "$reviews") || die "could not read the reviews in $reviews"

# 4. Whether an existing test changed, by the rules in existing-tests-check.sh.
bash "$HERE/existing-tests-check.sh" --api-files "$files"; tests=$?
if [ "$tests" = 0 ] && [ -n "$listed" ] && [ "$listed" != "$want" ]; then
  echo "existing-tests-approval: GitHub listed $listed changed files but the pull request has $want (over 3000 files," \
    "or the list moved): it cannot be read whole" >&2
  tests=2
fi

if [ "$approval" = approved ]; then
  echo "the owner (user id $owner) approved this head, $head: passes"
  exit 0
fi
echo "owner's approval: $approval"
case "$tests" in
  0) echo "no existing test changed: passes without an approval"; exit 0 ;;
  1) echo "an existing test changed and the owner has not approved this head: fails"; exit 1 ;;
  *) echo "the changed files could not be read whole and the owner has not approved this head: fails"; exit 2 ;;
esac
