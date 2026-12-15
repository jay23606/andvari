pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "andvari"

include(":core")
include(":server")
// -PandvariNoAndroid=true leaves the Android app out of the build. The Windows release builds pass it (the desktop
// installer and the update-signer, scripts/build-windows.ps1 and the release script beside it): they run on the machine
// that holds the signing key, where no plugin that only the Android app applies (Paparazzi, for its screen images) is
// to be resolved or run. Every other build leaves it unset. scripts/ci/no-android-build.test.sh checks both.
if (providers.gradleProperty("andvariNoAndroid").orNull != "true") include(":app-android")
include(":app-desktop")
include(":tools:vector-gen")
include(":tools:recovery-cli")
include(":tools:backup-cli")
include(":tools:andvari-cli")
// The hostile-server harness: tests only. An image build copies only the modules it needs, so this one may be absent.
if (file("tools/hostile-harness").isDirectory) include(":tools:hostile-harness")
include(":tools:update-signer")
// The iOS UI tests' seeding tool. An image build copies only the modules it needs, so this one may be absent.
if (file("tools/uitest-seed").isDirectory) include(":tools:uitest-seed")
