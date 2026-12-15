plugins {
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.kotlinJvm) apply false
    alias(libs.plugins.kotlinSerialization) apply false
    alias(libs.plugins.androidLibrary) apply false
    alias(libs.plugins.androidApplication) apply false
    alias(libs.plugins.kotlinAndroid) apply false
    alias(libs.plugins.kotlinCompose) apply false
    alias(libs.plugins.composeMultiplatform) apply false
}

// The version this build class path resolved for each module ("group:name" to version), read here in the root's own
// context. app-android puts the screen images' plugin on its own build class path and resolves every module both hold
// at these versions, so that plugin runs against the build's own AGP and Kotlin plugin versions.
extra["rootBuildClasspathVersions"] =
    buildscript.configurations.getByName("classpath").incoming.resolutionResult.allComponents
        .mapNotNull { it.moduleVersion }.associate { "${it.group}:${it.name}" to it.version }

// checkReleaseWording: a release refuses while any line a person reads still waits for its approved words. The release
// tasks of Android, the desktop and the command-line tool depend on it; see gradle/release-wording.gradle.kts.
apply(from = "gradle/release-wording.gradle.kts")

// The Bouncy Castle pin: every module's compile and test tasks fail unless each bcprov jar on its runtime class paths
// has the pinned SHA-256; see gradle/bcprov-pin.gradle.kts.
subprojects {
    apply(from = rootProject.file("gradle/bcprov-pin.gradle.kts"))
}

// Every test task's JVM takes its temporary directory (java.io.tmpdir) inside its module's build folder:
// build/tmp/test-jvm/<task>. This covers every Test task of every module: Kotlin's jvmTest, the Android unit tests
// (Robolectric runs inside that same JVM), the desktop, the server, the tools and the hostile harness. What a test
// JVM leaves there, such as the native library lazysodium unpacks into a new folder on every start and never
// removes, then never reaches the machine's shared temporary directory and goes away with the build. The folder is
// emptied when the task starts and removed when the task passes (one passing run of the server's tests leaves well
// over a gigabyte there); after a failed run the files stay until the next run, for whoever is looking into the
// failure. The path is handed over by an argument provider that has no properties, not as a
// system property: it is then no input of the task, so the build cache key holds no absolute path and a cached
// result still serves a copy of the tree at another place. The provider and the action hold only the folder's
// provider, never the project, as the configuration cache asks. A child JVM that a test starts itself takes this
// directory only when the test passes it on (-Djava.io.tmpdir), as the server's backup tests do.
subprojects {
    tasks.withType<Test>().configureEach {
        val dir = project.layout.buildDirectory.dir("tmp/test-jvm/$name")
        jvmArgumentProviders.add(
            CommandLineArgumentProvider { listOf("-Djava.io.tmpdir=" + dir.get().asFile.absolutePath) },
        )
        doFirst {
            val folder = dir.get().asFile
            folder.deleteRecursively()
            folder.mkdirs()
        }
        doLast { dir.get().asFile.deleteRecursively() }
    }
}
