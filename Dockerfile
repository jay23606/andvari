# andvari — self-host container image (design 2026-07-15 §8).
#
# One image = server shadowJar + built web assets + recovery-cli as a subcommand:
#   the server: deploy/docker-compose.yml runs ghcr.io/silencelen/andvari-server:<ver> on ./data
#   docker run --rm --network none --log-driver none ghcr.io/silencelen/andvari-server:<ver> \
#       recovery-cli keygen                                            # operator recovery key
#   (--log-driver none: keygen prints the recovery seed, and docker copies an attached
#   container's stdout to its log driver)
#   docker run --rm --log-driver none -v "$PWD/data:/data" ghcr.io/silencelen/andvari-server:<ver> \
#       setup --env-file /data/andvari.env --origin https://vault.example.org   # then: mv data/andvari.env .
#   docker run --rm -v "$PWD/data:/data" -v "$PWD/andvari.env:/andvari.env:ro" ghcr.io/silencelen/andvari-server:<ver> \
#       admin status --env-file /andvari.env                                # host commands
#
# Multi-arch (amd64/arm64) friendly: the two build stages are pinned to
# $BUILDPLATFORM (jars and vite output are architecture-independent), so a
# `docker buildx build --platform linux/amd64,linux/arm64` compiles ONCE on the
# build host and only the runtime stage is per-target-arch. Published by hand
# from a maintainer build host via scripts/publish-image.sh — NOT from CI.
#
# The build is the same two steps a from-source build does by hand:
# `gradle :server:shadowJar` + web `npm run build`.
# NOTE :core is Kotlin Multiplatform with an androidTarget(), so Gradle
# CONFIGURATION needs an Android SDK even though only JVM jars are built here —
# the sdk stage installs cmdline-tools + platform android-35 (core compileSdk),
# and the jar stage and the wording check's stage are built on it.

# ---------- web assets (tsc + vite) ----------
FROM --platform=$BUILDPLATFORM node:22-bookworm-slim@sha256:6c74791e557ce11fc957704f6d4fe134a7bc8d6f5ca4403205b2966bd488f6b3 AS web
WORKDIR /src/web
COPY web/package.json web/package-lock.json ./
# --ignore-scripts (audit H98): npm runs every dependency's preinstall/install/postinstall hook by
# default, which is arbitrary code execution at install time for a compromised transitive package
# — on the image build and on the release host. Nothing in this lockfile needs a hook to work:
# the only package with an install script is esbuild, whose postinstall merely swaps in the
# platform binary that the optional @esbuild/<platform> package already provides. web/.npmrc
# carries the same setting for developer installs; this flag makes the image build honour it
# even if that file is ever dropped from the COPY above.
RUN npm ci --no-audit --no-fund --ignore-scripts
COPY web/ ./
# `npm run build` = `tsc --noEmit && vite build`, and tsc type-checks the test
# files too — web/src/extension-pins.test.ts imports ../../extension/src/* and
# the vector tests point at ../../spec/test-vectors, so both siblings must
# exist relative to /src/web for the check to pass (as it does on the build
# hosts). vite itself only bundles the app graph.
COPY extension/ /src/extension/
COPY spec/test-vectors/ /src/spec/test-vectors/
RUN npm run build   # → dist/

# ---------- Android SDK: the base of the jar stage and the wording check's stage ----------
FROM --platform=$BUILDPLATFORM eclipse-temurin:17-jdk-jammy@sha256:723151f3fc88ca2060153ee08ab8dbbea7983d6ed6f2622fe440acf178737c94 AS sdk
# Android SDK: needed only so AGP can configure :core's androidTarget (and, in
# the wording stage, the whole build, Android app included). No Android compile
# task runs. Licenses are accepted so AGP may fetch any extra component it wants
# at configuration time.
ARG ANDROID_CLT=commandlinetools-linux-11076708_latest.zip
ENV ANDROID_HOME=/opt/android-sdk
RUN apt-get update && apt-get install -y --no-install-recommends curl unzip \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p "$ANDROID_HOME/cmdline-tools" \
    && curl -fsSL "https://dl.google.com/android/repository/$ANDROID_CLT" -o /tmp/clt.zip \
    && unzip -q /tmp/clt.zip -d "$ANDROID_HOME/cmdline-tools" \
    && mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest" \
    && rm /tmp/clt.zip \
    && yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null \
    && "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" \
         "platforms;android-35" "build-tools;35.0.0" >/dev/null

# ---------- server + recovery-cli shadowJars ----------
# Built on the sdk stage, so it keeps that stage's $BUILDPLATFORM and ANDROID_HOME.
FROM sdk AS jars
WORKDIR /src
# Gradle wrapper + build grammar first (layer-cache friendly).
COPY gradlew gradle.properties settings.gradle.kts build.gradle.kts ./
COPY gradle/ gradle/
# Only the modules this image builds. app-android/app-desktop and the other
# tools are dropped from settings so their (heavier) configuration never runs.
COPY core/ core/
COPY server/ server/
COPY tools/recovery-cli/ tools/recovery-cli/
# core's Test tasks declare spec/test-vectors as an input dir; keep it present.
COPY spec/test-vectors/ spec/test-vectors/
# server's processResources bundles the self-host docs + deploy files into the jar's
# selfhost/ classpath (SERVER-4 / §8.1); absent ⇒ /selfhost serves a stub, never the SPA
# fallback. A from-source build has the whole checkout on hand; this image copies only the
# modules it needs, so these files must be named explicitly.
COPY docs/self-hosting.md docs/self-hosting.md
COPY deploy/docker-compose.yml deploy/docker-compose.caddy.yml deploy/andvari.env.template deploy/
RUN sed -i -e '/":app-android"/d' -e '/":app-desktop"/d' \
           -e '/":tools:vector-gen"/d' -e '/":tools:backup-cli"/d' \
           -e '/":tools:update-signer"/d' settings.gradle.kts \
    && ! grep -q 'app-android' settings.gradle.kts \
    && rm -f local.properties \
    && ./gradlew --no-daemon :server:shadowJar :tools:recovery-cli:shadowJar

# ---------- the release wording check (scripts/publish-image.sh builds it alone, with --target wording) ----------
# No part of the image: no stage copies from it or builds on it, and it is not the last stage, so a build without
# --target (a self-hoster's docker build or docker compose build) never runs it. publish-image.sh builds this stage
# alone before it locks, logs in, looks at the registry or builds the image, with the build cache as the only output
# (no image made or loaded, nothing pushed), so its build host needs only docker. The check is the one a host run of
# ./gradlew checkReleaseWording makes, on the same tree: the whole build context (.dockerignore as it is) and
# settings.gradle.kts as committed, no module dropped. It reads the modules' source sets and the files named in
# gradle/release-wording.gradle.kts, and no .git.
FROM sdk AS wording
WORKDIR /src
COPY . .
RUN ./gradlew --no-daemon checkReleaseWording

# ---------- runtime ----------
FROM eclipse-temurin:17-jre-jammy@sha256:475d8e96b4b2bfe08999e5e854755c773af1581acdf959a4545d88f0696a2339
LABEL org.opencontainers.image.source="https://github.com/silencelen/andvari" \
      org.opencontainers.image.description="andvari server: the server, the web vault and recovery-cli in one image. andvari is a free, open-source password manager." \
      org.opencontainers.image.licenses="AGPL-3.0-or-later AND GPL-3.0-or-later"
# We install no HTTP client here; the base image may carry its own, frozen by its digest above. The
# HEALTHCHECK below uses none: it is the base's own bash (an essential package of Ubuntu jammy)
# opening /dev/tcp. The build proves that here: a bash without network redirections answers "No such
# file or directory" for /dev/tcp, one with them "Connection refused" (nothing listens on port 9).
# The check needs loopback up and nothing listening on 127.0.0.1:9 inside the build: true on docker's
# default, none and buildkit networks; a --network=host build on a host serving port 9 fails falsely.
RUN bash -c 'exec 3<>/dev/tcp/127.0.0.1/9' 2>&1 | grep -q 'Connection refused' \
    && groupadd -g 10001 andvari && useradd -u 10001 -g andvari -M -d /opt/andvari -s /usr/sbin/nologin andvari \
    && mkdir -p /opt/andvari /data
COPY --from=jars /src/server/build/libs/andvari-server*.jar /opt/andvari/andvari-server.jar
COPY --from=jars /src/tools/recovery-cli/build/libs/andvari-recovery-cli*.jar /opt/andvari/andvari-recovery-cli.jar
COPY --from=web /src/web/dist/ /opt/andvari/web/
COPY deploy/docker-entrypoint.sh /usr/local/bin/docker-entrypoint.sh
RUN chmod +x /usr/local/bin/docker-entrypoint.sh && chown -R andvari:andvari /opt/andvari /data

# Container-internal defaults; the compose env_file overrides/extends these.
# /data is the ONE state dir (SQLite db + blob dir) — bind-mount it.
ENV ANDVARI_HOST=0.0.0.0 \
    ANDVARI_PORT=8080 \
    ANDVARI_DB=/data/andvari.db \
    ANDVARI_BLOB_DIR=/data/blobs \
    ANDVARI_WEB_DIR=/opt/andvari/web

EXPOSE 8080
# Healthy only when GET /healthz on the server's own port (ANDVARI_PORT, which the server reads; 8080
# when unset) answers with an HTTP/1.x 200 status line within 4 s; a refused connection, any other
# status or no answer is unhealthy (exit 1). bash -c because the shell form's /bin/sh has no /dev/tcp.
# deploy/docker-compose.yml runs the same command.
HEALTHCHECK --interval=30s --timeout=5s --start-period=25s --retries=3 \
  CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/${ANDVARI_PORT:-8080} && printf "GET /healthz HTTP/1.0\r\nHost: 127.0.0.1:%s\r\n\r\n" "${ANDVARI_PORT:-8080}" >&3 && read -r -t 4 status <&3 && [[ $status =~ ^HTTP/1\.[01]\ 200([^0-9]|$) ]]' || exit 1
ENTRYPOINT ["/usr/local/bin/docker-entrypoint.sh"]
CMD ["server"]
