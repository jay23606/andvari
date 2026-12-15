#!/usr/bin/env bash
# The Windows release builds leave the Android app out.
#
# scripts/build-windows.ps1 and the Windows release script build the desktop installer and the update-signer on the
# machine that holds the signing key, and pass -PandvariNoAndroid=true to every Gradle run. With it, settings.gradle.kts
# leaves :app-android out of the build, so no plugin that only the Android app applies (the screen images' Paparazzi
# among them) is resolved or run there. This asks Gradle for the project list of this tree twice, and checks that with
# the switch the list has no :app-android but still the desktop app, the update-signer and the shared code, and that
# without it the list is the whole build, :app-android included, with nothing else changed.
#
# ANDVARI_GRADLE=<command> runs Gradle another way: a command that takes Gradle's arguments, prints its output and
# exits with its code (default ./gradlew --console=plain).
set -euo pipefail
cd "$(dirname "$0")/../.."

fail() { echo "    NO-ANDROID BUILD TEST FAILED: $*" >&2; exit 1; }

GRADLE=${ANDVARI_GRADLE:-./gradlew --console=plain}

# projects_of <gradle arguments...> - the build's project paths, one per line, sorted.
projects_of() {
  local out
  # shellcheck disable=SC2086 # ANDVARI_GRADLE is a command line, split on purpose.
  out=$($GRADLE projects "$@" 2>&1) || { printf '%s\n' "$out" >&2; fail "gradle projects $* failed"; }
  printf '%s\n' "$out" | grep -oE "Project '(:[A-Za-z0-9_.-]+)+'" | sed -E "s/^Project '(.*)'\$/\1/" | sort -u
}

with=$(projects_of -PandvariNoAndroid=true)
without=$(projects_of)

for need in :core :app-desktop :tools:update-signer; do
  grep -qxF -- "$need" <<< "$with" || fail "with -PandvariNoAndroid=true the build has no $need: $(echo $with)"
  grep -qxF -- "$need" <<< "$without" || fail "without the switch the build has no $need: $(echo $without)"
done
grep -qxF -- :app-android <<< "$with" && fail "with -PandvariNoAndroid=true the build still includes :app-android: $(echo $with)"
grep -qxF -- :app-android <<< "$without" || fail "without the switch the build no longer includes :app-android: $(echo $without)"
[ "$(grep -vxF -- :app-android <<< "$without")" = "$with" ] \
  || fail "the switch changes more than :app-android: with it $(echo $with); without it $(echo $without)"

echo "    with -PandvariNoAndroid=true the build leaves out :app-android and nothing else ($(wc -l <<< "$with") projects)"
echo "    without it the build is whole, :app-android included ($(wc -l <<< "$without") projects)"
