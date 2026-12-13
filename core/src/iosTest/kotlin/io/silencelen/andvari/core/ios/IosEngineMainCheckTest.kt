@file:OptIn(ExperimentalForeignApi::class)

package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.PreCutoverStore
import io.silencelen.andvari.core.app.PreCutoverStores
import io.silencelen.andvari.core.app.engine.EngineAppApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSThread
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The iPhone hands the engine its main check: true on the main thread only (the one `Dispatchers.Main.immediate` runs
 * on), and in the apps' mode, so a change of what the screens show that starts on another thread is made again on the
 * main thread, never thrown.
 * WRITTEN ON LINUX, NEVER RUN: the first Mac run of `:core:iosSimulatorArm64Test` is the first time any of this runs.
 */
class IosEngineMainCheckTest {
    private class NoOldStores : PreCutoverStores {
        override fun wipe(store: PreCutoverStore): Boolean = true
    }

    @Test
    fun theCheckIsTrueOnTheMainThreadOnly() {
        assertTrue(NSThread.isMainThread, "the test runs on the main thread")
        assertTrue(IosAppSeam.mainCheck(), "on the main thread")
        val (workerOnMain, checkOnWorker) = runBlocking {
            withContext(Dispatchers.Default) { NSThread.isMainThread to IosAppSeam.mainCheck() }
        }
        assertFalse(workerOnMain, "the worker really runs off the main thread")
        assertFalse(checkOnWorker, "off the main thread")
    }

    @Test
    fun theEngineTheSeamBuildsHoldsTheCheckInTheAppsMode() {
        val root = NSTemporaryDirectory() + "andvari-main-check-" + NSUUID().UUIDString
        NSFileManager.defaultManager.createDirectoryAtPath(root, withIntermediateDirectories = true, attributes = null, error = null)
        try {
            val layout = IosAppLayout.under(root, null, "io.silencelen.andvari.test.${NSUUID().UUIDString}")
            IosFiles.touch(layout.installMarker) // not a first start: the Keychain is not asked to delete anything
            val seam = assertNotNull(IosAppSeam.build(layout, keyWrap = { null }, oldStores = NoOldStores(), bakedSpec = null, protectedDataAvailable = { true }, deviceName = "iPhone", ownKeychainGroup = { PlantedKeychain.OWN_GROUP }))
            try {
                val engine = (seam.api as EngineAppApi).engine
                assertSame(IosAppSeam.mainCheck, engine.mainCheck, "the engine is built with the main thread's check")
                assertFalse(engine.offMainFails, "in the apps' mode: posted again and logged, never thrown")
            } finally {
                seam.api.close()
            }
        } finally {
            NSFileManager.defaultManager.removeItemAtPath(root, error = null)
        }
    }
}
