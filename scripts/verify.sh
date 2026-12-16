#!/usr/bin/env bash
# andvari verify — the local CI gate. Runs BOTH implementations' test suites off
# the same spec/test-vectors files. Every ship path must pass this first.
# Gradle invocations are flock-serialized per house norm (8-12 GB build hosts).
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LOCK=/tmp/andvari-gradle.lock

echo "==> Release-version consistency (one source of truth: ANDVARI_CLIENT_VERSION)"
# 0.4.0 shipped with SERVER_VERSION and DESKTOP_VERSION still hardcoded to 0.3.0. Those
# Kotlin constants now alias the core const; the Gradle-side literals (android versionName,
# desktop packageVersion) can't import it, so assert they match here — one skew fails the gate.
#
# lit <label> <file> <extended-regex> — pull one "quoted" literal out of a source file. A pattern
# that no longer matches (a Kotlin/TS reformat, a moved const) used to kill the script under
# `set -e` with no output at all; now it says WHICH literal went missing. Patterns tolerate
# arbitrary whitespace around the `=` / `:` so a formatter can't silently blind the gate.
lit() {
  local label="$1" file="$2" re="$3" out=""
  [ -f "$file" ] || { echo "    VERSION GATE: missing ${file#"$REPO_DIR"/}" >&2; exit 1; }
  out=$(grep -oE "$re" "$file" | head -1 | grep -oE '"[^"]+"' | tail -1 | tr -d '"') || true
  [ -n "$out" ] || { echo "    VERSION GATE: no $label literal in ${file#"$REPO_DIR"/} (pattern moved?)" >&2; exit 1; }
  printf '%s' "$out"
}

CORE_VER=$(lit ANDVARI_CLIENT_VERSION "$REPO_DIR/core/src/commonMain/kotlin/io/silencelen/andvari/core/client/AndvariApi.kt" 'ANDVARI_CLIENT_VERSION[[:space:]]*=[[:space:]]*"[^"]+"')
AND_VER=$(lit versionName "$REPO_DIR/app-android/build.gradle.kts" 'versionName[[:space:]]*=[[:space:]]*"[^"]+"')
DESK_VER=$(lit packageVersion "$REPO_DIR/app-desktop/build.gradle.kts" 'packageVersion[[:space:]]*=[[:space:]]*"[^"]+"')
WEB_VER=$(lit CLIENT_VERSION "$REPO_DIR/web/src/api/client.ts" 'CLIENT_VERSION[[:space:]]*=[[:space:]]*"[^"]+"')
# web/package.json sat at a never-maintained 0.0.1 until 0.21.0 (audit hygiene-docs--14). Nothing
# reads it — but a version literal nobody checks is exactly how the other four drifted, so now
# that it carries a real number it joins the gate rather than becoming the next stale one.
PKG_VER=$(lit 'package.json version' "$REPO_DIR/web/package.json" '"version"[[:space:]]*:[[:space:]]*"[^"]+"')
if [ "$CORE_VER" != "$AND_VER" ] || [ "$CORE_VER" != "$DESK_VER" ] || [ "$CORE_VER" != "$WEB_VER" ] || [ "$CORE_VER" != "$PKG_VER" ]; then
  echo "    VERSION SKEW: core=$CORE_VER android=$AND_VER desktop=$DESK_VER web=$WEB_VER pkg=$PKG_VER — bump all to match." >&2
  exit 1
fi

# ...and the lockfiles carry the SAME number twice more (root `version` and `packages[""].version`,
# both written by npm from package.json on every install). `npm ci` never reads either, so nothing
# in the build ever notices when they rot — which is exactly what happened: web/package-lock.json
# sat at 0.24.0 through three fleet bumps while web/package.json said 0.26.3 (audit H87). That is
# the same "a version literal nobody checks is how the other four drifted" shape the block above
# was written for, one file away from it, so the two lock roots join the gate.
#
# Read with node (already a hard prerequisite; no jq dependency) rather than grep, so we compare
# the parsed values and can also catch the rarer half-refresh where the root and the packages[""]
# copy disagree with each other.
lockver() {
  local label="$1" file="$2" out=""
  [ -f "$file" ] || { echo "    VERSION GATE: missing ${file#"$REPO_DIR"/}" >&2; exit 1; }
  out=$(node -p '
    const p = require(process.argv[1]);
    const root = p.version ?? "";
    const self = ((p.packages || {})[""] || {}).version ?? "";
    root === self ? root : "SELF-SKEW:" + root + "/" + self;
  ' "$file" 2>/dev/null) || true
  case "${out:-}" in
    "")            echo "    VERSION GATE: could not parse a root version out of ${file#"$REPO_DIR"/}" >&2; exit 1 ;;
    SELF-SKEW:*)   echo "    VERSION GATE: ${file#"$REPO_DIR"/} disagrees with itself ($label ${out#SELF-SKEW:}) — regenerate it." >&2; exit 1 ;;
  esac
  printf '%s' "$out"
}
WEB_LOCK_VER=$(lockver 'root/packages[""]' "$REPO_DIR/web/package-lock.json")
if [ "$WEB_LOCK_VER" != "$PKG_VER" ]; then
  echo "    LOCKFILE VERSION SKEW: web/package-lock.json says $WEB_LOCK_VER but web/package.json says $PKG_VER." >&2
  echo "    Refresh it without touching the dependency tree:  (cd web && npm install --include=dev --package-lock-only)" >&2
  exit 1
fi

# The CHANGELOG heading is release paperwork, and paperwork is what gets skipped: assert the top
# `## <ver>` matches the fleet the tree actually builds, so a bump without an entry (or an entry
# without a bump) fails here instead of at publish time.
CHANGELOG_VER=$(grep -m1 -oE '^## [0-9]+\.[0-9]+\.[0-9]+' "$REPO_DIR/CHANGELOG.md" | grep -oE '[0-9]+\.[0-9]+\.[0-9]+') || true
if [ "$CHANGELOG_VER" != "$CORE_VER" ]; then
  echo "    CHANGELOG SKEW: top heading is '${CHANGELOG_VER:-<none>}' but the fleet is $CORE_VER — add/retitle the entry." >&2
  exit 1
fi
echo "    all clients report $CORE_VER (CHANGELOG heading agrees; web/package-lock.json root agrees)"

# The extension rides its OWN version track (separate store review cadence), so it is never equated
# with the fleet. Its three hand-edited literals are held in lockstep by extension/src/version.test.ts,
# which the extension leg below runs — no need to re-assert that here.
EXT_VER=$(lit '"version"' "$REPO_DIR/extension/manifest.json" '"version"[[:space:]]*:[[:space:]]*"[^"]+"')

# extension/package-lock.json is the FOURTH copy of that number and the one version.test.ts does
# not hold (it pins manifest.json / manifest.firefox.json / package.json). It happened to be in
# sync at 0.26.0 when H87 was written — the web lock, the same file one directory over, was three
# bumps stale — so it joins here to stay that way.
EXT_LOCK_VER=$(lockver 'root/packages[""]' "$REPO_DIR/extension/package-lock.json")
if [ "$EXT_LOCK_VER" != "$EXT_VER" ]; then
  echo "    LOCKFILE VERSION SKEW: extension/package-lock.json says $EXT_LOCK_VER but extension/manifest.json is $EXT_VER." >&2
  echo "    Refresh it without touching the dependency tree:  (cd extension && npm install --include=dev --package-lock-only)" >&2
  exit 1
fi

# ...but merely PRINTING it is what let the paperwork rot (audit F41): the 0.21.0 heading still read
# "extension 0.20.0" after the extension had shipped 0.20.1 and 0.21.0 into that very section, because
# only the fleet number was ever asserted. So the top heading must NAME the shipped extension version
# too. Read from the first `## ` line whatever its shape — a fleet cut ("· fleet 0.21.0, extension
# 0.21.0") and an extension-only cut ("## extension 0.19.0 … · fleet unchanged at 0.20.0") both carry
# it right there. The bounded [^0-9] run tolerates the "unchanged at" phrasing without letting the
# match wander off into the next number on the line.
CHANGELOG_EXT=$(grep -m1 '^## ' "$REPO_DIR/CHANGELOG.md" \
  | grep -oE 'extension[^0-9]{0,24}[0-9]+\.[0-9]+\.[0-9]+' \
  | grep -oE '[0-9]+\.[0-9]+\.[0-9]+' | tail -1) || true
if [ "$CHANGELOG_EXT" != "$EXT_VER" ]; then
  echo "    CHANGELOG SKEW: top heading names extension '${CHANGELOG_EXT:-<none>}' but extension/manifest.json is $EXT_VER." >&2
  echo "    Name it in the heading — '· fleet $CORE_VER, extension $EXT_VER' when it shipped, or" >&2
  echo "    '· extension unchanged at $EXT_VER' when it did not. A version nobody asserts is the one that goes stale." >&2
  exit 1
fi
echo "    extension track at $EXT_VER (CHANGELOG heading agrees; its 3 literals in lockstep per extension/src/version.test.ts; lock root agrees)"

echo "==> .github/CODEOWNERS is made from the security-path list in docs/REVIEWING.md"
# docs/REVIEWING.md is the one source of the security-path list, and .github/CODEOWNERS is generated from it by
# scripts/ci/gen-codeowners.sh. This makes it again into a temporary file and fails, with the diff, when the
# committed file differs: a list changed without the file, a hand edit, or a new file name in a new spelling.
(cd "$REPO_DIR" && bash scripts/ci/codeowners-match.sh)

echo "==> §5.5 endpoint-agnostic docs (no reference-instance address or private host in current-facing prose)"
# The rule, its scope, its exemptions and its rationale now live in scripts/ci/doc-leak-scan.sh —
# moved out of this file (audit H109) so the pattern can have a self-test. It had been three
# literals over docs/ plus five root files while a release note called it "the whole public tree",
# and the normative spec — never in scope — named the operator's private hosts in MUST-level text.
# It now reads spec/ too, and matches address CLASSES (RFC1918, CGNAT/tailnet) and machine names
# rather than the handful of strings that had already leaked once.
(cd "$REPO_DIR" && bash scripts/ci/doc-leak-scan.sh)
echo "    spec + docs + root/module prose carry no reference-instance address or private host name (7 stated exemptions — see EXEMPT in scripts/ci/doc-leak-scan.sh)"

echo "==> CI tripwires: CodeQL Kotlin-emptiness, doc-leak scanner (fixtures + live tree) and public gate (fixtures) self-tests"
# The G18 tripwire's first version recognised exactly one YAML spelling of the empty Kotlin leg and
# passed four others green (audit H40) — a gate that reports more than it ran. Its fixtures now
# assert the coverage: every fail-* shape must trip, the live workflows must pass. Runs here so a
# narrowing of the tripwire fails the release gate on the box that made the change, not the next
# audit. (CI runs the same two commands from .github/workflows/codeql-tripwire.yml.)
(cd "$REPO_DIR" && bash scripts/ci/codeql-kotlin-tripwire.test.sh)
# Same argument for the §5.5 scanner one section up: its fixtures assert that the widened pattern
# still trips on every leak class and still lets the ratified instance labels through, so a
# narrowing fails here rather than in the next audit.
(cd "$REPO_DIR" && bash scripts/ci/doc-leak-scan.test.sh)
# The hosted public gate (.github/workflows/public-gate.yml) runs the base branch's copy of its scanner on every pull
# request, so a change that narrows a rule has to fail here first, on the machine that made it. Its fixtures prove
# every rule trips and its near miss passes, on throwaway repositories with no network, and that a pull request
# editing the scanner is still judged by the base copy.
(cd "$REPO_DIR" && bash scripts/ci/public-gate.test.sh)
# prune-artifacts.sh --downloads DELETES from a public directory on the instance (audit H107), and
# its retention rule is a handful of regexes plus a keep-set. This drives the whole mode against a
# fake /downloads on tmpfs (via the mode's test-harness env knobs) and asserts the three rules that
# matter: a live-referenced file is never removed even when it is old, a release is kept or dropped
# whole, and operator manifest backups are MOVED out of the web root rather than deleted. Runs here
# so a narrowing fails on the box that made the change, not on the served directory.
(cd "$REPO_DIR" && bash scripts/ci/prune-downloads.test.sh)
# The build-host release scripts (security review 2026-10): package-arch.sh records root:root for
# a non-root build, build-linux.sh's same-build proof covers the whole image, gh-release.sh signs
# with the PINNED key and verifies every .asc before publishing, publish-extension.sh keeps the
# store token off argv, and recovery-drill.sh's banner needs a passing test. Each runs the real
# script in a scratch tree with stubbed tools — no network, no real keys, no gradle.
(cd "$REPO_DIR" && bash scripts/ci/release-scripts.test.sh)
# The self-host deploy kit (security review 2026-10): every documented `docker run … recovery-cli`
# keeps the seed out of docker's log driver, and the entrypoint leaves /data owner-only (0700 dir,
# 0600 database, umask 077 for the server). Reads the live tree and runs the real entrypoint's
# functions against a scratch directory — no docker.
(cd "$REPO_DIR" && bash scripts/ci/deploy-hardening.test.sh)

echo "==> Brand icons match a fresh render of the sources"
# Every rendered icon (web, extension, desktop, the iPhone app icon) is made from the sources under
# assets/brand/ by scripts/gen-brand-icons.sh. The web brand-assets test can only say that each
# rendered file exists, because a picture's pixels cannot be worked out in a unit test, so the
# failure the one-source rule exists to prevent (a source changes and nobody re-renders, or a
# rendered icon is edited by hand) would ship green. `--check` renders into a temporary folder and
# compares the decoded pixels with the committed files, so the renderer itself is the reference.
# Skipped, loudly, where librsvg, ImageMagick or Python's Pillow library are absent: this checks
# committed pictures, not the code under test, and failing a release on a missing package would
# teach the next person to skip the gate.
if command -v rsvg-convert >/dev/null && command -v convert >/dev/null && python3 -I -c 'import PIL' 2>/dev/null; then
  (cd "$REPO_DIR" && bash scripts/gen-brand-icons.sh --check)
  echo "    every rendered icon matches a fresh render of the sources in assets/brand/"
else
  echo "    SKIPPED: rsvg-convert, convert or Python's Pillow library is not installed (apt install librsvg2-bin imagemagick python3-pil)" >&2
fi

echo "==> Open-source notices match what the apps ship"
# assets/notices/NOTICES.txt is made by scripts/gen-notices.py from the dependencies Gradle resolves
# offline for the Android release build, the desktop app and the iPhone framework, and from the
# web's and the extension's package locks. `--check` makes it again and compares byte for byte, so a
# dependency added without new notices, or a hand edit of the file, fails here.
(cd "$REPO_DIR" && python3 -I scripts/ci/gen-notices.test.py)
(cd "$REPO_DIR" && python3 -I scripts/gen-notices.py --check --gradle "flock $LOCK ./gradlew")

echo "==> Native-crypto coordinates come from the version catalog, never a literal"
# One adapter file in :core compiles against BOTH lazysodium artifacts (JVM + Android), so the two
# have to move together — and they were pinned as bare string literals beside a libs.versions.toml
# that already declared them (audit H101). A literal version here is not a style problem: the JVM
# and Android halves silently drifting apart is a crypto-behaviour difference between two clients
# that must derive the same key. Anything but "${libs.versions...}" in the coordinate is refused.
if grep -rnE '"(com\.goterl|net\.java\.dev\.jna):[^"]*:[^"]*[0-9]' --include='*.gradle.kts' "$REPO_DIR" \
     | grep -v 'libs\.versions' ; then
  echo "    NATIVE-CRYPTO PIN: a lazysodium/JNA coordinate above carries a hard-coded version." >&2
  echo "    Declare it in gradle/libs.versions.toml and interpolate \${libs.versions.<name>.get()}." >&2
  exit 1
fi
echo "    lazysodium + JNA coordinates interpolate the catalog"

echo "==> Release PowerShell: parse + the signandvari post-publish read-back invariants"
# The three .ps1 release scripts are edited here and run once per release on the signing
# workstation, by hand, with the key unlocked — so nothing used to catch a Linux-side typo until
# the worst possible moment. This parses them and asserts signandvari.ps1 still reads the published
# channel back after the drop (audit H110: two ceremonies ended green on the signing box while
# /downloads still named the previous release, and prose was the only tripwire both times).
(cd "$REPO_DIR" && bash scripts/ci/powershell-gate.sh)

echo "==> Kotlin: :core + :server + :app-desktop + the tools/ CLIs (RFC pins, vectors, full server integration)"
# :app-desktop:test was missing until 0.20.x — the desktop suites (endpoint-switch token isolation,
# originKey byte-parity, trust gate) had gone 2.5 days stale behind HEAD and, worse, the module was
# never even COMPILED by the gate: a desktop-only regression once got through and was caught by a
# hand-run :app-desktop:classes. `test` compiles it transitively, so that hole closes with it.
#
# :tools:backup-cli and :tools:update-signer were the same hole, found again by an audit. Nothing
# in the build depends on them — `grep -rn 'project(":tools' --include=*.kts` is empty — so neither
# their main nor their test sources were compiled by any automated path, and 16 real tests sat inert
# behind a green banner: the extractor's path-separator sanitizer (`..\..\pwn.bin` must not escape
# outDir), the dump-redacts-secrets default, the no-network-classes-on-the-classpath assert for an
# offline tool, and update-signer's 0600-and-refuse-to-clobber guards over the ONE copy of the
# Ed25519 release-signing root. The harm had already materialized: backup-cli's TestBackups.kt was
# edited 2026-07-16 and had never once been through a compiler in this clone.
#
# The same rule covers the two modules the onboarding and trust design added: :tools:andvari-cli
# (the engine's command-line host, with its own suite) and :tools:hostile-harness (tests only: a
# lying proxy between the real engine and the real server, about four minutes).
#
# :tools:vector-gen ships no suite, so it joins by `classes` — it authors the generated majority of
# the shared vector corpus (the per-file provenance and the counts live in ONE place,
# spec/test-vectors/README.md — an audit found this comment restating them a release behind), and
# a generator that no longer compiles is a generator nobody can regenerate from. :tools:uitest-seed
# (the iPhone UI tests' seeding tool) joins the same way: those tests run on a Mac only, so this is
# the one place a Linux checkout compiles it.
#
# :core:compileCommonMainKotlinMetadata compiles the shared code as the iPhone targets see it: a
# JVM-only call in common code (HashMap.putIfAbsent, Map.toSortedMap) passes every JVM suite here
# and breaks only the iPhone build.
#
# The three installDist tasks build what the web journeys (web/src/journeys/) run: the real server,
# the engine's command-line module and recovery-cli, from this working copy. See the check before the
# TypeScript leg below.
(cd "$REPO_DIR" && flock "$LOCK" ./gradlew :core:compileCommonMainKotlinMetadata :core:jvmTest :server:test \
  :app-desktop:test :tools:recovery-cli:test :tools:backup-cli:test :tools:update-signer:test \
  :tools:andvari-cli:test :tools:hostile-harness:test :tools:vector-gen:classes :tools:uitest-seed:classes \
  :server:installDist :tools:andvari-cli:installDist :tools:recovery-cli:installDist \
  --console=plain -q)

echo "==> Android: :app-android:testDebugUnitTest (originKey byte-parity pins) + assembleDebug (app/autofill compile gate)"
(cd "$REPO_DIR" && flock "$LOCK" ./gradlew :app-android:testDebugUnitTest :app-android:assembleDebug --console=plain -q)

echo "==> The Windows release builds leave the Android app out (-PandvariNoAndroid=true)"
(cd "$REPO_DIR" && ANDVARI_GRADLE="flock $LOCK ./gradlew --console=plain" bash scripts/ci/no-android-build.test.sh)

echo "==> TypeScript: web vitest (RFC pins + vector consumption + the journeys against a real server) + typecheck"
# Every web journey starts the real server and the engine's own command-line module from this working
# copy's Gradle output, and SKIPS itself when either is not built (journeysUnavailable() and
# recoveryCliUnavailable() in web/src/journeys/harness.ts) — and vitest counts a skipped file as a
# pass, so a gate that never built them printed green over every journey. The Kotlin leg above builds
# them; this asserts each one is where harness.ts looks, and that harness.ts still looks there, so a
# moved output fails here rather than turning the journeys into skips.
for p in server/build/install/server/bin/server tools/andvari-cli/build/install/andvari-cli/lib \
         tools/recovery-cli/build/install/recovery-cli/bin/recovery-cli; do
  if ! grep -qF "\"$p\"" "$REPO_DIR/web/src/journeys/harness.ts"; then
    echo "    WEB JOURNEYS: web/src/journeys/harness.ts no longer reads $p — point this check at what it reads now." >&2
    exit 1
  fi
  if [ ! -e "$REPO_DIR/$p" ]; then
    echo "    WEB JOURNEYS WOULD SKIP: $p is missing after the Kotlin leg (its installDist task builds it)." >&2
    exit 1
  fi
done
(cd "$REPO_DIR/web" && npx vitest run --silent && npx tsc --noEmit)

echo "==> Extension: typecheck + node --test (the LIVE browser fill path runs the same shared vectors)"
# `node --test` EXITS 0 WHEN IT COLLECTED NOTHING. Probed on the node this gate runs (v22.23.1):
# `node --test "src/**/*.nosuchtest.ts"` and `node --test "test/**/*.test.ts"` (wrong directory)
# both print `1..0` and exit 0. vitest, one leg above, fails that same case ("No test files found"),
# so the two JS legs of one gate disagree about what "collected nothing" means — and the one that
# stays quiet is the one guarding the browser. Move the suites to a sibling test/ dir (the layout
# every other module uses), rename them off *.test.ts, or land on a node whose glob semantics
# shifted, and every extension test leaves the gate with the final green banner still printing —
# including the extension's ONLY cross-engine crypto proof (crypto.vectors.test.ts) and its entire
# signed-update suite (updateverify.test.ts). Neither the file count nor the runner's own count is
# something the exit code will tell you, so assert both. Floors are set well under the 112 files /
# 1,038 tests of 2026-11-21: they catch a suite that vanished, not one that was pruned.
EXT_FILES=$(find "$REPO_DIR/extension/src" -maxdepth 1 -name '*.test.ts' 2>/dev/null | wc -l) || true
if [ "${EXT_FILES:-0}" -lt 20 ]; then
  echo "    EXT SUITE MISSING: ${EXT_FILES:-0} *.test.ts files under extension/src, expected 20+ — did the suites move?" >&2
  exit 1
fi
EXT_OUT=$( (cd "$REPO_DIR/extension" && npm run typecheck && npm test) 2>&1 ) || { printf '%s\n' "$EXT_OUT" >&2; exit 1; }
# TAP summary line: `npm test` pins --test-reporter=tap (newer Node prints spec even when piped).
EXT_PASS=$(printf '%s\n' "$EXT_OUT" | grep -m1 -oE '^# pass [0-9]+' | grep -oE '[0-9]+') || true
if [ "${EXT_PASS:-0}" -lt 200 ]; then
  printf '%s\n' "$EXT_OUT" >&2
  echo "    EXT SUITE NOT COLLECTED: node --test reported ${EXT_PASS:-0} passing tests over $EXT_FILES files, expected 200+ — the glob found (nearly) nothing." >&2
  exit 1
fi
echo "    $EXT_PASS tests passed across $EXT_FILES files"

echo "==> Extension: the release packaging's checks (every target built as it ships; content.js under its cap)"
# The 0.30.0 release check: package.mjs refused the Chrome and Firefox builds (dist/content.js over CONTENT_JS_CAP)
# while this gate was green, because nothing here built them the way the packaging does. `--check` builds every
# target with RELEASE=1, Safari's too, and applies the packaging's refusals without zipping (the tests ran above; the
# A15 release check stays the packaging's own, see releasegate.test.ts).
(cd "$REPO_DIR/extension" && node package.mjs --check)

# Tag state — ADVISORY (never fails the gate; it is offline and says nothing about the code).
# Releases were being tagged from somewhere other than the build host and never fetched back, so
# this clone — the one that runs every release script — could not answer "what is released" from
# its own git state. Surface the drift where the operator is already looking.
if git -C "$REPO_DIR" rev-parse -q --verify "refs/tags/v$CORE_VER" >/dev/null 2>&1; then
  echo "==> tag state: v$CORE_VER present locally"
else
  echo "==> tag state: NO local tag v$CORE_VER"
  echo "    if it was cut elsewhere:  git fetch --tags origin"
  echo "    if it is not cut at all:  git tag -a v$CORE_VER -m 'andvari $CORE_VER' && git push origin v$CORE_VER"
fi

echo "==> verify: Kotlin + TypeScript green off the same spec/test-vectors; server + crypto suites pass"
echo "    (scripts/e2e.sh builds and runs only the web journeys against a real server, and fails if one skips)"
