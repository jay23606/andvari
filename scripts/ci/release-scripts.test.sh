#!/usr/bin/env bash
# Fixture-driven tests for the build-host release scripts (security review 2026-10).
#
# Each of these scripts runs once per release, on the build host, with real keys and real store
# credentials, so a regression in one is found at the worst moment or not at all. Every section
# below drives the REAL script inside a scratch repo tree (the scripts find their repo through
# their own location) with stubbed external tools, and asserts one property:
#
#   package-arch.sh     (c02) a package built by a NON-root user still records every member, in the
#                             tar and in .MTREE, as root:root — libalpm installs the recorded owner.
#   build-linux.sh      (c06) the "deb and app-image are one build" proof covers the WHOLE image: a
#                             stale image that differs only in a non-app-desktop jar is refused, a
#                             --skip-gradle image of another version is refused, and two copies of
#                             one build whose jars were re-packed with fresh timestamps still pass.
#                             (A13 review I1) The jar comparison holds under an awk without interval
#                             expressions, and a jar unzip cannot list is a refusal, not a match.
#                             ANDVARI_RELEASE_JDK, when set, is the Gradle run's JAVA_HOME and its
#                             -Porg.gradle.java.installations.paths, one argument with a space in it.
#   gh-release.sh      (c07) SHA256SUMS is signed by the PINNED release key even when gpg's default
#                             key is another one, and every .asc is verified against that key
#                             BEFORE the release is created: a stale .asc, or one by another key,
#                             stops the run with nothing published. It also prints the ceremony
#                             line `signandvari <ver> -Commit <sha>`, and the release notes carry
#                             the pinned desktop runtime as one field line. A runtime pin with any
#                             field still marked as not set stops a real run with nothing created;
#                             a --dry-run warns in one line and goes on. The release is created only
#                             from a tag already on GitHub (--verify-tag): when the tag is not there,
#                             the create step fails and the run stops with nothing edited or uploaded.
#   release-spec.sh           the same runtime pin rule: a real run refuses an unfilled pin before
#                             it looks at any artifact, a --dry-run warns in one line and goes on,
#                             --dry-run never publishes, and it writes its spec beside --out as
#                             <name>.dry-run.json, leaving a spec at --out as it was.
#   publish-extension.sh (q22) the minted Chrome Web Store access token is never on curl's argv.
#                             --chrome sends the store's own package, the one
#                             andvari-extension-chrome-store-<version>.<n>.zip, for any n: before any network call
#                             it refuses a run with only the sideload zip, two store packages, or a package whose
#                             manifest is not version <version>.<n> with version_name <version> or carries an
#                             update_url; --dry-run names the package it would send, and a refusal still lets the
#                             Firefox leg run.
#   recovery-drill.sh   (q21) "RECOVERY DRILL PASSED" is printed only when vitest reports both
#                             journey files run and exactly the script's count of passing cases; an
#                             all-skipped run, a missing file or a run one case short fails.
#   publish-extension.sh      --firefox hands web-ext the AMO key and secret in npx's environment
#                             only: neither one is ever in env's or npx's argument list.
#
# RELEASE_SCRIPTS_SRC=<dir> runs the sections against another copy of scripts/ (used to show each
# one failing against the pre-fix scripts). Needs: bsdtar, zstd, dpkg-deb, gpg, unzip, python3,
# setpriv (the non-root package build is skipped, loudly, without it or when not run as root).
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SRC="${RELEASE_SCRIPTS_SRC:-$ROOT/scripts}"
FAILED=0
fail() { echo "    FAIL: $*" >&2; FAILED=1; }

W="$(mktemp -d)"; chmod 755 "$W"
cleanup() { rm -rf "$W"; }
trap cleanup EXIT

# fakerepo <dir> <script>... — a repo skeleton carrying copies of the named scripts.
fakerepo() {
  local d="$1"; shift
  mkdir -p "$d/scripts"
  for s in "$@"; do cp "$SRC/$s" "$d/scripts/$s"; done
}

# mkjar <path> <stamp YYYY> <name=content>... — a real zip, entries dated <stamp>.
mkjar() {
  python3 - "$@" <<'PY'
import sys, zipfile
path, year, *entries = sys.argv[1:]
with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
    for e in entries:
        name, content = e.split("=", 1)
        zi = zipfile.ZipInfo(name, date_time=(int(year), 1, 2, 3, 4, 6))
        z.writestr(zi, content)
PY
}

# ============================================================== package-arch.sh (c02) =========
echo "==> release scripts: package-arch.sh records root:root when built by a non-root user"
if [ "$(id -u)" = 0 ] && command -v setpriv >/dev/null 2>&1; then
  PA="$W/pa"; mkdir -p "$PA/img/bin" "$PA/img/lib/app" "$PA/out" "$PA/tmp"
  cp "$SRC/package-arch.sh" "$PA/package-arch.sh"
  printf '#!/bin/sh\necho hi\n' > "$PA/img/bin/owntest"; chmod 755 "$PA/img/bin/owntest"
  printf 'jar\n' > "$PA/img/lib/app/owntest.jar"
  chmod -R a+rX "$PA"; chown -R 65534:65534 "$PA/out" "$PA/tmp"
  if out="$(cd "$PA" && setpriv --reuid=65534 --regid=65534 --clear-groups env HOME="$PA/tmp" TMPDIR="$PA/tmp" \
            bash "$PA/package-arch.sh" --app-image "$PA/img" --name owntest --version 1.0.0 \
              --desc "ownership test" --url https://example.invalid --out "$PA/out" 2>&1)"; then
    P="$PA/out/owntest-1.0.0-1-x86_64.pkg.tar.zst"
    bad="$(bsdtar --numeric-owner -tvf "$P" | awk '$3 != "0" || $4 != "0"')"
    [ -z "$bad" ] || fail "package-arch.sh as uid 65534 recorded non-root owners in the tar:
$bad"
    bad="$(bsdtar -tvf "$P" | awk '$3 != "root" || $4 != "root"')"
    [ -z "$bad" ] || fail "package-arch.sh as uid 65534 recorded non-root owner NAMES in the tar"
    bsdtar -xOf "$P" .MTREE | gzip -dc | grep -oE '(^| )(uid|gid)=[0-9]+' | grep -vqE '=0$' \
      && fail "package-arch.sh as uid 65534 recorded a non-root uid/gid in .MTREE (pacman -Qkk would call it consistent)"
  else
    fail "package-arch.sh failed when run as uid 65534: $out"
  fi
  # The script's own --self-test, as the same non-root user: it now asserts ownership itself.
  (cd "$PA" && setpriv --reuid=65534 --regid=65534 --clear-groups env HOME="$PA/tmp" TMPDIR="$PA/tmp" \
     bash "$PA/package-arch.sh" --self-test >/dev/null 2>&1) || fail "package-arch.sh --self-test fails as a non-root user"
else
  echo "    SKIP: not root or no setpriv — the non-root package build cannot be exercised here."
fi

# ============================================================== build-linux.sh (c06) ==========
echo "==> release scripts: build-linux.sh proves the deb and the app-image are one build, whole"
BL="$W/bl"; fakerepo "$BL" build-linux.sh package-arch.sh
mkdir -p "$BL/app-desktop" "$BL/core/src/commonMain/kotlin/io/silencelen/andvari/core/client"
printf 'packageVersion = "9.9.9"\n' > "$BL/app-desktop/build.gradle.kts"
printf 'const val ANDVARI_CLIENT_VERSION = "9.9.9"\n' > "$BL/core/src/commonMain/kotlin/io/silencelen/andvari/core/client/AndvariApi.kt"
printf 'GPL text\n' > "$BL/LICENSE"
BIN="$BL/app-desktop/build/compose/binaries/main"

# image <dir> <core-content> <stamp> <hash-suffix> — one app-image tree.
image() {
  local d="$1" core="$2" stamp="$3" h="$4"
  rm -rf "$d"; mkdir -p "$d/bin" "$d/lib/app" "$d/lib/runtime/lib"
  printf '#!/bin/sh\nexec true\n' > "$d/bin/andvari"; chmod 755 "$d/bin/andvari"
  mkjar "$d/lib/app/app-desktop-0123456789abcdef0123456789abcdef.jar" 2026 "Main.class=main-v1"
  mkjar "$d/lib/app/core-jvm-fedcba9876543210fedcba9876543210.jar" 2026 "Core.class=$core"
  # re-packed per target with a fresh timestamp and therefore a fresh name hash (the skiko stub)
  mkjar "$d/lib/app/skiko-awt-runtime-linux-x64-0.8.18-$h.jar" "$stamp" "META-INF/MANIFEST.MF=Manifest-Version: 1.0"
  printf '[Application]\napp.classpath=$APPDIR/skiko-awt-runtime-linux-x64-0.8.18-%s.jar\n' "$h" > "$d/lib/app/andvari.cfg"
  printf 'runtime\n' > "$d/lib/runtime/lib/libjvm.so"
  ln -s libjvm.so "$d/lib/runtime/lib/libjvm-link.so"
}
# mkdeb <image-dir> — a deb carrying that image under /opt/andvari, plus the deb-only metadata.
mkdeb() {
  local img="$1" r="$W/debroot"
  rm -rf "$r"; mkdir -p "$r/DEBIAN" "$r/opt" "$BIN/deb"
  cp -a "$img" "$r/opt/andvari"
  printf '[Desktop Entry]\n' > "$r/opt/andvari/lib/andvari-andvari.desktop"
  mkdir -p "$r/opt/andvari/share/doc"; printf 'copyright\n' > "$r/opt/andvari/share/doc/copyright"
  cat > "$r/DEBIAN/control" <<CTL
Package: andvari
Version: 9.9.9-1
Architecture: amd64
Maintainer: Test <t@example.invalid>
Depends: libc6, zlib1g
Description: andvari test build
CTL
  rm -f "$BIN"/deb/*.deb
  dpkg-deb --root-owner-group -b "$r" "$BIN/deb/andvari_9.9.9-1_amd64.deb" >/dev/null
}
jpstate() { printf '<jpackage-state><app-version>%s</app-version></jpackage-state>\n' "$1" > "$BIN/app/andvari/lib/app/.jpackage.xml"; }
bl() { (cd "$BL" && HOME="$W/home" ANDVARI_GRADLE_LOCK="$W/gradle.lock" \
        bash scripts/build-linux.sh --skip-gradle --no-sign --stage "$W/bl-stage" 2>&1); }

# (a) one build: the deb's copy and the app-image differ only by the per-target skiko re-pack.
image "$W/img-deb" core-v1 2026 a3100d18fbdbed5ddfea8111cbc29d7
mkdeb "$W/img-deb"
image "$BIN/app/andvari" core-v1 2025 72be21dd83d18946fd6e9b8e1e9bbe6; jpstate 9.9.9
out="$(bl)" || fail "build-linux.sh refused two copies of ONE build (jars re-packed with new timestamps):
$out"
# (b) a stale image: same app-desktop jar, a DIFFERENT core jar.
image "$BIN/app/andvari" core-v0-STALE 2025 72be21dd83d18946fd6e9b8e1e9bbe6; jpstate 9.9.9
out="$(bl)" && fail "build-linux.sh packaged a stale app-image whose core jar differs from the deb's"
printf '%s\n' "$out" | grep -q 'DIFFERENT builds' || fail "the stale-core refusal does not say why:
$out"
# (c) --skip-gradle with an image that declares another version.
image "$BIN/app/andvari" core-v1 2025 72be21dd83d18946fd6e9b8e1e9bbe6; jpstate 9.9.8
out="$(bl)" && fail "build-linux.sh --skip-gradle accepted an app-image that declares version 9.9.8"
printf '%s\n' "$out" | grep -q 'stale app-image' || fail "the stale-version refusal does not say why:
$out"
# (d) A13 review I1: under an awk WITHOUT interval expressions (mawk before 20200717 reads `{8}`
# literally) the stale core jar of (b) must still be caught. The shim below is that awk: it escapes
# every `{n}` / `{n,m}` that follows a bracket expression or a group, so it matches literally, and
# runs everything else on the real awk. Before I1 the CRC filter matched nothing there, every jar
# hashed the same empty list, and the stale image passed.
REAL_AWK="$(command -v awk)"
mkdir -p "$W/oldawk"
cat > "$W/oldawk/awk" <<'SHIM'
#!/usr/bin/env python3
import os, re, sys
real = os.environ["REAL_AWK"]
args = [re.sub(r'([\])])\{([0-9]+(,[0-9]*)?)\}', r'\1\\{\2\\}', a) for a in sys.argv[1:]]
os.execv(real, [real] + args)
SHIM
chmod 755 "$W/oldawk/awk"
bl_oldawk() { (cd "$BL" && PATH="$W/oldawk:$PATH" REAL_AWK="$REAL_AWK" HOME="$W/home" ANDVARI_GRADLE_LOCK="$W/gradle.lock" \
        bash scripts/build-linux.sh --skip-gradle --no-sign --stage "$W/bl-stage" 2>&1); }
image "$BIN/app/andvari" core-v0-STALE 2025 72be21dd83d18946fd6e9b8e1e9bbe6; jpstate 9.9.9
out="$(bl_oldawk)" && fail "under an awk without interval expressions, build-linux.sh packaged a stale app-image (the jar comparison went vacuous)"
printf '%s\n' "$out" | grep -q 'DIFFERENT builds' || fail "the stale-core refusal under the interval-less awk does not say why:
$out"
image "$BIN/app/andvari" core-v1 2025 72be21dd83d18946fd6e9b8e1e9bbe6; jpstate 9.9.9
out="$(bl_oldawk)" || fail "under an awk without interval expressions, build-linux.sh refused two copies of ONE build:
$out"
# (e) I1: a jar that unzip cannot list, identical in BOTH copies, is a refusal, never a vacuous match.
image "$W/img-deb" core-v1 2026 a3100d18fbdbed5ddfea8111cbc29d7
printf 'not a zip\n' > "$W/img-deb/lib/app/core-jvm-fedcba9876543210fedcba9876543210.jar"
mkdeb "$W/img-deb"
image "$BIN/app/andvari" core-v1 2025 72be21dd83d18946fd6e9b8e1e9bbe6; jpstate 9.9.9
printf 'not a zip\n' > "$BIN/app/andvari/lib/app/core-jvm-fedcba9876543210fedcba9876543210.jar"
out="$(bl)" && fail "build-linux.sh accepted a same-build proof over a jar unzip cannot read (both copies hashed an empty entry list)"
printf '%s\n' "$out" | grep -q 'could not list' || fail "the unreadable-jar refusal does not say why:
$out"

# ANDVARI_RELEASE_JDK is the JVM the Gradle run starts on (JAVA_HOME) and a JDK Gradle may pick, a folder with a
# space staying one argument; unset, Gradle starts as before. A stand-in gradlew records what it was given.
echo "==> release scripts: build-linux.sh runs Gradle on ANDVARI_RELEASE_JDK when it is set"
BJ="$W/bj"; fakerepo "$BJ" build-linux.sh
mkdir -p "$BJ/app-desktop" "$BJ/core/src/commonMain/kotlin/io/silencelen/andvari/core/client"
cp "$BL/app-desktop/build.gradle.kts" "$BJ/app-desktop/"
cp "$BL/core/src/commonMain/kotlin/io/silencelen/andvari/core/client/AndvariApi.kt" "$BJ/core/src/commonMain/kotlin/io/silencelen/andvari/core/client/"
cat > "$BJ/gradlew" <<'SH'
#!/bin/sh
{ printf 'JAVA_HOME=%s\n' "${JAVA_HOME-<unset>}"; for a in "$@"; do printf 'arg=%s\n' "$a"; done; } > "$GRADLEW_LOG"
exit 1
SH
chmod 755 "$BJ/gradlew"
bj() { (cd "$BJ" && HOME="$W/home" ANDVARI_GRADLE_LOCK="$W/gradle.lock" GRADLEW_LOG="$W/gradlew.log" JAVA_HOME=/outer/jdk \
        bash scripts/build-linux.sh --no-sign --stage "$W/bj-stage" 2>&1); }
out="$(ANDVARI_RELEASE_JDK="$W/pinned jdk" bj)" && fail "build-linux.sh went on after its Gradle run failed"
grep -qxF "JAVA_HOME=$W/pinned jdk" "$W/gradlew.log" || fail "build-linux.sh did not run Gradle on ANDVARI_RELEASE_JDK:
$(cat "$W/gradlew.log")"
grep -qxF "arg=-Porg.gradle.java.installations.paths=$W/pinned jdk" "$W/gradlew.log" \
  || fail "build-linux.sh did not hand ANDVARI_RELEASE_JDK to Gradle as one -Porg.gradle.java.installations.paths argument:
$(cat "$W/gradlew.log")"
out="$(unset ANDVARI_RELEASE_JDK; bj)" && fail "build-linux.sh went on after its Gradle run failed"
grep -qxF "JAVA_HOME=/outer/jdk" "$W/gradlew.log" && ! grep -q 'installations.paths' "$W/gradlew.log" \
  || fail "with ANDVARI_RELEASE_JDK unset, build-linux.sh changed how Gradle starts:
$(cat "$W/gradlew.log")"

# ============================================================== gh-release.sh (c07) ===========
echo "==> release scripts: gh-release.sh signs with the pinned key and verifies every .asc first"
if command -v gpg >/dev/null 2>&1; then
  GR="$W/gr"; fakerepo "$GR" gh-release.sh
  export GNUPGHOME="$W/gnupg"; mkdir -p "$GNUPGHOME"; chmod 700 "$GNUPGHOME"
  gpg --batch --quiet --passphrase '' --quick-gen-key 'release <rel@example.invalid>' ed25519 sign 1d 2>/dev/null
  gpg --batch --quiet --passphrase '' --quick-gen-key 'other <other@example.invalid>' ed25519 sign 1d 2>/dev/null
  fpr() { gpg --batch --with-colons --list-keys "$1" | awk -F: '$1 == "fpr" { print $10; exit }'; }
  gpg --batch --quiet --check-trustdb >/dev/null 2>&1 || true
  K_REL="$(fpr rel@example.invalid)"; K_OTHER="$(fpr other@example.invalid)"
  # gpg's DEFAULT key is the wrong one — the configuration c07 is about.
  printf 'default-key %s\n' "$K_OTHER" > "$GNUPGHOME/gpg.conf"
  signas() { gpg --batch --yes --quiet --local-user "$1" --armor --detach-sign --output "$3" "$2"; }

  GBIN="$GR/app-desktop/build/compose/binaries/main"; mkdir -p "$GBIN/deb" "$GBIN/arch"
  printf 'deb bytes\n' > "$GBIN/deb/andvari_9.9.9-1_amd64.deb"
  printf 'pkg bytes\n' > "$GBIN/arch/andvari-9.9.9-1-x86_64.pkg.tar.zst"
  # The pinned desktop runtime the release notes name (a fake pin; the field line is checked in (a)).
  printf 'vendor=Eclipse Adoptium\nruntimeVersion=17.0.99+1\nsha256.windows-x64=%s\nsha256.linux-x64=%s\n' \
    "$(printf 'a%.0s' {1..64})" "$(printf 'b%.0s' {1..64})" > "$GR/app-desktop/release-jdk.properties"
  ( cd "$GR" && git -c init.defaultBranch=main init -q && git add -A \
      && git -c user.name=t -c user.email=t@example.invalid commit -qm r && git tag v9.9.9 )
  GR_COMMIT="$(git -C "$GR" rev-parse HEAD)"

  # gh stub: the release does not exist yet; create/upload are recorded, uploads are kept. With
  # GH_STUB_NO_TAG set the tag is not on GitHub either, and create does what gh 2.45.0 does then:
  # it fails under --verify-tag, and without that flag makes the tag from the default branch.
  mkdir -p "$W/ghbin" "$W/uploaded"
  cat > "$W/ghbin/gh" <<STUB
#!/usr/bin/env bash
printf '%s\n' "gh \$*" >> "$W/gh.log"
case "\$1 \$2" in
  "release view") case "\$*" in *--json\ body*) echo ""; exit 0 ;; esac; exit 1 ;;
  "release create")
    [ -z "\${GH_STUB_NO_TAG:-}" ] && exit 0
    case " \$* " in *" --verify-tag "*) echo "gh stub: tag \$3 is not on GitHub (--verify-tag)" >&2; exit 1 ;; esac
    echo "tag \$3 made from the default branch" >> "$W/gh.log" ;;
  "release upload") shift 3; for f in "\$@"; do [ "\$f" = --clobber ] || cp -f "\$f" "$W/uploaded/"; done ;;
esac
exit 0
STUB
  chmod 755 "$W/ghbin/gh"
  gr() { rm -rf "$W/gr-stage"; : > "$W/gh.log"; rm -f "$W/uploaded"/*
         (cd "$GR" && PATH="$W/ghbin:$PATH" GH_REPO=test/test ANDVARI_GPG_KEY="$K_REL" \
          bash scripts/gh-release.sh --version 9.9.9 --no-android --stage "$W/gr-stage" "$@" 2>&1); }
  signer_of() { gpg --batch --status-fd 1 --verify "$1" "$2" 2>/dev/null | awk '$2 == "VALIDSIG" { print $NF }'; }

  # (a) everything signed by the release key: published, SUMS is by the release key, and the create
  # call carries --verify-tag.
  signas "$K_REL" "$GBIN/deb/andvari_9.9.9-1_amd64.deb" "$GBIN/deb/andvari-9.9.9.deb.asc"
  signas "$K_REL" "$GBIN/arch/andvari-9.9.9-1-x86_64.pkg.tar.zst" "$GBIN/arch/andvari-9.9.9-x86_64.pkg.tar.zst.asc"
  out="$(gr)" || fail "gh-release.sh refused a correctly signed release:
$out"
  if [ -f "$W/uploaded/SHA256SUMS-9.9.9.txt.asc" ]; then
    s="$(signer_of "$W/uploaded/SHA256SUMS-9.9.9.txt.asc" "$W/uploaded/SHA256SUMS-9.9.9.txt")"
    [ "$s" = "$K_REL" ] || fail "SHA256SUMS was signed by ${s:-nothing}, not the release key $K_REL (gpg's default key decided)"
  else
    fail "SHA256SUMS-9.9.9.txt.asc was not uploaded"
  fi
  printf '%s\n' "$out" | grep -q "signandvari 9.9.9 -Commit $GR_COMMIT" \
    || fail "gh-release.sh did not print the ceremony line 'signandvari 9.9.9 -Commit $GR_COMMIT'"
  printf '%s\n' "$out" | grep -q "if signandvari rejects -Commit, STOP and install the reviewed scripts/signandvari.ps1 first.*never drop -Commit" \
    || fail "gh-release.sh's handover does not say to install the reviewed signandvari when -Commit is rejected"
  grep -qx 'desktop-runtime: Eclipse Adoptium 17.0.99+1' "$W/gr-stage/.release-body.md" 2>/dev/null \
    || fail "the release notes do not carry the pinned desktop runtime field line"
  grep -qx 'android: none (deliberate)' "$W/gr-stage/.release-body.md" 2>/dev/null \
    || fail "the release notes lost the Android marker beside the runtime field line"
  grep -q '^gh release create v9\.9\.9 .*--verify-tag' "$W/gh.log" \
    || fail "gh-release.sh creates the release without --verify-tag (gh makes a missing tag from the default branch):
$(grep 'release create' "$W/gh.log")"

  # (b) a stale .asc: the package bytes changed after it was signed (a --skip-gradle --no-sign re-run).
  printf 'pkg bytes, rebuilt\n' > "$GBIN/arch/andvari-9.9.9-1-x86_64.pkg.tar.zst"
  out="$(gr)" && fail "gh-release.sh published an Arch package beside a signature of OTHER bytes"
  grep -q 'release create\|release upload' "$W/gh.log" && fail "gh-release.sh created/uploaded before refusing the stale .asc"
  signas "$K_REL" "$GBIN/arch/andvari-9.9.9-1-x86_64.pkg.tar.zst" "$GBIN/arch/andvari-9.9.9-x86_64.pkg.tar.zst.asc"

  # (c) a good signature by ANOTHER key in the keyring.
  signas "$K_OTHER" "$GBIN/deb/andvari_9.9.9-1_amd64.deb" "$GBIN/deb/andvari-9.9.9.deb.asc"
  out="$(gr)" && fail "gh-release.sh published a deb signature made by a key that is not the release key"
  grep -q 'release create\|release upload' "$W/gh.log" && fail "gh-release.sh created/uploaded before refusing the foreign .asc"
  printf '%s\n' "$out" | grep -q "NOT by the release key" || fail "the foreign-key refusal does not say why:
$out"
  signas "$K_REL" "$GBIN/deb/andvari_9.9.9-1_amd64.deb" "$GBIN/deb/andvari-9.9.9.deb.asc"

  # (d) the runtime pin with one archive checksum still marked as not set: a real run refuses first.
  GR_PIN="$GR/app-desktop/release-jdk.properties"; cp "$GR_PIN" "$W/gr-pin.filled"
  printf 'vendor=Eclipse Adoptium\nruntimeVersion=17.0.99+1\nsha256.windows-x64=%s\nsha256.linux-x64=PLACEHOLDER: not set\n' \
    "$(printf 'a%.0s' {1..64})" > "$GR_PIN"
  out="$(gr)" && fail "gh-release.sh published while a runtime pin field was still marked as not set"
  grep -q 'release create\|release upload' "$W/gh.log" && fail "gh-release.sh created/uploaded before refusing the unfilled pin"
  printf '%s\n' "$out" | grep -q 'ERROR: .*release-jdk.properties.*sha256.linux-x64' \
    || fail "gh-release.sh's refusal of the unfilled pin does not name the field:
$out"

  # (e) a --dry-run rehearses with the pin not filled in: one warning line, and it goes on to its plan.
  printf 'vendor=Eclipse Adoptium\nruntimeVersion=PLACEHOLDER: a\nsha256.windows-x64=PLACEHOLDER: b\nsha256.linux-x64=PLACEHOLDER: c\n' > "$GR_PIN"
  out="$(gr --dry-run)" || fail "gh-release.sh --dry-run refused the unfilled pin; a rehearsal must go on:
$out"
  [ "$(printf '%s\n' "$out" | grep -c 'release-jdk.properties')" = 1 ] \
    || fail "gh-release.sh --dry-run did not warn about the unfilled pin in exactly one line:
$out"
  printf '%s\n' "$out" | grep -q -- '--dry-run: staged and hashed' || fail "gh-release.sh --dry-run stopped before its plan:
$out"
  grep -q 'release create\|release upload' "$W/gh.log" && fail "gh-release.sh --dry-run created or uploaded"
  out="$(gr)" && fail "gh-release.sh published with the pin not filled in"
  grep -q 'release create\|release upload' "$W/gh.log" && fail "gh-release.sh created/uploaded with the pin not filled in"
  cp "$W/gr-pin.filled" "$GR_PIN"

  # (f) the tag is not on GitHub yet: the create step fails, and the run stops with nothing edited or uploaded.
  out="$(GH_STUB_NO_TAG=1 gr)" && fail "gh-release.sh went on after the create step failed (the tag is not on GitHub)"
  grep -q '^gh release create ' "$W/gh.log" || fail "gh-release.sh stopped before the create step, so (f) shows nothing:
$out"
  grep -q 'made from the default branch' "$W/gh.log" && fail "gh-release.sh let gh make v9.9.9 from the default branch"
  grep -q 'release edit\|release upload' "$W/gh.log" && fail "gh-release.sh edited or uploaded after the create step failed"
  [ -z "$(ls -A "$W/uploaded")" ] || fail "gh-release.sh uploaded files after the create step failed: $(ls "$W/uploaded")"
  gpgconf --kill gpg-agent >/dev/null 2>&1 || true   # the scratch keyring's agent, not the host's
  unset GNUPGHOME
else
  echo "    SKIP: gpg not installed — gh-release.sh signing not exercised."
fi

# ============================================================== release-spec.sh ================
echo "==> release scripts: release-spec.sh refuses an unfilled runtime pin; a --dry-run warns and goes on"
RS="$W/rs"; fakerepo "$RS" release-spec.sh; mkdir -p "$RS/app-desktop"
printf 'vendor=Eclipse Adoptium\nruntimeVersion=17.0.99+1\nsha256.windows-x64=PLACEHOLDER: not set\nsha256.linux-x64=%s\n' \
  "$(printf 'b%.0s' {1..64})" > "$RS/app-desktop/release-jdk.properties"
rs() { (cd "$RS" && bash scripts/release-spec.sh --version 9.9.9 --ext-version 9.9.9 --out "$W/rs-spec.json" "$@" 2>&1); }
# No artifact exists in this repo: a run that gets past the pin stops at the first one, the deb.
out="$(rs)" && fail "release-spec.sh wrote a spec while a runtime pin field was still marked as not set"
printf '%s\n' "$out" | grep -q 'ERROR: .*release-jdk.properties.*sha256.windows-x64' \
  || fail "release-spec.sh did not refuse the unfilled pin before anything else:
$out"
out="$(rs --dry-run)"
[ "$(printf '%s\n' "$out" | grep -c 'release-jdk.properties')" = 1 ] \
  && ! printf '%s\n' "$out" | grep -q 'ERROR: .*release-jdk.properties' \
  || fail "release-spec.sh --dry-run did not warn about the unfilled pin in exactly one line:
$out"
printf '%s\n' "$out" | grep -q 'linux .deb for 9.9.9 not found' || fail "release-spec.sh --dry-run did not go on past the pin:
$out"
out="$(rs --dry-run --publish)" && fail "release-spec.sh --dry-run --publish ran; a rehearsal never publishes"
# A --dry-run that gets through every artifact writes its spec beside --out under a .dry-run name and leaves a
# spec already at --out as it was.
mkdir -p "$RS/app-desktop/build/compose/binaries/main/deb" "$RS/app-desktop/build/compose/binaries/main/arch" "$RS/extension/artifacts"
printf 'deb\n' > "$RS/app-desktop/build/compose/binaries/main/deb/andvari_9.9.9-1_amd64.deb"
printf 'pkg\n' > "$RS/app-desktop/build/compose/binaries/main/arch/andvari-9.9.9-1-x86_64.pkg.tar.zst"
printf 'zip\n' > "$RS/extension/artifacts/andvari-extension-chrome-9.9.9.zip"
printf 'xpi\n' > "$RS/extension/artifacts/andvari-extension-firefox-9.9.9.xpi"
printf 'the real spec\n' > "$W/rs-spec.json"
out="$(rs --dry-run)" || fail "release-spec.sh --dry-run with every artifact in place failed:
$out"
[ "$(cat "$W/rs-spec.json")" = "the real spec" ] || fail "release-spec.sh --dry-run overwrote the spec at --out"
jq -e '.linux.version == "9.9.9"' "$W/rs-spec.dry-run.json" >/dev/null 2>&1 \
  || fail "release-spec.sh --dry-run did not write its spec to rs-spec.dry-run.json beside --out:
$out"
printf '%s\n' "$out" | grep -qF "wrote $W/rs-spec.dry-run.json" || fail "release-spec.sh --dry-run did not say where its spec went:
$out"

# ============================================================== publish-extension.sh (q22) ====
echo "==> release scripts: publish-extension.sh keeps the Web Store token off curl's argv"
PE="$W/pe"; fakerepo "$PE" publish-extension.sh
mkdir -p "$PE/extension/artifacts" "$W/curlbin"
printf '{ "version": "9.9.9" }\n' > "$PE/extension/manifest.json"
printf 'zip\n' > "$PE/extension/artifacts/andvari-extension-chrome-9.9.9.zip"
mkjar "$PE/extension/artifacts/andvari-extension-chrome-store-9.9.9.1.zip" 2026 'manifest.json={"version":"9.9.9.1","version_name":"9.9.9"}'
cat > "$W/store.env" <<'ENV'
CWS_CLIENT_ID=client-id
CWS_CLIENT_SECRET=client-secret
CWS_REFRESH_TOKEN=refresh-token
CWS_ITEM_ID=item123
ENV
TOKEN=ya29.TOKEN-SENTINEL-c0ffee
cat > "$W/curlbin/curl" <<STUB
#!/usr/bin/env bash
printf '%s\n' "\$*" >> "$W/curl.argv"
cfg=""
for a in "\$@"; do [ "\$a" = "-" ] && cfg="\$(cat)"; done
printf '%s\n---\n' "\$cfg" >> "$W/curl.stdin"
case "\$* \$cfg" in
  *oauth2.googleapis.com*) echo '{"access_token":"$TOKEN"}' ;;
  *upload/chromewebstore*) echo '{"uploadState":"SUCCESS"}' ;;
  *publish*)               echo '{"status":["OK"],"statusDetail":["ok"]}' ;;
esac
STUB
chmod 755 "$W/curlbin/curl"
: > "$W/curl.argv"; : > "$W/curl.stdin"
out="$(cd "$PE" && PATH="$W/curlbin:$PATH" ANDVARI_STORE_ENV="$W/store.env" ANDVARI_CWS_QUEUE="$W/cwsq" HOME="$W/home" \
       bash scripts/publish-extension.sh --chrome 2>&1)" || fail "publish-extension.sh --chrome failed against the stub store:
$out"
grep -qF "$TOKEN" "$W/curl.argv" && fail "the Web Store access token appeared on curl's argv (world-readable /proc/<pid>/cmdline):
$(grep -F "$TOKEN" "$W/curl.argv" | sed "s/$TOKEN/<TOKEN>/g")"
[ "$(grep -cF "Authorization: Bearer $TOKEN" "$W/curl.stdin")" -ge 2 ] \
  || fail "the upload and publish calls no longer carry the token (expected it in two stdin configs)"
grep -qE 'client-secret|refresh-token' "$W/curl.argv" && fail "a long-lived store secret appeared on curl's argv (H63)"

# ============================================================== publish-extension.sh --chrome =
echo "==> release scripts: publish-extension.sh --chrome sends the store's own package, checked before any network call"
CS="$W/cs"; fakerepo "$CS" publish-extension.sh
CSA="$CS/extension/artifacts"; mkdir -p "$CSA"
printf '{ "version": "9.9.9" }\n' > "$CS/extension/manifest.json"
# artifacts [<n>=<manifest.json>]... — a fresh artifacts dir: the sideload zip package.mjs makes beside the store's
# (the release's three-part version), and andvari-extension-chrome-store-9.9.9.<n>.zip carrying each manifest given.
artifacts() {
  local a; rm -rf "$CSA"; mkdir -p "$CSA"
  mkjar "$CSA/andvari-extension-chrome-9.9.9.zip" 2026 'manifest.json={"version":"9.9.9"}'
  for a in "$@"; do mkjar "$CSA/andvari-extension-chrome-store-9.9.9.${a%%=*}.zip" 2026 "manifest.json=${a#*=}"; done
}
store() { printf '{"version":"9.9.9.%s","version_name":"9.9.9"}' "$1"; }   # the store package's manifest for <n>
# pc [arg]... — publish-extension.sh --chrome against the stub store of (q22), its curl calls logged afresh.
pc() { : > "$W/curl.argv"; : > "$W/curl.stdin"
       (cd "$CS" && PATH="$W/curlbin:$PATH" ANDVARI_STORE_ENV="$W/store.env" ANDVARI_CWS_QUEUE="$W/cwsq" HOME="$W/home" \
        bash scripts/publish-extension.sh --chrome "$@" 2>&1); }
nonet() { [ -s "$W/curl.argv" ] && fail "publish-extension.sh --chrome called curl before refusing $1:
$(cat "$W/curl.argv")"; }

# (1) one store package, whatever its n: that package is the one uploaded, never the sideload zip.
for n in 1 12; do
  artifacts "$n=$(store "$n")"
  out="$(pc)" || fail "publish-extension.sh --chrome refused the one store package andvari-extension-chrome-store-9.9.9.$n.zip:
$out"
  grep -qE "^upload-file = \".*/andvari-extension-chrome-store-9\.9\.9\.$n\.zip\"\$" "$W/curl.stdin" \
    || fail "the upload did not send andvari-extension-chrome-store-9.9.9.$n.zip but:
$(grep 'upload-file' "$W/curl.stdin")"
done
# (2) only the sideload zip: refused, naming the package it wants.
artifacts
out="$(pc)" && fail "publish-extension.sh --chrome went on with only the sideload zip andvari-extension-chrome-9.9.9.zip"
nonet "a run with only the sideload zip"
printf '%s\n' "$out" | grep -q 'andvari-extension-chrome-store-9\.9\.9\.<n>\.zip' \
  || fail "the refusal of a run with no store package does not name the package it wants:
$out"
# (3) an update_url, at the top of the manifest or anywhere below it: refused.
for m in '{"version":"9.9.9.1","version_name":"9.9.9","update_url":"https://example.invalid/updates.xml"}' \
         '{"version":"9.9.9.1","version_name":"9.9.9","browser_specific_settings":{"gecko":{"update_url":"https://example.invalid/u.json"}}}'; do
  artifacts "1=$m"
  out="$(pc)" && fail "publish-extension.sh --chrome went on beside a store package whose manifest carries an update_url: $m"
  nonet "a store package with an update_url"
  printf '%s\n' "$out" | grep -q 'update_url' || fail "the update_url refusal does not say why:
$out"
done
# (4) two store packages of the release: refused, naming both.
artifacts "1=$(store 1)" "2=$(store 2)"
out="$(pc)" && fail "publish-extension.sh --chrome went on with two store packages for 9.9.9 (9.9.9.1 and 9.9.9.2)"
nonet "two store packages"
for n in 1 2; do
  printf '%s\n' "$out" | grep -q "andvari-extension-chrome-store-9\.9\.9\.$n\.zip" \
    || fail "the refusal of two store packages does not name andvari-extension-chrome-store-9.9.9.$n.zip:
$out"
done
# (5) a manifest that is not version 9.9.9.<n of the name> with version_name 9.9.9: refused.
for m in '{"version":"9.9.9.1","version_name":"9.9.9"}' '{"version":"9.9.9","version_name":"9.9.9"}' \
         '{"version":"9.9.8.2","version_name":"9.9.9"}' '{"version":"9.9.9.2"}' '{"version":"9.9.9.2","version_name":"9.9.9.2"}'; do
  artifacts "2=$m"
  out="$(pc)" && fail "publish-extension.sh --chrome went on beside andvari-extension-chrome-store-9.9.9.2.zip carrying $m"
  nonet "andvari-extension-chrome-store-9.9.9.2.zip carrying $m"
  printf '%s\n' "$out" | grep -q 'version 9\.9\.9\.2 and version_name 9\.9\.9' || fail "the refusal of $m does not say what the package must say:
$out"
done
# (6) --dry-run names the package it would send, and sends nothing.
artifacts "3=$(store 3)"
out="$(pc --dry-run)" || fail "publish-extension.sh --chrome --dry-run refused the one store package:
$out"
printf '%s\n' "$out" | grep -q 'DRY-RUN: .*upload andvari-extension-chrome-store-9\.9\.9\.3\.zip' \
  || fail "publish-extension.sh --chrome --dry-run did not name the store package it would send:
$out"
[ -s "$W/curl.argv" ] && fail "publish-extension.sh --chrome --dry-run called curl:
$(cat "$W/curl.argv")"
# A refused store package fails the Chrome leg alone: the Firefox leg still runs, and the run exits nonzero.
mkdir -p "$CS/extension/node_modules/.bin" "$W/npxbin"
printf '#!/bin/sh\nexit 1\n' | tee "$CS/extension/node_modules/.bin/web-ext" > "$W/npxbin/npx"
chmod 755 "$CS/extension/node_modules/.bin/web-ext" "$W/npxbin/npx"
{ cat "$W/store.env"; printf 'AMO_JWT_ISSUER=amo-issuer\nAMO_JWT_SECRET=amo-secret\n'; } > "$W/store-both.env"
artifacts
mkjar "$CSA/andvari-extension-firefox-9.9.9.zip" 2026 'manifest.json={"version":"9.9.9"}'
out="$(cd "$CS" && PATH="$W/npxbin:$W/curlbin:$PATH" ANDVARI_STORE_ENV="$W/store-both.env" ANDVARI_CWS_QUEUE="$W/cwsq" \
       HOME="$W/home" bash scripts/publish-extension.sh --dry-run 2>&1)" && fail "publish-extension.sh exited 0 with its Chrome leg refused"
printf '%s\n' "$out" | grep -q '\[firefox\] DRY-RUN' || fail "a refused Chrome store package stopped the Firefox leg:
$out"

# ============================================================== recovery-drill.sh (q21) =======
echo "==> release scripts: recovery-drill.sh prints PASSED only when both journeys ran every case"
RD="$W/rd"; fakerepo "$RD" recovery-drill.sh
mkdir -p "$RD/web" "$W/rdbin"
printf '#!/bin/sh\nexit 0\n' > "$RD/gradlew"; chmod 755 "$RD/gradlew"
printf '#!/bin/sh\nexit 0\n' > "$W/rdbin/gradle-locked.sh"
# The stub reports the script's own expected count (STUB_N), two files, or the drift under test.
cat > "$W/rdbin/npx" <<'STUB'
#!/usr/bin/env bash
n="${STUB_N:-0}"
case "${STUB_VITEST:-}" in
  skipped) printf ' Test Files  2 skipped (2)\n      Tests  %s skipped (%s)\n' "$n" "$n" ;;
  passed)  printf ' Test Files  2 passed (2)\n      Tests  %s passed (%s)\n' "$n" "$n" ;;
  onefile) printf ' Test Files  1 passed (1)\n      Tests  %s passed (%s)\n' "$n" "$n" ;;
  short)   printf ' Test Files  2 passed (2)\n      Tests  %s passed (%s)\n' "$((n - 1))" "$((n - 1))" ;;
  over)    printf ' Test Files  2 passed (2)\n      Tests  %s passed (%s)\n' "$((n + 1))" "$((n + 1))" ;;
  todo)    printf ' Test Files  2 passed (2)\n      Tests  %s passed | 1 todo (%s)\n' "$n" "$((n + 1))" ;;
  exitone) printf ' Test Files  2 passed (2)\n      Tests  %s passed (%s)\n' "$n" "$n" ;;
  decoy)   printf ' Test Files  2 passed (2)\n      Tests  %s passed (%s)\n' "$n" "$n"
           printf ' Test Files  1 passed (1)\n      Tests  %s passed (%s)\n' "$((n - 1))" "$((n - 1))" ;;
esac
[ "${STUB_VITEST:-}" = exitone ] && exit 1
exit 0
STUB
chmod 755 "$W/rdbin"/*
RD_N="$(grep -oE '^EXPECTED_TESTS=[0-9]+' "$RD/scripts/recovery-drill.sh" | head -1 | cut -d= -f2)" || true
[ -n "$RD_N" ] || fail "recovery-drill.sh names no EXPECTED_TESTS count"
rd() { (cd "$RD" && PATH="$W/rdbin:$PATH" STUB_VITEST="$1" STUB_N="${RD_N:-1}" ANDVARI_GRADLE_LOCKED= \
        ANDVARI_GRADLE_LOCK="$W/gradle.lock" bash scripts/recovery-drill.sh 2>&1); }
out="$(rd skipped)"; rc=$?
printf '%s\n' "$out" | grep -q 'RECOVERY DRILL PASSED' && fail "recovery-drill.sh printed PASSED for a run whose journeys were SKIPPED"
[ "$rc" -ne 0 ] || fail "recovery-drill.sh exited 0 for an all-skipped vitest run"
out="$(rd onefile)"; rc=$?
printf '%s\n' "$out" | grep -q 'RECOVERY DRILL PASSED' && fail "recovery-drill.sh printed PASSED for a run where one journey file was missing"
[ "$rc" -ne 0 ] || fail "recovery-drill.sh exited 0 for a run with only one journey file (Test Files 1)"
out="$(rd short)"; rc=$?
printf '%s\n' "$out" | grep -q 'RECOVERY DRILL PASSED' && fail "recovery-drill.sh printed PASSED for a run one case short of its count"
[ "$rc" -ne 0 ] || fail "recovery-drill.sh exited 0 for a run one case short of its count"
for drift in over todo exitone decoy; do
  out="$(rd "$drift")"; rc=$?
  printf '%s\n' "$out" | grep -q 'RECOVERY DRILL PASSED' && fail "recovery-drill.sh printed PASSED for a '$drift' run (over: one case more than its count; todo: a todo case; exitone: every case passed but vitest exited 1; decoy: a passing summary printed before the real, short one)"
  [ "$rc" -ne 0 ] || fail "recovery-drill.sh exited 0 for a '$drift' run"
done
out="$(rd passed)" || fail "recovery-drill.sh failed a run that reported every case passing:
$out"
printf '%s\n' "$out" | grep -q "RECOVERY DRILL PASSED (${RD_N:-?} test(s))" || fail "recovery-drill.sh did not print PASSED with its count for a passing run"

# ============================================================== publish-extension.sh --firefox ==
echo "==> release scripts: publish-extension.sh --firefox gives web-ext the AMO pair in npx's environment, never as arguments"
PF="$W/pf"; fakerepo "$PF" publish-extension.sh
mkdir -p "$PF/extension/artifacts" "$PF/extension/node_modules/.bin" "$W/pfbin"
printf '#!/bin/sh\nexit 1\n' > "$PF/extension/node_modules/.bin/web-ext"   # passes the install check; never run
mkjar "$PF/extension/artifacts/andvari-extension-firefox-9.9.9.zip" 2026 \
  'manifest.json={"version":"9.9.9","browser_specific_settings":{"gecko":{"id":"andvari@example.invalid","update_url":"https://example.invalid/downloads/firefox-updates.json"}}}'
PF_KEY=user:00000:000-KEY-SENTINEL; PF_SECRET=AMO-SECRET-SENTINEL-5eed
printf 'AMO_JWT_ISSUER=%s\nAMO_JWT_SECRET=%s\n' "$PF_KEY" "$PF_SECRET" > "$W/pf-store.env"
# Stand-ins first on PATH. env records its argument list, then runs the real env on it. npx records its argument
# list and whether WEB_EXT_API_KEY and WEB_EXT_API_SECRET are in its environment with the dummy values, then leaves
# the fixture zip where web-ext leaves its signed xpi.
REAL_ENV="$(command -v env)"
cat > "$W/pfbin/env" <<STUB
#!/bin/sh
printf '%s\n' "\$*" >> "$W/pf-env.argv"
exec "$REAL_ENV" "\$@"
STUB
cat > "$W/pfbin/npx" <<STUB
#!/bin/sh
printf '%s\n' "\$*" >> "$W/pf-npx.argv"
k=unset; s=unset
[ -n "\${WEB_EXT_API_KEY+set}" ] && { [ "\$WEB_EXT_API_KEY" = "$PF_KEY" ] && k=dummy || k=other; }
[ -n "\${WEB_EXT_API_SECRET+set}" ] && { [ "\$WEB_EXT_API_SECRET" = "$PF_SECRET" ] && s=dummy || s=other; }
printf 'WEB_EXT_API_KEY=%s WEB_EXT_API_SECRET=%s\n' "\$k" "\$s" >> "$W/pf-npx.env"
for a in "\$@"; do
  case "\$a" in --artifacts-dir=*) cp "$PF/extension/artifacts/andvari-extension-firefox-9.9.9.zip" "\${a#--artifacts-dir=}/andvari-9.9.9.xpi" ;; esac
done
STUB
chmod 755 "$PF/extension/node_modules/.bin/web-ext" "$W/pfbin/env" "$W/pfbin/npx"
: > "$W/pf-env.argv"; : > "$W/pf-npx.argv"; : > "$W/pf-npx.env"
out="$(cd "$PF" && PATH="$W/pfbin:$PATH" ANDVARI_STORE_ENV="$W/pf-store.env" HOME="$W/home" \
       bash scripts/publish-extension.sh --firefox --version 9.9.9 2>&1)" || fail "publish-extension.sh --firefox failed against the stand-in npx:
$out"
grep -qF -e "$PF_KEY" -e "$PF_SECRET" "$W/pf-env.argv" "$W/pf-npx.argv" \
  && fail "the AMO key or secret was in a process's argument list (world-readable in /proc/<pid>/cmdline):
$(grep -F -e "$PF_KEY" -e "$PF_SECRET" "$W/pf-env.argv" "$W/pf-npx.argv" | sed -e "s/$PF_KEY/<KEY>/g" -e "s/$PF_SECRET/<SECRET>/g")"
grep -qx 'WEB_EXT_API_KEY=dummy WEB_EXT_API_SECRET=dummy' "$W/pf-npx.env" \
  || fail "npx did not get the dummy AMO pair as WEB_EXT_API_KEY and WEB_EXT_API_SECRET in its environment:
$(cat "$W/pf-npx.env")"

if [ "$FAILED" = 0 ]; then
  echo "    release-scripts tests OK"
else
  echo "    release-scripts tests FAILED ($SRC)" >&2
  exit 1
fi
