#!/usr/bin/env bash
# The closed-test passkey mode, end to end, with the real Gradle build (the unit tests read the build file and its
# twinned decision; this runs the build itself). Not part of scripts/verify.sh: it configures the build about twenty
# times, and with --full it builds two release bundles. Run it on a release commit, and once before and once after the
# change that adds the mode.
#
#   bash scripts/ci/closed-test-passkeys.e2e.sh [--full]
#
#   GRADLE       the Gradle command (default ./gradlew), e.g. a wrapper that takes a build slot first
#   GRADLE_ARGS  more arguments for every run, split on spaces (e.g. "--offline --no-daemon")
#
# What it checks, each by the build's own answer:
#   1. The mode is refused, at configuration, before any task, with a line naming it: with an APK task, a debug task,
#      a test task, the bundle task spelt another way or beside another task, any -x, another value, or another property
#      beside it. The retired testers' property, with any value, stops the build first, with a line naming that property.
#   2. The mode on the release bundle task alone is accepted, and the tasks that run (a dry run) make no APK and touch
#      no debug variant.
#   3. Nothing but the command line asks for it: Gradle's project-property environment variable, a system property in
#      GRADLE_OPTS or on the command line (-D), the build script's own variable: the release variant's resource values
#      (written by :app-android:writeReleaseResValuesForTests, which runs no release task) then hold the switch on, as
#      in every build, and no mark. The retired testers' property stops that task's build too.
#   4. (--full) The bundle made with the mode passes scripts/passkeys-switch.sh --expect-closed-test and fails the plain
#      check; the bundle made without it passes the plain check and fails --expect-closed-test. Both are built with no
#      release keystore (ANDVARI_KEYSTORE_PROPERTIES points at a file that does not exist), so nothing is signed.
# A gradle.properties file (the project's or the build host's) is not tried: writing one would touch a file other
# builds read. The unit tests pin that the decision is given the command line alone.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT" || exit 2
GRADLE="${GRADLE:-./gradlew}"
read -r -a EXTRA <<<"${GRADLE_ARGS:-}"
MODE="andvari.closedTestPasskeys"      # the mode's property, as in the unit tests' seam
MODE_ON="true"
RETIRED="andvari.passkeysForTesting"  # the retired testers' property, which stops every build
MARK="closed_test_build"
EXPECT="--expect-closed-test"
BUNDLE=":app-android:bundleRelease"
BUILD_SCRIPT_ENV="ANDVARI_CLOSED_TEST_PASSKEYS"
FULL=0
[ "${1:-}" = "--full" ] && FULL=1

W="$(mktemp -d)"
trap 'rm -rf -- "$W"' EXIT
FAILED=0
fail() { echo "    FAIL: $*" >&2; FAILED=1; }
NOKEY="$W/no-such-keystore.properties"

# gradle <log> <env assignments...> -- <args...>: runs the build, its output in <log>; returns its exit status.
gradle() {
  local log="$1"; shift
  local envs=()
  while [ "$#" -gt 0 ] && [ "$1" != "--" ]; do envs+=("$1"); shift; done
  shift
  env ANDVARI_KEYSTORE_PROPERTIES="$NOKEY" "${envs[@]}" "$GRADLE" --console=plain "${EXTRA[@]}" "$@" >"$log" 2>&1
}

n=0
refused() { # refused <why> <args...>: the build stops at configuration with a line naming the mode
  local why="$1"; shift
  n=$((n + 1)); local log="$W/refused-$n.log"
  if gradle "$log" -- --dry-run "$@"; then
    fail "accepted, not refused: $why ($*)"
  elif ! grep -q -F "$MODE" "$log"; then
    fail "failed, but no line names $MODE: $why ($*); see the end of the log:"; tail -5 "$log" >&2
  fi
}
retired() { # retired <why> <args...>: the build stops at configuration with a line naming the retired property
  local why="$1"; shift
  n=$((n + 1)); local log="$W/retired-$n.log"
  if gradle "$log" -- --dry-run "$@"; then
    fail "accepted, not refused: $why ($*)"
  elif ! grep -q -F "$RETIRED" "$log"; then
    fail "failed, but no line names $RETIRED: $why ($*); see the end of the log:"; tail -5 "$log" >&2
  fi
}

echo "==> 1. the mode is refused with anything but the release bundle task alone"
refused "the release APK task"     ":app-android:assembleRelease" "-P$MODE=$MODE_ON"
refused "the debug APK task"       ":app-android:assembleDebug" "-P$MODE=$MODE_ON"
refused "the debug bundle task"    ":app-android:bundleDebug" "-P$MODE=$MODE_ON"
refused "a test task"              ":app-android:testDebugUnitTest" "-P$MODE=$MODE_ON"
refused "the task without a path"  "bundleRelease" "-P$MODE=$MODE_ON"
refused "an abbreviated task"      ":app-android:bR" "-P$MODE=$MODE_ON"
refused "beside an APK task"       "$BUNDLE" ":app-android:assembleRelease" "-P$MODE=$MODE_ON"
refused "the words check left out" "$BUNDLE" "-x" ":checkReleaseWording" "-P$MODE=$MODE_ON"
refused "another value"            "$BUNDLE" "-P$MODE=TRUE"
refused "no value"                 "$BUNDLE" "-P$MODE"
retired "the testers' property"    "$BUNDLE" "-P$MODE=$MODE_ON" "-P$RETIRED=true"
retired "the testers' property off" "$BUNDLE" "-P$MODE=$MODE_ON" "-P$RETIRED=false"
refused "another application id"   "$BUNDLE" "-P$MODE=$MODE_ON" "-PandvariApplicationId=com.example.other"

echo "==> 2. the mode on the release bundle task alone is accepted, and runs no APK or debug task"
# A release task whose name only carries the word after the variant (such as stripReleaseDebugSymbols, which handles the
# release build's native debug symbols) belongs to the release variant and is not a debug task.
log="$W/accepted.log"
if gradle "$log" -- --dry-run "$BUNDLE" "-P$MODE=$MODE_ON"; then
  bad="$(grep -E '^:[^ ]+ SKIPPED$' "$log" | awk '{print $1}' | grep -E ':(assemble|package|install)(Release|Debug)$|Debug' | grep -vE '^:[^ ]*Release[^ ]*Debug[^ ]*$' || true)"
  [ -z "$bad" ] || fail "the closed-test bundle's run would also run: $bad"
  grep -q -E "^$BUNDLE SKIPPED$" "$log" || fail "the dry run does not list $BUNDLE"
else
  fail "the mode on $BUNDLE alone is refused:"; tail -5 "$log" >&2
fi

# values <log> <env assignments...> -- <args...>: writes the release variant's resource values and prints the file.
values() {
  local log="$1"; shift
  local out="$ROOT/app-android/build/test-inputs/releaseResValues.properties"
  rm -f -- "$out"
  gradle "$log" "$@" :app-android:writeReleaseResValuesForTests || { echo "BUILD FAILED"; return 1; }
  cat -- "$out"
}

echo "==> 3. nothing but the command line asks for the mode"
check_off() { # check_off <why> <env assignments...> -- <args...>
  local why="$1"; shift
  n=$((n + 1))
  local got
  got="$(values "$W/values-$n.log" "$@")" || { fail "$why: the build failed"; tail -5 "$W/values-$n.log" >&2; return; }
  printf '%s\n' "$got" | grep -q -x 'bool.passkeys_switch=true' || fail "$why: the release switch is not on: $got"
  printf '%s\n' "$got" | grep -q -F "$MARK" && fail "$why: the release variant carries the mark: $got"
}
check_off "nothing given" --
check_off "Gradle's project-property variable" "ORG_GRADLE_PROJECT_$MODE=$MODE_ON" --
check_off "a system property in GRADLE_OPTS" "GRADLE_OPTS=-Dorg.gradle.project.$MODE=$MODE_ON" --
check_off "the build script's own variable" "$BUILD_SCRIPT_ENV=$MODE_ON" --
check_off "a system property on the command line" -- "-Dorg.gradle.project.$MODE=$MODE_ON"
check_off "a system property of the mode's own name" -- "-D$MODE=$MODE_ON"
retired "the testers' property on the values task" ":app-android:writeReleaseResValuesForTests" "-P$RETIRED=true"

if [ "$FULL" = 1 ]; then
  echo "==> 4. the two bundles, built, and the two checks"
  bundle() { # bundle <name> <args...>: builds the release bundle and copies it to $W/<name>.aab
    local name="$1"; shift
    gradle "$W/$name.log" -- "$BUNDLE" "$@" || { fail "$name: the build failed"; tail -5 "$W/$name.log" >&2; return 1; }
    local made
    made="$(ls -1t "$ROOT"/app-android/build/outputs/bundle/release/*.aab 2>/dev/null | head -1)"
    [ -n "$made" ] || { fail "$name: no bundle"; return 1; }
    cp -- "$made" "$W/$name.aab"
  }
  if bundle closed "-P$MODE=$MODE_ON"; then
    bash scripts/passkeys-switch.sh "$EXPECT" "$W/closed.aab" >/dev/null 2>&1 || fail "the closed-test bundle fails $EXPECT"
    bash scripts/passkeys-switch.sh "$W/closed.aab" >/dev/null 2>&1 && fail "the closed-test bundle passes the plain check"
  fi
  if bundle ordinary; then
    bash scripts/passkeys-switch.sh "$W/ordinary.aab" >/dev/null 2>&1 || fail "the ordinary bundle fails the plain check"
    bash scripts/passkeys-switch.sh "$EXPECT" "$W/ordinary.aab" >/dev/null 2>&1 && fail "the ordinary bundle passes $EXPECT"
  fi
fi

if [ "$FAILED" = 0 ]; then echo "closed-test passkeys: all checks passed"; else echo "closed-test passkeys: FAILED" >&2; fi
exit "$FAILED"
