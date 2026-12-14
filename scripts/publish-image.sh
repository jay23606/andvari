#!/usr/bin/env bash
# Publish the andvari container image to GHCR — run BY HAND from a build host.
#
#   scripts/publish-image.sh <version> [--single-arch] [--dry-run]
#   scripts/publish-image.sh <version> --probe-only <image-ref> [--dry-run]
#   e.g. scripts/publish-image.sh 1.0.0
#
# --probe-only runs only the version floor check below against an image already on this host (a pulled one, after
# the package went public): the same throwaway server, the same table. It builds nothing, pushes nothing, leaves the
# image where it was, and ends non-zero on any miss.
#
# From 1.0.0 on the image is ghcr.io/silencelen/andvari-server, and every version is
# pushed under its own tag only: there is no `latest`. The old name
# ghcr.io/silencelen/andvari stays at 0.30.0, so a 0.30.0 server updating by that
# name never pulls a server that refuses its database. --latest is refused.
#
# DELIBERATELY NOT CI (design 2026-07-15 §8.1): hosted-runner minutes are not
# available for this project, so the image ghcr.io/silencelen/andvari-server is built +
# pushed from a build host, exactly like the APK/deb releases. Do not wire this
# into workflows.
#
# "Published" is not yet "pullable by a stranger" — see the ONE-TIME OWNER STEP
# below. Until that flip happens README.md says the image needs a GitHub login;
# update it when you flip it. docs/self-hosting.md names the image and gives the
# build from source either way.
#
# Requirements on the build host:
#   * docker with buildx, and nothing else for the build: no JDK, Android SDK or Gradle cache. The words check (below)
#     runs in the Dockerfile's own `wording` stage, built with docker buildx on every run but --probe-only, a dry run
#     too: a dry run therefore needs docker and the network, and builds only the check's stage (and the SDK stage it
#     stands on), no image. Every real run needs buildx for the look at the registry too; --single-arch then builds
#     and pushes with plain docker
#   * auth: GHCR_TOKEN env (a PAT with write:packages), or a logged-in `gh` CLI
#     (gh auth token is used), or an already-authenticated docker login ghcr.io
#   * run from the repo root (top-level Dockerfile)
#   * curl, and the loopback port 127.0.0.1:18090 free: before any push a throwaway server from the image just built
#     answers the version floor table there (below, "the version floor on the built image")
#   * flock: one run at a time per lock file, ${TMPDIR:-/tmp}/andvari-publish-image.lock, so two runs on one
#     host under different TMPDIR values do not see each other. Never publish one version from two machines:
#     the lock holds on one machine only.
#
# Multi-arch note: the Dockerfile pins its build stages to $BUILDPLATFORM, so the
# gradle/npm compile runs ONCE natively; only the runtime layer is per-arch.
# arm64 runtime depends on the deps' bundled natives (lazysodium/sqlite-jdbc ship
# aarch64) — smoke `docker run --platform linux/arm64 ... recovery-cli` after the
# first arm64 publish.
#
# ONE-TIME OWNER STEP after the very first push: the GHCR package is created
# PRIVATE by default — flip ghcr.io/silencelen/andvari-server to PUBLIC in GitHub →
# Packages → andvari-server → Package settings → Change visibility. Self-hosters
# cannot pull until this is done.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
[ -f Dockerfile ] || { echo "ERROR: run from the repo root (Dockerfile not found)" >&2; exit 1; }

VERSION="${1:-}"; shift || true
[ -n "$VERSION" ] || { echo "usage: scripts/publish-image.sh <version> [--single-arch] [--dry-run] | <version> --probe-only <image-ref> [--dry-run]" >&2; exit 1; }
case "$VERSION" in v*) VERSION="${VERSION#v}" ;; esac
# The image is pushed under the version's own tag alone, never `latest` or a shorter tag, and never again once
# it is published: before anything is built or pushed, a real run looks at the registry for that tag (below), and
# only the registry's clear answer that the tag does not exist lets it go on.
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "ERROR: '$VERSION' is not a version: a version is three numbers with dots between them (such as 1.0.0), and the image is pushed under that tag alone" >&2; exit 1; }
[[ "$VERSION" =~ (^|\.)0[0-9] ]] && { echo "ERROR: '$VERSION' is not a version: no part of a version begins with 0 unless it is 0 (1.0.0, not 01.0.0), so that one version never gets two tags" >&2; exit 1; }
# The floor the image is checked against before its push is <major>.0.0, with clients of the major before it refused:
# a version below 1.0.0 has no such floor, and this image is published from 1.0.0 on.
[ "${VERSION%%.*}" != 0 ] || { echo "ERROR: '$VERSION' is below 1.0.0: this image is published from 1.0.0 on, and its check before the push needs a version floor of at least 1.0.0" >&2; exit 1; }

IMAGE=ghcr.io/silencelen/andvari-server
PLATFORMS="linux/amd64,linux/arm64"
SINGLE_ARCH=0 DRY_RUN=0 PROBE_ONLY=""
while [ "$#" -gt 0 ]; do
  a="$1"; shift
  case "$a" in
    --latest)      echo "ERROR: --latest is not offered: every version is published under its own tag only, so an update is always a version the operator named in .env" >&2; exit 1 ;;
    --single-arch) SINGLE_ARCH=1 ;;
    --dry-run)     DRY_RUN=1 ;;
    --probe-only)
      if [ "$#" = 0 ] || [ -z "$1" ] || [ "${1#-}" != "$1" ]; then
        echo "ERROR: --probe-only needs the image to check, such as --probe-only <image>:<version>" >&2; exit 1
      fi
      PROBE_ONLY="$1"; shift ;;
    *) echo "ERROR: unknown flag $a" >&2; exit 1 ;;
  esac
done
if [ -n "$PROBE_ONLY" ] && [ "$SINGLE_ARCH" = 1 ]; then
  echo "ERROR: --probe-only checks an image already on this host and builds nothing, so --single-arch has no meaning with it" >&2; exit 1
fi

run() { if [ "$DRY_RUN" = 1 ]; then echo "DRY-RUN: $*"; else "$@"; fi }

# --- the version floor on the built image, before any push ---
# The server in the image must refuse every client of the major version before its own and a request that declares no
# client (426 upgrade_required), and let clients of this version and the open paths through. A throwaway server from
# the image just built answers that table: its own temp data folder, its port bound to the loopback address only, and
# its setup link never shown or logged (setup runs with --log-driver none and its standard output goes nowhere). Any
# other answer stops the run before anything is pushed; the container, the temp folder and the image built for the
# check are removed however the run ends. Plain docker and curl only, so it runs the same under Docker Desktop.
# The server is given a downloads folder as a deployment gives one (ANDVARI_DOWNLOADS_DIR, andvari.env.template and
# docs/self-hosting.md "The apps' own updates"): without one it answers 404 under /downloads/ (spec 03 §0.2), so the
# open row asks for the one small file in that folder, which a server with the folder answers 200 with its bytes
# (spec 03 row 91). The folder is a temp folder mounted read-only beside /data, not inside it: the entrypoint gives
# /data to the image's user (chown -R), which a read-only mount inside /data would stop.
MAJOR="${VERSION%%.*}"
if [ "$MAJOR" = 1 ]; then BELOW=0.30.0; else BELOW="$((MAJOR - 1)).0.0"; fi
PROBE_PORT=18090
PROBE_ORIGIN="http://127.0.0.1:$PROBE_PORT"
PROBE_NAME="andvari-probe-$$"
PROBE_TABLE=("android/$BELOW 426" "web/$BELOW 426" "extension/$BELOW 426" "NONE 426"
             "android/$VERSION 200" "web/$VERSION 200" "cli/$VERSION 200")
PROBE_DL_FILE=andvari-probe.txt PROBE_DL_TEXT="andvari publish-image probe" PROBE_DL_MOUNT=/andvari-downloads
PROBE_OPEN=(/healthz "/downloads/$PROBE_DL_FILE" /)
# PROBE_IMAGE: the image the server is started from. PROBE_KEEP: 1 when that image stays on the host after a pass
# (the single-arch image is the one pushed; a --probe-only image was there before the run and always stays).
PROBE_IMAGE="andvari-server-probe:$VERSION" PROBE_KEEP=0
PROBE_RAN=0 PROBE_PASSED=0 PROBE_DIR="" PROBE_JAR="" META=""

# Removes what the check made; safe to call twice. The entrypoint gives the data folder to the image's own user, so
# the folder is emptied from inside the image before this host removes it.
probe_cleanup() {
  [ "$PROBE_RAN" = 1 ] || return 0
  PROBE_RAN=0
  docker rm -f "$PROBE_NAME" > /dev/null 2>&1 || true
  if [ -n "$PROBE_DIR" ] && [ -d "$PROBE_DIR" ]; then
    if [ -d "$PROBE_DIR/data" ]; then
      docker run --rm --network none --log-driver none -v "$PROBE_DIR/data:/data" --entrypoint find "$PROBE_IMAGE" \
        /data -mindepth 1 -delete > /dev/null 2>&1 || true
    fi
    rm -rf "$PROBE_DIR" 2> /dev/null || true
    if [ -d "$PROBE_DIR" ]; then
      echo "WARNING: could not remove $PROBE_DIR, the throwaway server's data and settings: remove it by hand" >&2
    fi
  fi
  if [ -z "$PROBE_ONLY" ] && { [ "$PROBE_KEEP" != 1 ] || [ "$PROBE_PASSED" != 1 ]; }; then
    docker rmi "$PROBE_IMAGE" > /dev/null 2>&1 || true
  fi
}
cleanup() {
  probe_cleanup
  if [ -n "$META" ]; then rm -f "$META"; fi
}
trap cleanup EXIT

probe_failed() {
  echo "ERROR: $1" >&2
  if [ -n "$PROBE_ONLY" ]; then
    echo "ERROR: the version floor check failed on $PROBE_IMAGE." >&2
  else
    echo "ERROR: the version floor check failed on the built image: nothing was pushed." >&2
  fi
  exit 1
}

# probe_ask <path> <client, or NONE for no header> <GET|POST>: prints the status (000 when nothing answered) and
# leaves the body in $PROBE_DIR/body.
probe_ask() {
  local args=(-sS -o "$PROBE_DIR/body" -w '%{http_code}' --max-time 5)
  if [ "$3" = POST ]; then
    args+=(-X POST -H 'Content-Type: application/json' --data '{"email":"probe@example.invalid"}')
  fi
  if [ "$2" != NONE ]; then args+=(-H "X-Andvari-Client: $2"); fi
  : > "$PROBE_DIR/body"
  curl "${args[@]}" "$PROBE_ORIGIN$1" 2> /dev/null || true
}

floor_check() {
  local row client want got mark path tries=0 miss=0 lines=()
  echo "==> the version floor on $PROBE_IMAGE (floor $MAJOR.0.0), from a throwaway server on $PROBE_ORIGIN"
  if [ "$DRY_RUN" = 1 ]; then
    echo "DRY-RUN: mktemp -d (the throwaway server's data folder <tmp>, removed at the end)"
    echo "DRY-RUN: docker run --rm --network none --log-driver none -v <tmp>/data:/data $PROBE_IMAGE setup --env-file /data/andvari.env --origin $PROBE_ORIGIN > /dev/null"
    echo "DRY-RUN: docker run --rm --network none --log-driver none -v <tmp>/data:/data --entrypoint cat $PROBE_IMAGE /data/andvari.env > <tmp>/andvari.env"
    echo "DRY-RUN: mkdir <tmp>/downloads with one file, $PROBE_DL_FILE: \"$PROBE_DL_TEXT\" (the server's downloads folder)"
    echo "DRY-RUN: docker run -d --name $PROBE_NAME -p 127.0.0.1:$PROBE_PORT:8080 -v <tmp>/data:/data -v <tmp>/downloads:$PROBE_DL_MOUNT:ro --env-file <tmp>/andvari.env -e ANDVARI_DOWNLOADS_DIR=$PROBE_DL_MOUNT $PROBE_IMAGE"
    echo "DRY-RUN: up to 60 tries a second apart: GET $PROBE_ORIGIN/healthz must answer 200 ok"
    for row in "${PROBE_TABLE[@]}"; do
      echo "DRY-RUN: POST $PROBE_ORIGIN/api/v1/auth/prelogin with X-Andvari-Client: ${row% *} must answer ${row##* }"
    done
    echo "DRY-RUN: GET ${PROBE_OPEN[*]} without the header must answer 200 (/downloads/$PROBE_DL_FILE with that file's text)"
    echo "DRY-RUN: docker run --rm --network none --log-driver none $PROBE_IMAGE sha256sum /opt/andvari/andvari-server.jar"
    echo "DRY-RUN: docker rm -f $PROBE_NAME, and the data and downloads folders removed; any miss stops the run there, pushing nothing"
    return 0
  fi
  PROBE_RAN=1
  command -v curl > /dev/null 2>&1 || probe_failed "the check asks the throwaway server with curl, which this host does not have"
  PROBE_DIR="$(mktemp -d -t andvari-probe.XXXXXX)"
  mkdir "$PROBE_DIR/data"
  docker run --rm --network none --log-driver none -v "$PROBE_DIR/data:/data" "$PROBE_IMAGE" \
      setup --env-file /data/andvari.env --origin "$PROBE_ORIGIN" > /dev/null \
    || probe_failed "setup refused in $PROBE_IMAGE (its words above)"
  # The server reads its settings from its environment, as Compose's env_file gives them; the file setup wrote belongs
  # to the image's user, so it is read out through the image into this run's own folder.
  ( umask 077; docker run --rm --network none --log-driver none -v "$PROBE_DIR/data:/data" --entrypoint cat \
      "$PROBE_IMAGE" /data/andvari.env > "$PROBE_DIR/andvari.env" ) \
    || probe_failed "the settings file setup wrote could not be read back from $PROBE_IMAGE"
  # The downloads folder: readable by the image's user, which owns nothing here; it goes with the temp folder.
  if ! { mkdir "$PROBE_DIR/downloads" && printf '%s\n' "$PROBE_DL_TEXT" > "$PROBE_DIR/downloads/$PROBE_DL_FILE" \
      && chmod 755 "$PROBE_DIR/downloads" && chmod 644 "$PROBE_DIR/downloads/$PROBE_DL_FILE"; }; then
    probe_failed "the throwaway server's downloads folder could not be made in $PROBE_DIR"
  fi
  docker run -d --name "$PROBE_NAME" -p "127.0.0.1:$PROBE_PORT:8080" -v "$PROBE_DIR/data:/data" \
      -v "$PROBE_DIR/downloads:$PROBE_DL_MOUNT:ro" --env-file "$PROBE_DIR/andvari.env" \
      -e "ANDVARI_DOWNLOADS_DIR=$PROBE_DL_MOUNT" "$PROBE_IMAGE" > /dev/null \
    || probe_failed "the throwaway server did not start (is 127.0.0.1:$PROBE_PORT free?)"
  until [ "$(probe_ask /healthz NONE GET)" = 200 ] && grep -qx ok "$PROBE_DIR/body"; do
    tries=$((tries + 1))
    if [ "$tries" -ge 60 ]; then
      docker logs --tail 40 "$PROBE_NAME" >&2 2>&1 || true
      probe_failed "the throwaway server did not answer GET /healthz with ok in 60 tries a second apart (its last lines above)"
    fi
    sleep 1
  done
  for row in "${PROBE_TABLE[@]}"; do
    client="${row% *}" want="${row##* }"
    got="$(probe_ask /api/v1/auth/prelogin "$client" POST)" mark=ok
    if [ "$got" != "$want" ]; then
      mark=MISS
    elif [ "$want" = 426 ] && ! grep -Eq '"error"[[:space:]]*:[[:space:]]*"upgrade_required"' "$PROBE_DIR/body"; then
      mark=MISS got="$got, but not upgrade_required"
    fi
    [ "$mark" = ok ] || miss=1
    lines+=("$(printf '    %-4s POST /api/v1/auth/prelogin  X-Andvari-Client: %-22s want %s, got %s' "$mark" "$client" "$want" "$got")")
  done
  for path in "${PROBE_OPEN[@]}"; do
    got="$(probe_ask "$path" NONE GET)" mark=ok
    if [ "$got" != 200 ]; then
      mark=MISS
    elif [ "$path" = "/downloads/$PROBE_DL_FILE" ] && ! grep -qxF "$PROBE_DL_TEXT" "$PROBE_DIR/body"; then
      mark=MISS got="$got, but not the file's text"
    fi
    [ "$mark" = ok ] || miss=1
    lines+=("$(printf '    %-4s GET  %-22s  (no X-Andvari-Client)%-16s want 200, got %s' "$mark" "$path" "" "$got")")
  done
  printf '%s\n' "${lines[@]}"
  [ "$miss" = 0 ] || probe_failed "the server in $PROBE_IMAGE gave another answer than the table wants (MISS above)"
  PROBE_JAR="$(docker run --rm --network none --log-driver none "$PROBE_IMAGE" sha256sum /opt/andvari/andvari-server.jar 2> /dev/null | cut -d' ' -f1 || true)"
  [[ "$PROBE_JAR" =~ ^[0-9a-f]{64}$ ]] || probe_failed "the server jar's sha256 could not be read from $PROBE_IMAGE"
  echo "    every row as wanted; the server jar checked: sha256 $PROBE_JAR"
  PROBE_PASSED=1
  probe_cleanup
}

if [ -n "$PROBE_ONLY" ]; then
  PROBE_IMAGE="$PROBE_ONLY" PROBE_KEEP=1
  floor_check
  if [ "$DRY_RUN" = 1 ]; then echo "==> dry run: nothing was checked"; else echo "==> $PROBE_IMAGE passed the version floor check"; fi
  exit 0
fi

# --- the wording: the image carries the server and the web app, and no release is made while any line a person reads
# still waits for its approved words. Before anything else, a dry run too: the build's own check
# (gradle/release-wording.gradle.kts) reads the tree and names every such line. It runs inside the image build, as the
# Dockerfile's `wording` stage, which holds the Android SDK that Gradle's configuration needs, so this host needs no
# JDK, SDK or Gradle cache. That stage alone is built, over the whole build context, with the build cache as its only
# output: no image is made or loaded, nothing is tagged and nothing is pushed. buildx takes type=cacheonly as no output
# at all, on its docker driver too (where a build given no --output would load an image). --progress=plain shows the
# check's own words in full.
WORDING_CHECK=(docker buildx build --target wording --output type=cacheonly --progress=plain .)
echo "==> the wording: ${WORDING_CHECK[*]}"
"${WORDING_CHECK[@]}" \
  || { echo "ERROR: checkReleaseWording refused (above): a line a person reads still waits for its approved words, or the check could not run. No image was built or pushed." >&2; exit 1; }

# --- one real run at a time: two runs that both looked before either pushed would both push ---
# The lock is held on a file that is never removed, from here (before the look at the registry) until the process
# ends, after its push; the system lets go of it with the process however it ends, so no stale state stays behind.
if [ "$DRY_RUN" != 1 ]; then
  command -v flock >/dev/null 2>&1 \
    || { echo "ERROR: one run at a time needs flock, which this host does not have. Nothing was pushed." >&2; exit 1; }
  LOCK_FILE="${TMPDIR:-/tmp}/andvari-publish-image.lock"
  exec 9>>"$LOCK_FILE"
  flock -n 9 \
    || { echo "ERROR: another run of publish-image.sh holds $LOCK_FILE on this host; this run built and pushed nothing." >&2; exit 1; }
fi

# --- auth (skipped on --dry-run — never authenticate for real when only printing commands) ---
if [ "${DRY_RUN:-0}" != 1 ]; then
  if [ -n "${GHCR_TOKEN:-}" ]; then
    printf '%s' "$GHCR_TOKEN" | docker login ghcr.io -u silencelen --password-stdin
  elif command -v gh >/dev/null 2>&1 && gh auth token >/dev/null 2>&1; then
    gh auth token | docker login ghcr.io -u silencelen --password-stdin
  else
    echo "NOTE: no GHCR_TOKEN and no gh auth — assuming docker is already logged in to ghcr.io" >&2
  fi
fi

# --- the look: is this version's tag already published? (decided on 22 November 2026) ---
# `docker buildx imagetools inspect <image>:<version>` answering means the tag exists: stop. Only one answer lets
# the run go on: a failed look whose words hold the line "ERROR: <image>:<version>: not found", buildx's report of a
# tag the registry does not have. That wording is taken from buildx as this script expects it and has not been tried
# against the registry from this script: if buildx words it otherwise, the run stops here, which is the safe side.
# Every other outcome (no login, no network, words this script does not know, a look that ran out of its 60 seconds,
# a host without buildx) is no answer, and the run stops with the registry's own words. A dry run makes the same look
# (a look changes nothing) and says what a real run would do; it does not log in, so where its look gets no answer it
# says so and goes on with its plan.
REF="$IMAGE:$VERSION"
LOOK_SAID="" LOOK_STATUS=0
# 0: the registry has no such tag; 1: the tag is published; 2: no buildx; 3: no answer (LOOK_SAID, LOOK_STATUS).
look_at_the_registry() {
  docker buildx version >/dev/null 2>&1 || return 2
  local limit=()
  # A look that never answers would hold the run: it gets 60 seconds where `timeout` is there (its status is then 124).
  command -v timeout >/dev/null 2>&1 && limit=(timeout 60)
  LOOK_SAID="$("${limit[@]}" docker buildx imagetools inspect "$REF" 2>&1)" || LOOK_STATUS=$?
  [ "$LOOK_STATUS" = 0 ] && return 1
  printf '%s\n' "$LOOK_SAID" | grep -qxF "ERROR: $REF: not found" && return 0
  return 3
}
echo "==> the look at the registry: docker buildx imagetools inspect $REF"
look=0; look_at_the_registry || look=$?
case "$look" in
  0) echo "==> the registry has no $REF yet: going on" ;;
  1)
    if [ "$DRY_RUN" = 1 ]; then
      echo "==> dry run: nothing was pushed; a real run would stop here: $REF is already published, and a published version is never pushed again"
      exit 0
    fi
    echo "ERROR: $REF is already published (the registry answered the look for that tag), and a published version is never pushed again. Nothing was pushed." >&2
    exit 1 ;;
  2)
    if [ "$DRY_RUN" = 1 ]; then
      echo "==> dry run: nothing was pushed; a real run would stop here: the look at the registry needs docker buildx, which this host does not have"
      exit 0
    fi
    echo "ERROR: the look at the registry for $REF needs docker buildx (docker buildx imagetools inspect), which this host does not have. Nothing was pushed." >&2
    exit 1 ;;
  *)
    ran_out=""; [ "$LOOK_STATUS" = 124 ] && ran_out=" (the look ran out of its 60 seconds)"
    echo "The registry's words for the look at $REF (status $LOOK_STATUS)$ran_out:" >&2
    printf '%s\n' "$LOOK_SAID" | sed 's/^/    /' >&2
    if [ "$DRY_RUN" = 1 ]; then
      echo "==> dry run: this look did not answer that $REF does not exist (a dry run does not log in itself; docker used any login it already holds)"
    else
      echo "ERROR: the look at the registry did not answer that $REF does not exist, so this run cannot tell whether that version is published. Nothing was pushed." >&2
      exit 1
    fi ;;
esac

TAGS=(-t "$IMAGE:$VERSION")

META="$(mktemp -t andvari-image-meta.XXXXXX)"   # removed by cleanup (trap above)

BUILT_WITH=buildx
if [ "$SINGLE_ARCH" = 1 ] || ! docker buildx version >/dev/null 2>&1; then
  BUILT_WITH=single
  echo "==> single-arch build + push ($(docker version -f '{{.Server.Arch}}' 2>/dev/null || echo host-arch))"
  run docker build "${TAGS[@]}" .
  # The image just built is the one pushed: it is checked first, and removed again on a miss.
  PROBE_IMAGE="$IMAGE:$VERSION" PROBE_KEEP=1
  floor_check
  run docker push "$IMAGE:$VERSION"
else
  echo "==> buildx multi-arch build + push: $PLATFORMS"
  docker buildx inspect andvari-builder >/dev/null 2>&1 \
    || run docker buildx create --name andvari-builder --driver docker-container
  # A local amd64 image of the same tree, from the same builder, for the check before the push. The jar and web
  # stages are pinned to the build platform, so the push below reuses them from the builder's cache.
  run docker buildx build --builder andvari-builder --platform linux/amd64 --load -t "$PROBE_IMAGE" .
  floor_check
  # Until 2026-09-13 provenance was explicitly DISABLED here, so the pushed index carried
  # no SLSA attestation and no SBOM — a self-hoster could pull an image they could not tie to the
  # source they can read. `mode=max` records the full build definition (Dockerfile, base-image
  # digests, build args); `sbom=true` attaches the per-release SBOM the trust-attestation
  # strategy promised. Both ride inside the OCI index as attestation manifests, so
  # `docker buildx imagetools inspect` shows them and plain pulls are unaffected.
  # --metadata-file captures the pushed index digest — the ONE identifier that names these exact
  # bytes across registries and tags — so it can be printed and recorded below.
  run docker buildx build --builder andvari-builder --platform "$PLATFORMS" \
      "${TAGS[@]}" --provenance=mode=max --sbom=true --metadata-file "$META" --push .
fi

if [ "$DRY_RUN" = 1 ]; then
  echo "    DRY-RUN: would print the pushed index digest here (from $META / imagetools inspect)"
  if [ "$BUILT_WITH" = buildx ]; then
    echo "DRY-RUN: docker run --rm --network none --platform linux/amd64 $IMAGE:$VERSION@<digest> sha256sum /opt/andvari/andvari-server.jar (must be the checked jar's sha256)"
  fi
  if [ "$look" = 0 ]; then
    echo "==> dry run: nothing was pushed; a real run would publish $IMAGE:$VERSION"
  else
    echo "==> dry run: nothing was pushed, and this dry run could not learn whether $IMAGE:$VERSION is published; a real run logs in where it has a token (GHCR_TOKEN or gh), makes the look again, and stops there, building nothing, unless that look answers that the tag does not exist"
  fi
  exit 0
fi
echo "==> published: $IMAGE:$VERSION"
# Print + record the immutable identity of what was just pushed. A tag can be re-pointed; a digest
# cannot. The line goes into the GitHub release body / SHA256SUMS by the release ceremony
# (docs/runbooks/release-signing-keys.md), so a self-hoster can pin
# `image: ghcr.io/silencelen/andvari-server:<ver>@sha256:…` in deploy/docker-compose.yml and verify the
# provenance with `docker buildx imagetools inspect <ref> --format '{{json .Provenance}}'`.
DIGEST=""
if [ -f "$META" ]; then DIGEST=$(jq -r '."containerimage.digest" // empty' "$META" 2>/dev/null || true); fi
# Single-arch path (plain docker push) writes no metadata file; ask the registry instead.
[ -n "$DIGEST" ] || DIGEST=$(docker buildx imagetools inspect "$IMAGE:$VERSION" --format '{{.Manifest.Digest}}' 2>/dev/null || true)
if [ -n "$DIGEST" ]; then
  echo "    digest: $IMAGE@$DIGEST"
  echo "    pin as: image: $IMAGE:$VERSION@$DIGEST   # deploy/docker-compose.yml (ANDVARI_VERSION=$VERSION@$DIGEST also works)"
  echo "    record that digest line in the release notes + SHA256SUMS — it is the image's only verifiable identity"
  mkdir -p build && echo "$IMAGE:$VERSION@$DIGEST" > "build/image-digest-$VERSION.txt" \
    && echo "    written: build/image-digest-$VERSION.txt (gitignored release artefact — attach it to the release)"
else
  echo "    WARNING: could not determine the pushed digest — run: docker buildx imagetools inspect $IMAGE:$VERSION" >&2
fi
echo "    smoke: docker run --rm $IMAGE:$VERSION recovery-cli   # prints usage"
echo "    remember the one-time package-visibility flip if this was the first push (header of this script)"

# The pushed amd64 image must carry the jar that passed the check: the jar stage is pinned to the build platform and
# came from the builder's cache, so it should be the same bytes. The single-arch path pushed the checked image itself.
if [ "$BUILT_WITH" = buildx ] && [ -z "$DIGEST" ]; then
  echo "ERROR: ****************************************************************************************" >&2
  echo "ERROR: no digest was found for the pushed $IMAGE:$VERSION, so the pushed jar cannot be compared with" >&2
  echo "ERROR: the jar that passed the version floor check (sha256 $PROBE_JAR). $IMAGE:$VERSION IS PUSHED already:" >&2
  echo "ERROR: find its digest (docker buildx imagetools inspect $IMAGE:$VERSION), then run" >&2
  echo "ERROR: docker run --rm --platform linux/amd64 $IMAGE:$VERSION@<digest> sha256sum /opt/andvari/andvari-server.jar" >&2
  echo "ERROR: and decide whether it stays before anyone is told to pull it." >&2
  echo "ERROR: ****************************************************************************************" >&2
  exit 1
elif [ "$BUILT_WITH" = buildx ]; then
  PUSHED_JAR="$(docker run --rm --network none --platform linux/amd64 "$IMAGE:$VERSION@$DIGEST" sha256sum /opt/andvari/andvari-server.jar 2> /dev/null | cut -d' ' -f1 || true)"
  if [ -n "$PUSHED_JAR" ] && [ "$PUSHED_JAR" = "$PROBE_JAR" ]; then
    echo "    the pushed amd64 image carries the checked server jar: sha256 $PROBE_JAR"
  else
    echo "ERROR: ****************************************************************************************" >&2
    echo "ERROR: the pushed amd64 server jar (sha256 ${PUSHED_JAR:-could not be read}) is not the jar that passed" >&2
    echo "ERROR: the version floor check (sha256 $PROBE_JAR). $IMAGE:$VERSION IS PUSHED already:" >&2
    echo "ERROR: decide whether it stays before anyone is told to pull it." >&2
    echo "ERROR: ****************************************************************************************" >&2
    exit 1
  fi
fi
