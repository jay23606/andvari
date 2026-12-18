#!/usr/bin/env bash
# Build an andvari Android APK (release by default) and write dist/latest.json.
# Release signing reads the build host's ~/.andvari/keystore.properties (absent → unsigned).
# versionCode = seconds since 2026-01-01 (monotonic across build hosts).
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VARIANT="${1:-release}"
LOCK=/tmp/andvari-gradle.lock
EPOCH_2026=1767225600
# ONE build instant, three encodings in latest.json (versionCode, timestamp, builtAt). Derive them
# all from this single stamp — reading the clock again at manifest-write time let builtAt drift
# minutes past the versionCode on a slow build.
BUILT_AT_EPOCH=$(date +%s)
VERSIONCODE=$(( BUILT_AT_EPOCH - EPOCH_2026 ))

# The passkeys testing property is retired: passkeys are on in every build, and app-android/build.gradle.kts stops when
# it is given. This script refuses to run while the property is in its arguments (in any place and spelling: -P,
# --project-prop, --project-prop=) or anywhere in its environment (ANDVARI_PASSKEYS_FOR_TESTING, ORG_GRADLE_PROJECT_...,
# GRADLE_OPTS and the like), before any build starts. After the build it also reads the switch out of the APK itself
# (scripts/passkeys-switch.sh) and publishes nothing unless it is on.
names_passkeys_testing() {
  local a
  for a in "$@"; do case "$a" in *passkeysForTesting*) return 0 ;; esac; done
  return 1
}
if [ -n "${ANDVARI_PASSKEYS_FOR_TESTING:-}" ] || names_passkeys_testing "$@" || names_passkeys_testing "$(env)"; then
  echo "[build] ERROR: the passkeys testing property (andvari.passkeysForTesting) is set, but it is retired, as passkeys are on in every build: refusing to build." >&2
  exit 1
fi
# The closed-test mode (-Pandvari.closedTestPasskeys=true) makes only the release app bundle for Google Play's closed
# test, with passkeys on and a mark that the release checks refuse. This script makes APKs and never passes its
# arguments to Gradle, but it refuses the mode just as plainly: in its arguments in any spelling and value, and in its
# environment (ANDVARI_CLOSED_TEST_PASSKEYS, ORG_GRADLE_PROJECT_..., GRADLE_OPTS and the like), before any build starts.
# After the build, the switch check below refuses an APK that carries the mark.
names_closed_test() {
  local a
  for a in "$@"; do case "$a" in *closedTestPasskeys* | *CLOSED_TEST_PASSKEYS*) return 0 ;; esac; done
  return 1
}
if [ -n "${ANDVARI_CLOSED_TEST_PASSKEYS+set}" ] || names_closed_test "$@" || names_closed_test "$(env)"; then
  echo "[build] ERROR: the closed-test mode (andvari.closedTestPasskeys) is asked for; it makes only the Play closed-test app bundle, never the APK people install: refusing to build." >&2
  exit 1
fi

case "$VARIANT" in
  release) TASK=":app-android:assembleRelease"; APK_DIR="release" ;;
  debug)   TASK=":app-android:assembleDebug";   APK_DIR="debug" ;;
  *) echo "usage: build.sh [release|debug]"; exit 1 ;;
esac

echo "[build] $VARIANT versionCode=$VERSIONCODE"
(cd "$REPO_DIR" && ANDVARI_VERSIONCODE="$VERSIONCODE" flock "$LOCK" ./gradlew "$TASK" -q)

BUILT_APK="$(ls -1t "$REPO_DIR"/app-android/build/outputs/apk/$APK_DIR/*.apk | head -1)"
# Gradle's output can be written again by another build in this tree (the lock covers only this script's build), so
# the APK is copied once, right away, into a private folder, and that one copy is checked, verified and published.
STAGE_DIR="$(mktemp -d)"
trap 'rm -rf -- "$STAGE_DIR"' EXIT
SRC_APK="$STAGE_DIR/checked.apk"
cp -- "$BUILT_APK" "$SRC_APK"
# The APK just built must say, in its own resource table, that the passkeys switch is on, and carry no closed-test mark:
# read before it is checked, copied to dist/ or named in a manifest, so no other build is ever published from here.
# Sourced for its functions only: without PASSKEYS_SWITCH_LIB_ONLY=1 (set here, not exported) the file would check
# this script's own arguments.
PASSKEYS_SWITCH_LIB_ONLY=1
# shellcheck source=passkeys-switch.sh
. "$REPO_DIR/scripts/passkeys-switch.sh"
if ! passkeys_switch_on "$SRC_APK"; then
  echo "[build] ERROR: $BUILT_APK does not prove the passkeys switch on: refusing; nothing written to dist/." >&2
  exit 1
fi
# A release build with no keystore is unsigned — refuse to ship it. apksigner is the ONLY authority:
# the old `META-INF/*.RSA` pre-check was a v1/jar-signing artifact that modern v2/v3-only signing
# never emits, so it matched nothing and short-circuited the real check. The path is discovered
# rather than pinned (an SDK bump used to break it), and "tool missing" is now a distinct error from
# "APK unsigned" — swallowing apksigner's stderr made the two indistinguishable.
if [ "$VARIANT" = "release" ]; then
  APKSIGNER="${APKSIGNER:-$(command -v apksigner || true)}"
  for d in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" /opt/android-sdk "$HOME/Android/Sdk"; do
    [ -n "$APKSIGNER" ] && break
    [ -n "$d" ] || continue
    APKSIGNER="$(ls -1 "$d"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -1 || true)"
  done
  [ -n "$APKSIGNER" ] || {
    echo "[build] ERROR: apksigner not found — cannot prove the release APK is signed." >&2
    echo "        set APKSIGNER=/path/to/apksigner, or ANDROID_HOME to an SDK with build-tools." >&2
    exit 1
  }
  if ! "$APKSIGNER" verify "$SRC_APK" >/dev/null; then
    echo "[build] ERROR: release APK is UNSIGNED (keystore.properties missing?) — refusing." >&2
    exit 1
  fi
fi

VERSIONNAME="$(grep 'versionName =' "$REPO_DIR/app-android/build.gradle.kts" | head -1 | grep -oE '"[^"]+"' | tr -d '"')"
mkdir -p "$REPO_DIR/dist"
DIST_APK="$REPO_DIR/dist/Andvari-$VARIANT-$VERSIONCODE.apk"
cp "$SRC_APK" "$DIST_APK"
# The sha256 and the size in the manifest are those of the private copy, the bytes that were checked, never read back
# from dist/, where another writer could have changed the file since the copy.
SHA="$(sha256sum "$SRC_APK" | cut -d' ' -f1)"
SIZE_BYTES="$(stat -c%s "$SRC_APK")"

MANIFEST="$REPO_DIR/dist/latest.json"
[ "$VARIANT" = "debug" ] && MANIFEST="$REPO_DIR/dist/latest-debug.json"
cat > "$MANIFEST" <<EOF
{
  "versionCode": $VERSIONCODE,
  "versionName": "$VERSIONNAME",
  "apk": "$(basename "$DIST_APK")",
  "sha256": "$SHA",
  "timestamp": $BUILT_AT_EPOCH,
  "builtAt": "$(date -u -d "@$BUILT_AT_EPOCH" +%Y-%m-%dT%H:%M:%SZ)",
  "sizeBytes": $SIZE_BYTES
}
EOF
echo "[build] $DIST_APK ($(du -h "$DIST_APK" | cut -f1)), manifest $MANIFEST"
