#!/usr/bin/env bash
# Assemble and publish the GitHub release for one andvari version.
#
#   scripts/gh-release.sh --version 0.26.3 --ext-version 0.26.0 \
#       [--stage DIR] [--msi FILE] [--apk FILE | --no-android] [--extra FILE]… \
#       [--notes-file FILE] [--draft] [--dry-run]
#
# Why this exists
# ---------------
# Every other published surface has a script: /downloads is described by release-spec.sh and
# signed by prestige-release.ps1, the extension stores by publish-extension.sh, the container by
# publish-image.sh. The GitHub release — the one download page a stranger actually lands on — was
# assembled by hand with `gh release create` / `gh release upload`, so its asset layout was
# retyped every time and drifted (audit H102):
#
#   v0.26.3   andvari_0.26.3-1_amd64.deb   (Debian's build-output name)
#             andvari-0.26.3.deb.asc       (a signature for the SERVED name — the pair does not
#                                           obviously belong together on the page)
#   v0.26.2   andvari_0.26.2-1_amd64.deb + andvari_0.26.2-1_amd64.deb.asc  (the other convention)
#   runbook   gpg --verify andvari-<ver>.deb.asc andvari-<ver>.deb          (matching neither)
#
# The bytes were always right; what a visitor could not do was tell which two files pair up. So
# this script fixes ONE convention — the served names, the same ones /downloads uses and the same
# ones the signing runbook tells people to verify — and derives everything else from the files.
#
# It also closes the two 0.26.2 record gaps (audit H104):
#   * SHA256SUMS is generated over EXACTLY the asset set being uploaded, so an artifact that
#     arrives late (the AMO-signed .xpi comes back from Mozilla after the rest is packaged) is
#     either in the release AND in SHA256SUMS or in neither. The 0.26.2 SUMS listed the two
#     extension .zips and omitted the .xpi the live manifest points at — the one Firefox install
#     artifact, with no published digest anywhere.
#   * SHA256SUMS itself is signed (`SHA256SUMS-<ver>.txt.asc`) with the same GPG release key that
#     signs the deb, which is what makes the file worth reading at all. Unsigned checksums served
#     from the same page as the artifacts prove nothing to a stranger. The key is named by its
#     PINNED fingerprint (`--local-user`), never left to gpg's default-key choice, and EVERY .asc
#     on the upload list (SUMS, deb, Arch package, any --extra) is verified against that
#     fingerprint before anything is created or uploaded: a leftover .asc from an earlier build, or
#     one made by another key in the keyring, is refused (security review 2026-10).
#   * Re-uploading DIFFERENT bytes under a filename that already exists on the release is
#     refused. 0.26.2 published two byte-different MSIs under one name (manifest seq 10 → 11
#     re-cut); clients were fine (they verify the signed manifest's hash) but anyone who had
#     written down the seq-10 digest was left with an unexplained mismatch. A re-cut gets a new
#     filename (stage it as andvari-<ver>-2.msi, or cut a new version) — never new bytes under
#     the old one. The generated SHA256SUMS pair is the one exception: it is derived from the
#     asset set and its detached signature carries a timestamp, so it is re-uploaded (clobbered)
#     on every run; only real artifacts get the byte-identity refusal.
#
# --no-android: saying "no APK this time" OUT LOUD (audit H105)
# --------------------------------------------------------------
# devstore (the phone's installer) pulls the newest release matching the app's tagPrefix and
# hard-requires a `latest.json` asset. A release that deliberately ships no Android build — 0.26.3
# was a desktop-only fix — therefore trips the same "no latest.json — SKIPPING" warning that exists
# to catch a FORGOTTEN latest.json, every 15 minutes, forever. An alarm that fires for a correct
# state is not an alarm any more: the one failure mode that can silently strand a release becomes
# indistinguishable from routine noise.
#
# So the release says which one it is. --no-android writes the marker line
#
#     android: none (deliberate)
#
# into the release body, and the installer's sync script reads it: the
# app is left at its current APK with an INFO line and no warning. Without the marker the warning
# stands, which is the point — the flag is an assertion by a human, not a default.
#
# What it does NOT do: build anything, sign the deb, sign the update manifest, or touch
# /downloads. Those have their own scripts and, for the Windows half, their own host.
#
# Requirements: gh (authenticated), gpg with the release key, sha256sum. --dry-run needs none of
# them and touches no network: it stages, hashes, prints the plan and stops.
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# gh resolves the target repository from the CURRENT directory's git remote. The upload step below
# runs inside the stage dir (so asset names are bare basenames), which is not a git checkout — on
# the first live run (0.27.0, 2026-09-14) that made every upload die with "not a git repository"
# after the release had already been created. Pin the repo once, from the checkout, and export it:
# gh honours GH_REPO everywhere, whatever the working directory.
GH_REPO="${GH_REPO:-$(cd "$REPO_DIR" && gh repo view --json nameWithOwner --jq .nameWithOwner)}" || exit 1
export GH_REPO

VERSION="" EXT_VERSION="" STAGE="" MSI="" APK="" NOTES="" DRY=0 DRAFT=0 NO_ANDROID=0
EXTRA=()

# The exact line the installer's sync script greps for. Both sides must agree on it literally; if it ever
# changes, change it in the installer's sync script in the same commit.
ANDROID_NONE_MARKER='android: none (deliberate)'

usage() { awk 'NR>1 && /^#/{sub(/^# ?/,"");print;next} NR>1{exit}' "$0"; }
die() { echo "gh-release: ERROR: $*" >&2; exit 1; }
note() { echo "gh-release: $*" >&2; }

while [ $# -gt 0 ]; do
  case "$1" in
    --version)         VERSION="${2:?--version needs a value}"; shift 2 ;;
    --ext-version)     EXT_VERSION="${2:?--ext-version needs a value}"; shift 2 ;;
    --stage)           STAGE="${2:?--stage needs a value}"; shift 2 ;;
    --msi)             MSI="${2:?--msi needs a value}"; shift 2 ;;
    --apk)             APK="${2:?--apk needs a value}"; shift 2 ;;
    --no-android)      NO_ANDROID=1; shift ;;
    --extra)           EXTRA+=("${2:?--extra needs a value}"); shift 2 ;;
    --notes-file)      NOTES="${2:?--notes-file needs a value}"; shift 2 ;;
    --draft)           DRAFT=1; shift ;;
    --dry-run)         DRY=1; shift ;;
    -h|--help)         usage; exit 0 ;;
    *) die "unknown arg: $1 (see --help)" ;;
  esac
done

[ -n "$VERSION" ] || die "--version <fleet version, e.g. 0.26.3> is required"
# The two are contradictory assertions about the same release, and the marker would outlive the
# APK in the body. Refuse rather than pick one.
[ -n "$APK" ] && [ "$NO_ANDROID" = 1 ] && die "--apk and --no-android are mutually exclusive — this release either ships an Android build or deliberately does not"
command -v sha256sum >/dev/null 2>&1 || die "sha256sum is required"
TAG="v$VERSION"
STAGE="${STAGE:-$REPO_DIR/build/gh-release/$VERSION}"

# The Java runtime the desktop installers bundle, from app-desktop/release-jdk.properties (the
# packaging checks enforced it on the JDK and on the runtime image that made them). The release
# notes carry it as one field line. Read here, before anything is created: a real run refuses while
# any field of the pin is still marked PLACEHOLDER: (the sha256 fields are the record of the JDK
# archive checked by hand, which the build does not check, so they are filled before a release too);
# a --dry-run warns in one line and goes on, so a rehearsal works before the pin is filled.
RUNTIME_PIN="$REPO_DIR/app-desktop/release-jdk.properties"
pin_value() { grep -E "^$1=" "$RUNTIME_PIN" 2>/dev/null | head -n 1 | cut -d= -f2- || true; }
PIN_UNSET=""
for k in vendor runtimeVersion sha256.windows-x64 sha256.linux-x64 \
         $(grep -oE '^[^#=[:space:]]+=PLACEHOLDER:' "$RUNTIME_PIN" 2>/dev/null | cut -d= -f1 || true); do
  v="$(pin_value "$k")"
  if [ -z "$v" ] || [[ "$v" == PLACEHOLDER:* ]]; then
    case " $PIN_UNSET " in *" $k "*) ;; *) PIN_UNSET="${PIN_UNSET:+$PIN_UNSET }$k" ;; esac
  fi
done
if [ -n "$PIN_UNSET" ]; then
  [ "$DRY" = 1 ] || die "$RUNTIME_PIN is not filled in yet ($PIN_UNSET): fill every field before a real release"
  note "--dry-run: WARNING: $RUNTIME_PIN is not filled in yet ($PIN_UNSET); a real run refuses until it is"
fi
RUNTIME_VENDOR="$(pin_value vendor)"
RUNTIME_VERSION="$(pin_value runtimeVersion)"
RUNTIME_LINE="desktop-runtime: $RUNTIME_VENDOR $RUNTIME_VERSION"

# The release key, by PINNED fingerprint (runbook §3). Same knob and same default as
# build-linux.sh, so the two scripts cannot disagree about which key signs a release; the override
# exists for a key-rotation rehearsal only and says so loudly.
PINNED_RELEASE_KEY=741CF143A5E1EDF3B9CBE923D1CC699A598417FC
RELEASE_KEY="$(printf '%s' "${ANDVARI_GPG_KEY:-$PINNED_RELEASE_KEY}" | tr '[:lower:]' '[:upper:]')"
[[ "$RELEASE_KEY" =~ ^[0-9A-F]{40}$ ]] || die "the release key must be a full 40-hex fingerprint (got '$RELEASE_KEY')"
[ "$RELEASE_KEY" = "$PINNED_RELEASE_KEY" ] || note "WARNING: ANDVARI_GPG_KEY overrides the pinned release key ($PINNED_RELEASE_KEY) with $RELEASE_KEY — a rotation rehearsal, never a release"

# verify_release_sig <asc> <file> — the detached signature is good AND its primary key is the
# release key. A bare `gpg --verify` accepts a good signature by ANY key in the keyring.
verify_release_sig() {
  local asc="$1" file="$2" status signer
  status="$(gpg --batch --status-fd 1 --verify "$asc" "$file" 2>/dev/null)" \
    || die "$(basename "$asc") does not verify against $(basename "$file") — a stale or foreign signature; re-sign with key $RELEASE_KEY"
  # VALIDSIG <signing-key fpr> … <primary-key fpr>: the last field is the primary key.
  signer="$(printf '%s\n' "$status" | awk '$1 == "[GNUPG:]" && $2 == "VALIDSIG" { print $NF }' | head -1)"
  [ "$signer" = "$RELEASE_KEY" ] \
    || die "$(basename "$asc") is a good signature by ${signer:-<no VALIDSIG>}, NOT by the release key $RELEASE_KEY — refusing to publish it"
}

# The ceremony line the signing workstation needs: the version AND the commit the tag is at here.
handover_line() {
  local c
  if c="$(git -C "$REPO_DIR" rev-parse -q --verify "refs/tags/$TAG^{commit}" 2>/dev/null)"; then
    note "signing-workstation ceremony (hand this line over verbatim — the commit is the pin it checks the tag against):"
    note "  signandvari $VERSION -Commit $c"
    # An installed signandvari older than the pin rejects -Commit. Dropping the flag would run the old
    # script, which force-fetches tags: the answer is to install the reviewed copy (release-signing-keys.md §0), never that.
    note "  if signandvari rejects -Commit, STOP and install the reviewed scripts/signandvari.ps1 first (docs/runbooks/release-signing-keys.md §0); never drop -Commit"
  else
    note "no local tag $TAG — cut and push it first; the ceremony line is signandvari $VERSION -Commit <the tag's commit>"
  fi
}

# ---------------------------------------------------------------------------
# 1. collect — build-output name in, SERVED name out
# ---------------------------------------------------------------------------
# The compose plugin emits Debian's andvari_<ver>-<rev>_amd64.deb; /downloads serves
# andvari-<ver>.deb (release-spec.sh:131-133 owns that rename and the manifest points at it).
# The GitHub release now uses the served name for both the deb and its signature, so the page,
# /downloads, SHA256SUMS and the runbook's `gpg --verify` line all say one thing.
DEB_SERVED="andvari-${VERSION}.deb"
DEB_BUILD_GLOB="$REPO_DIR/app-desktop/build/compose/binaries/main/deb/andvari_${VERSION}-*_amd64.deb"

resolve_one() { # <what> <glob> — zero matches and two matches are both fatal (stale build)
  local what="$1" pattern="$2" matches=()
  # shellcheck disable=SC2206  # deliberate glob expansion
  matches=( $pattern )
  if [ "${#matches[@]}" -eq 0 ] || [ ! -e "${matches[0]}" ]; then
    die "$what not found — nothing matches $pattern"
  fi
  [ "${#matches[@]}" -eq 1 ] || die "$what is ambiguous — $pattern matched ${#matches[@]} files (${matches[*]}); remove the stale ones"
  printf '%s\n' "${matches[0]}"
}

mkdir -p "$STAGE"

# stage <source> <published-name>  — copy in under the name the release will carry.
# Refuses to stage two different files under one name: that is the 0.26.2 MSI mistake caught one
# step earlier than the upload check, and the message is clearer here.
stage() {
  local src="$1" name="$2" dst="$STAGE/$2"
  [ -f "$src" ] || die "missing artifact: $src"
  if [ -e "$dst" ] && ! cmp -s "$src" "$dst"; then
    die "staging conflict: $name already staged from different bytes ($(sha256sum "$dst" | cut -c1-16)… vs $(sha256sum "$src" | cut -c1-16)…) — clear $STAGE or give the re-cut its own name"
  fi
  cp -f "$src" "$dst"
  printf '%s\n' "$name"
}

ASSETS=()
add() { ASSETS+=("$1"); }

# The deb and its detached signature: both required, both under the served name. A release
# without the signature is not one this script will publish — the runbook tells users to verify.
DEB_LOCAL="$(resolve_one "linux .deb for $VERSION" "$DEB_BUILD_GLOB")"
add "$(stage "$DEB_LOCAL" "$DEB_SERVED")"
DEB_ASC=""
for cand in "$STAGE/$DEB_SERVED.asc" "$DEB_LOCAL.asc" "$(dirname "$DEB_LOCAL")/$DEB_SERVED.asc"; do
  [ -f "$cand" ] && { DEB_ASC="$cand"; break; }
done
[ -n "$DEB_ASC" ] || die "no detached signature for the deb — sign it first:
    gpg --local-user $RELEASE_KEY --armor --detach-sign --output $STAGE/$DEB_SERVED.asc $STAGE/$DEB_SERVED
  (key 741CF143…, docs/runbooks/release-signing-keys.md §3)"
add "$(stage "$DEB_ASC" "$DEB_SERVED.asc")"

# The Arch pacman package scripts/build-linux.sh built beside the deb, plus its detached ARMORED
# signature — same key, same rules, same served-name convention (/downloads and the manifest's
# linuxArch.url say andvari-<ver>-x86_64.pkg.tar.zst; the pkgrel in the build-output name is
# pacman bookkeeping). `.asc`, never `.sig`: pacman reads a `<pkg>.sig` sidecar as ITS signature
# and refuses the install because the release key is not in pacman's keyring.
PKG_SERVED="andvari-${VERSION}-x86_64.pkg.tar.zst"
PKG_BUILD_GLOB="$REPO_DIR/app-desktop/build/compose/binaries/main/arch/andvari-${VERSION}-*-x86_64.pkg.tar.zst"
PKG_LOCAL="$(resolve_one "linux Arch package for $VERSION" "$PKG_BUILD_GLOB")"
add "$(stage "$PKG_LOCAL" "$PKG_SERVED")"
PKG_ASC=""
for cand in "$STAGE/$PKG_SERVED.asc" "$PKG_LOCAL.asc" "$(dirname "$PKG_LOCAL")/$PKG_SERVED.asc"; do
  [ -f "$cand" ] && { PKG_ASC="$cand"; break; }
done
[ -n "$PKG_ASC" ] || die "no detached signature for the Arch package — scripts/build-linux.sh signs it, or by hand:
    gpg --local-user $RELEASE_KEY --armor --detach-sign --output $STAGE/$PKG_SERVED.asc $STAGE/$PKG_SERVED
  (key 741CF143…, docs/runbooks/release-signing-keys.md §3)"
add "$(stage "$PKG_ASC" "$PKG_SERVED.asc")"

# Windows and Android are built elsewhere (the MSI on the signing workstation), so they are
# explicit paths rather than a glob into a build dir that will not exist on this host.
[ -n "$MSI" ] && add "$(stage "$MSI" "andvari-${VERSION}.msi")"
[ -n "$APK" ] && add "$(stage "$APK" "$(basename "$APK")")"

# The extension rides its own version track. Whatever publish-extension.sh actually produced for
# that version gets uploaded — including the AMO-SIGNED .xpi, which is the whole point: it is the
# Firefox install artifact and 0.26.2 published it with no digest anywhere public.
if [ -n "$EXT_VERSION" ]; then
  EXT_DIR="$REPO_DIR/extension/artifacts"
  found_ext=0
  for f in "$EXT_DIR/andvari-extension-chrome-${EXT_VERSION}.zip" \
           "$EXT_DIR/andvari-extension-firefox-${EXT_VERSION}.zip" \
           "$EXT_DIR/andvari-extension-firefox-${EXT_VERSION}.xpi"; do
    [ -f "$f" ] && { add "$(stage "$f" "$(basename "$f")")"; found_ext=1; }
  done
  [ "$found_ext" = 1 ] || note "WARNING: --ext-version $EXT_VERSION given but no artifacts in extension/artifacts/ — the release will carry no extension files"
  if [ ! -f "$EXT_DIR/andvari-extension-firefox-${EXT_VERSION}.xpi" ]; then
    note "WARNING: no AMO-signed .xpi for $EXT_VERSION. If the manifest's firefoxUrl points at one, it MUST be here — that is audit H104."
  fi
fi

for f in ${EXTRA+"${EXTRA[@]}"}; do add "$(stage "$f" "$(basename "$f")")"; done

# Neither an APK nor a deliberate opt-out: this is the ambiguous case the marker exists to remove.
# Not fatal — plenty of releases are cut before the APK is built — but say it here, where it can
# still be answered, rather than leaving devstore to warn about it every 15 minutes.
if [ -z "$APK" ] && [ "$NO_ANDROID" != 1 ]; then
  note "WARNING: no --apk and no --no-android. devstore will keep warning that $TAG has no latest.json,"
  note "         which is the alarm for a FORGOTTEN Android build. If that is deliberate, pass --no-android."
fi

# ---------------------------------------------------------------------------
# 2. SHA256SUMS over exactly the asset set — then sign it
# ---------------------------------------------------------------------------
SUMS="SHA256SUMS-${VERSION}.txt"
(cd "$STAGE" && sha256sum "${ASSETS[@]}" > "$SUMS")
note "wrote $STAGE/$SUMS over ${#ASSETS[@]} asset(s)"

# Cross-check the deb against what the signed update manifest was told, when release-spec.json is
# on this host. Two publications of the same version that disagree about the deb's bytes is the
# failure this catches, and it is free to check.
SPEC="$REPO_DIR/release-spec.json"
if [ -f "$SPEC" ] && command -v jq >/dev/null 2>&1; then
  spec_ver="$(jq -r '.linux.version // empty' "$SPEC")"
  spec_sha="$(jq -r '.linux.sha256 // empty' "$SPEC")"
  if [ "$spec_ver" = "$VERSION" ] && [ -n "$spec_sha" ]; then
    got="$(sha256sum "$STAGE/$DEB_SERVED" | cut -d' ' -f1)"
    [ "$got" = "$spec_sha" ] || die "the deb being uploaded ($got) is NOT the one release-spec.json describes for /downloads ($spec_sha) — one of the two is stale; do not publish both"
    note "cross-checked $DEB_SERVED against release-spec.json — same bytes as /downloads"
    # Same check for the Arch package: the spec's linuxArch entry is what the signed manifest will
    # carry, so the release page must describe those bytes and no others.
    spec_pkg_sha="$(jq -r '.linuxArch.sha256 // empty' "$SPEC")"
    if [ -n "$spec_pkg_sha" ]; then
      got_pkg="$(sha256sum "$STAGE/$PKG_SERVED" | cut -d' ' -f1)"
      [ "$got_pkg" = "$spec_pkg_sha" ] || die "the Arch package being uploaded ($got_pkg) is NOT the one release-spec.json describes for /downloads ($spec_pkg_sha) — one of the two is stale; do not publish both"
      note "cross-checked $PKG_SERVED against release-spec.json — same bytes as /downloads"
    else
      note "WARNING: release-spec.json for $VERSION has no linuxArch entry — regenerate it with the current release-spec.sh so the manifest and this release describe the same Arch package"
    fi
  else
    note "release-spec.json is for ${spec_ver:-<none>}, not $VERSION — no cross-check"
  fi
else
  note "no release-spec.json on this host — no /downloads cross-check (run release-spec.sh first if this is the build host)"
fi

if [ "$DRY" = 1 ]; then
  note "--dry-run: staged and hashed, nothing signed, nothing uploaded. Planned $TAG assets:"
  (cd "$STAGE" && printf '  %s\n' "${ASSETS[@]}" "$SUMS" "$SUMS.asc") >&2
  [ "$NO_ANDROID" = 1 ] && note "--dry-run: would append to the $TAG release body: $ANDROID_NONE_MARKER"
  handover_line
  exit 0
fi

command -v gpg >/dev/null 2>&1 || die "gpg is required to sign $SUMS"
command -v gh  >/dev/null 2>&1 || die "gh is required to publish the release"
rm -f "$STAGE/$SUMS.asc"
gpg --batch --yes --local-user "$RELEASE_KEY" --armor --detach-sign --output "$STAGE/$SUMS.asc" "$STAGE/$SUMS" \
  || die "signing $SUMS with the release key $RELEASE_KEY failed (runbook §3)"
note "signed $SUMS (detached, armored, key $RELEASE_KEY)"
ASSETS+=("$SUMS" "$SUMS.asc")

# Every signature on the upload list, verified against the release key BEFORE the release is
# created or anything is uploaded. The deb/pkg .asc files are found by name, so a leftover from an
# earlier build (a `--skip-gradle --no-sign` re-run leaves new package bytes beside the old .asc)
# would otherwise be published as the signature of bytes it never signed.
for name in "${ASSETS[@]}"; do
  case "$name" in *.asc) ;; *) continue ;; esac
  base="${name%.asc}"
  printf '%s\n' "${ASSETS[@]}" | grep -qxF "$base" \
    || die "$name is on the upload list but $base is not — a signature with nothing to verify against"
  verify_release_sig "$STAGE/$name" "$STAGE/$base"
done
note "every .asc on the upload list verifies against the release key $RELEASE_KEY"

# ---------------------------------------------------------------------------
# 3. publish — create the release if it does not exist, then upload
# ---------------------------------------------------------------------------
# NEVER different bytes under an existing name (H104). gh's --clobber would happily do it, so the
# digest of anything already on the release is checked first and a difference is fatal.
if gh release view "$TAG" >/dev/null 2>&1; then
  note "release $TAG exists — checking existing assets before uploading"
  tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
  existing="$(gh release view "$TAG" --json assets --jq '.assets[].name')"
  for name in "${ASSETS[@]}"; do
    # The sums pair is REGENERATED from the artifact set every run and `gpg --detach-sign` stamps
    # a creation time, so its bytes never repeat — comparing it here made the script die on its
    # own second run (recheck R28). It is meant to change; --clobber below replaces it.
    case "$name" in "$SUMS"|"$SUMS.asc") continue ;; esac
    printf '%s\n' "$existing" | grep -qxF "$name" || continue
    ( cd "$tmp" && gh release download "$TAG" --pattern "$name" --clobber >/dev/null 2>&1 ) || {
      note "could not download the published $name to compare — refusing to overwrite it blind"; exit 1; }
    if ! cmp -s "$tmp/$name" "$STAGE/$name"; then
      die "$name is already published with DIFFERENT bytes — refusing.
  A same-name re-publish leaves everyone who recorded the old digest with an unexplained
  mismatch (audit H104, the 0.26.2 MSI). Re-cut under a NEW filename and say so in the notes."
    fi
  done
else
  note "creating release $TAG"
  # --verify-tag: refuse a tag that is not on GitHub yet; gh would make it from the default branch.
  create_args=(release create "$TAG" --title "andvari $VERSION" --verify-tag)
  [ "$DRAFT" = 1 ] && create_args+=(--draft)
  if [ -n "$NOTES" ]; then create_args+=(--notes-file "$NOTES"); else create_args+=(--generate-notes); fi
  gh "${create_args[@]}"
fi

# The marker goes in as soon as the release exists, not after the upload: an upload that fails
# half-way still leaves a published release, and one without the marker is one devstore warns about.
# Idempotent — a re-run finds the line already there and leaves the body alone (so the operator's
# own notes are never rewritten twice). The desktop runtime field line goes in the same way, on
# every release.
body="$(gh release view "$TAG" --json body --jq '.body // ""')" || die "could not read the $TAG release body"
add_lines=()
if [ "$NO_ANDROID" = 1 ]; then
  # Anchored, case-insensitive, whole-line: the marker is a machine token, and matching it loosely
  # would let a sentence *about* the marker in someone's release notes count as the marker itself.
  # [[:space:]] covers the CR of GitHub's CRLF bodies.
  if printf '%s\n' "$body" | grep -qiE '^[[:space:]]*android:[[:space:]]*none[[:space:]]*\(deliberate\)[[:space:]]*$'; then
    note "release body already carries: $ANDROID_NONE_MARKER"
  else
    add_lines+=("$ANDROID_NONE_MARKER")
  fi
fi
# Whole-line and exact (a CR at the end allowed): a body that names another runtime gets this line too.
if printf '%s\n' "${body//$'\r'/}" | grep -qxF "$RUNTIME_LINE"; then
  note "release body already carries: $RUNTIME_LINE"
else
  add_lines+=("$RUNTIME_LINE")
fi
if [ "${#add_lines[@]}" -gt 0 ]; then
  if [ -n "$body" ]; then
    printf '%s\n\n' "$body" > "$STAGE/.release-body.md"
  else
    : > "$STAGE/.release-body.md"
  fi
  printf '%s\n' "${add_lines[@]}" >> "$STAGE/.release-body.md"
  gh release edit "$TAG" --notes-file "$STAGE/.release-body.md" >/dev/null \
    || die "could not write ${add_lines[*]} into the $TAG release body — devstore warns about a release without the Android marker until it is there"
  for l in "${add_lines[@]}"; do note "release body now carries: $l"; done
fi

(cd "$STAGE" && gh release upload "$TAG" "${ASSETS[@]}" --clobber)
note "uploaded ${#ASSETS[@]} asset(s) to $TAG"
note "verify as a stranger would:"
note "  gh release download $TAG && sha256sum -c $SUMS && gpg --verify $SUMS.asc $SUMS"
note "  gpg --verify $DEB_SERVED.asc $DEB_SERVED"
note "  gpg --verify $PKG_SERVED.asc $PKG_SERVED"
handover_line
