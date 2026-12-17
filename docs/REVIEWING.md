# Reviewing changes to andvari

Everyone who reviews a change to andvari uses this page: the maintainer, outside reviewers and AI reviewers alike, so every change meets the same bar. The checklist below is for changes that touch the security paths listed at the end of this page. Those changes also need the maintainer's approving review, given after the andvari security check has passed.

## The checklist

A change to a security path is ready when all of these hold:

- It adds no cryptographic primitive or parameter without a design record in docs/design, and it uses cryptography only through the core's CryptoProvider and the web's and the extension's crypto modules.
- Random keys and nonces come from the system's secure random number generator, and other keys are derived only as the spec says. Keys are never logged, never put in a URL and never stored unsealed, and they are zeroed after use where the platform allows it.
- Every seal is authenticated encryption whose associated data binds it to what it belongs to (an account, a vault or an item) and to its purpose. No nonce is used twice, and each key has one purpose.
- Sign-in proofs are bound to the origin, the purpose and a nonce, and a ticket works once. Checks that can refuse a request run before any costly work or change, and a refusal doesn't tell an outsider which check failed or whether an account exists.
- Input from outside is bounded before any memory is allocated for it, and arithmetic on sizes is checked for overflow.
- A failure leaves nothing half-written and lets nothing through. Error messages never include a secret.
- Tests fail first, before the fix makes them pass. Test vectors don't change without a design record.
- Every claim the apps make to people about their safety is true and uses the project's approved wording.
- The andvari security check is green.

## Security paths

The paths below are the security paths. A change that touches any of them is reviewed against the checklist above and needs the maintainer's approving review.

<!-- andvari-security-paths:begin -->
```text
# Code that holds keys, seals, signs in, trusts, locks, wipes or guards against loss
core/src/**/kotlin/io/silencelen/andvari/core/crypto/**
core/src/**/kotlin/io/silencelen/andvari/core/trust/**
core/src/**/kotlin/io/silencelen/andvari/core/ios/**
core/src/**/kotlin/io/silencelen/andvari/core/client/**
core/src/**/kotlin/io/silencelen/andvari/core/client/AndvariApi.kt
core/src/**/kotlin/io/silencelen/andvari/core/app/engine/**
core/src/**/kotlin/io/silencelen/andvari/core/model/wire/**
core/src/**/Export*.kt
**/Backup*.kt
**/*Restore*.kt
server/src/main/**
extension/manifest*.json
extension/*.html
extension/*.js
extension/build.mjs
extension/package.mjs
extension/osv-scanner.toml
extension/tsconfig*.json
extension/src/**
web/src/crypto/**
web/src/api/**
web/src/vault/**
web/src/vault/store.ts
web/src/vault/idbcache.ts
web/src/vault/account*.ts
web/src/vault/session*.ts
web/src/vault/kit*.ts
web/src/vault/recoverymirror.ts
web/src/export/**
web/src/import/**
web/src/vendor/**
web/src/appFilesIntegrity.ts
web/src/buildSalt.ts
web/src/webCacheSeam.ts
web/public/**
web/index.html
**/*csp*
**/*headers*
app-android/src/main/AndroidManifest.xml
app-android/src/main/res/xml/**
app-android/src/*/kotlin/**/autofill/**
**/QuickUnlock*.kt
app-android/**/*keystore*
app-android/**/*biometric*
app-android/**/*secret*
app-android/**/*crypto*
app-desktop/**/*keystore*
app-desktop/**/*keychain*
app-desktop/**/*secret*
app-desktop/**/*crypto*
app-desktop/**/*quickunlock*
app-desktop/**/*.wxs
app-desktop/**/*.wxi
app-desktop/**/*msi*
app-desktop/**/*install*
app-desktop/**/*.properties
app-desktop/release-jdk-check/**
app-ios/**/*.entitlements
app-ios/**/Info.plist
app-ios/project.yml
app-ios/**/*keychain*
app-ios/**/*secret*
app-ios/**/*crypto*
app-ios/**/*quickunlock*
app-ios/**/*autofill*
app-ios/**/*credential*
app-ios/AndvariAutoFill/**
app-ios/AndvariSafari/**
tools/andvari-cli/src/main/**
tools/backup-cli/**
tools/recovery-cli/**
tools/update-signer/**
tools/*-vectors/**
tools/vector-gen/**
tools/hostile-harness/**

# The tests that pin that code
server/src/test/**
extension/src/**/*.test.ts
extension/src/testing/**
web/src/vault/**/*.test.ts
web/src/journeys/**
tools/andvari-cli/src/test/**

# What the code promises and how it is checked
spec/01-*
spec/01-*/**
spec/03-*
spec/03-*/**
spec/04-*
spec/04-*/**
spec/05-*
spec/05-*/**
spec/07-*
spec/07-*/**
spec/08-*
spec/08-*/**
spec/test-vectors/**
spec/psl/**
spec/public-instance.json
**/SECURITY.md
docs/REVIEWING.md
**/CODEOWNERS

# What people read and follow: install commands, download addresses and hashes, self-hosting steps
README.md
CONTRIBUTING.md
docs/**

# The words the apps say to people, and the iPhone's screens that hold its words, where a change could mislead someone about their secrets
web/src/ui/copy.ts
**/UiText.kt
core/**/*Copy.kt
app-desktop/**/*Copy.kt
app-ios/Andvari/Views/**
app-ios/**/Localizable*
app-android/src/*/res/values*/strings*.xml

# Instruction files for coding tools, wherever they are, and the config that runs on a contributor's machine when they open the repo
# A changed instruction file steers every later run of those tools. They are covered by kind, not by name:
# every Markdown file, in each spelling of its extension, and every dot-file and dot-folder with everything in it,
# at any depth
**/*.md
**/*.MD
**/*.Md
**/*.mD
**/.*
**/.*/**

# How it is built, signed and shipped
scripts/**/*.ps1
scripts/**/build*.sh
scripts/**/release-spec.sh
scripts/**/gh-release.sh
scripts/**/publish-*.sh
scripts/**/package-arch.sh
scripts/**/passkeys-switch.sh
scripts/**/recovery-drill.sh
scripts/**/prune-artifacts.sh
scripts/**/verify.sh
scripts/ci/**
**/release-key.asc
**/Dockerfile
**/.dockerignore
deploy/**
.github/**
gradle/**
gradlew
gradlew.bat
**/*.gradle.kts
**/gradle.properties
**/gradle-wrapper.properties
**/package.json
**/package-lock.json
**/npm-shrinkwrap.json
**/yarn.lock
**/pnpm-lock.yaml
**/.npmrc
**/*.lock
**/*.lockfile
**/*.versions.toml
**/Package.swift
**/Package.resolved
**/Podfile
**/Podfile.lock
**/project.yml
**/requirements*.txt
**/vite.config.*
**/vitest.config.*
**/tsconfig*.json
**/jest.config.*
**/*.config.mjs
**/.nvmrc
**/.node-version
**/proguard*.pro
.gitattributes
**/.gitattributes
.gitmodules
.lfsconfig
```
<!-- andvari-security-paths:end -->

.github/CODEOWNERS is made from this list, and a check fails if the two differ.
