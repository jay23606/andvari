@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.PreCutoverStore
import io.silencelen.andvari.core.app.PreCutoverStores
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.KEPT_KIT_KEY_PREFIX
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.stringWithContentsOfFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The kept kit's record and backups on the iPhone, through the app's real start (not a test that sets the mark itself):
 * the device state's folder is marked out of backups at every start and the mark reads back; where the mark cannot be
 * proven, the record is kept in memory only and never reaches the file. The Keychain needs an app bundle, so every start
 * here is a later one (the install marker is there first) and no first-start clean-up asks the Keychain anything.
 * WRITTEN ON LINUX, NEVER RUN: the first Mac run of `:core:iosSimulatorArm64Test` is the first time any of this runs.
 */
class IosKeptKitOutOfBackupsTest {
    private val kitKey = KEPT_KIT_KEY_PREFIX + "origin|user"
    private val record = "r1|piece|1|sealed"

    private fun scratch(): String {
        val path = NSTemporaryDirectory() + "andvari-kept-kit-" + NSUUID().UUIDString
        NSFileManager.defaultManager.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null)
        return path
    }

    private fun drop(path: String) {
        NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }

    private fun read(path: String): String? = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)

    /** Whether the mark on [path] reads back as excluded from backup. */
    private fun excluded(path: String): Boolean {
        val values = NSURL.fileURLWithPath(path).resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), error = null)
        val excluded = values?.get(NSURLIsExcludedFromBackupKey)
        return excluded == true || (excluded as? NSNumber)?.boolValue == true
    }

    private class NoOldStores : PreCutoverStores {
        override fun wipe(store: PreCutoverStore): Boolean = true
    }

    private fun laidOut(root: String): IosAppLayout {
        val layout = IosAppLayout.under(root, null, "io.silencelen.andvari.test.${NSUUID().UUIDString}")
        IosFiles.touch(layout.installMarker) // not a first start: the Keychain is not asked to delete anything
        return layout
    }

    @Test
    fun theRealStartMarksTheDeviceStateFolderAndTheRecordFileSParentOutOfBackups() {
        val root = scratch()
        try {
            val layout = laidOut(root)
            val seam = assertNotNull(IosAppSeam.build(layout, keyWrap = { null }, oldStores = NoOldStores(), bakedSpec = null, protectedDataAvailable = { true }, deviceName = "iPhone", ownKeychainGroup = { PlantedKeychain.OWN_GROUP }))
            val file = "${layout.deviceStateDir}/device-state.json"
            try {
                (seam.api as EngineAppApi).engine.state.set(kitKey, record)
            } finally {
                seam.api.close()
            }
            assertTrue(excluded(layout.deviceStateDir), "the device state's folder reads back as out of backups")
            assertTrue(excluded(file.substringBeforeLast('/')), "the record file's folder reads back as out of backups")
            assertTrue(IosFiles.exists(file), "the device state is a file")
            assertTrue(read(file)?.contains(kitKey) == true, "the record is kept in the file of the marked folder")
        } finally {
            drop(root)
        }
    }

    @Test
    fun aStartMarksAFolderThatLostItsMark() {
        val root = scratch()
        try {
            val layout = laidOut(root)
            assertNotNull(IosAppSeam.build(layout, keyWrap = { null }, oldStores = NoOldStores(), bakedSpec = null, protectedDataAvailable = { true }, deviceName = "iPhone", ownKeychainGroup = { PlantedKeychain.OWN_GROUP })).api.close()
            NSURL.fileURLWithPath(layout.root).setResourceValue(false, forKey = NSURLIsExcludedFromBackupKey, error = null)
            assertFalse(excluded(layout.root), "the mark is cleared, as a restore or a move can leave it")
            assertNotNull(IosAppSeam.build(layout, keyWrap = { null }, oldStores = NoOldStores(), bakedSpec = null, protectedDataAvailable = { true }, deviceName = "iPhone", ownKeychainGroup = { PlantedKeychain.OWN_GROUP })).api.close()
            assertTrue(excluded(layout.root), "the next start marks the folder again")
        } finally {
            drop(root)
        }
    }

    @Test
    fun aFolderThatCannotBeProvenOutOfBackupsKeepsTheRecordInMemoryOnly() {
        val root = scratch()
        try {
            val layout = laidOut(root)
            val seam = assertNotNull(
                IosAppSeam.build(
                    layout = layout,
                    keyWrap = { null },
                    oldStores = NoOldStores(),
                    bakedSpec = null,
                    protectedDataAvailable = { true },
                    deviceName = "iPhone",
                    rootOutOfBackups = { false },
                    ownKeychainGroup = { PlantedKeychain.OWN_GROUP },
                ),
            )
            val file = "${layout.deviceStateDir}/device-state.json"
            try {
                val state = (seam.api as EngineAppApi).engine.state
                state.set(kitKey, record)
                assertEquals(record, state.get(kitKey), "the record is kept while the app lives")
                assertFalse(read(file)?.contains(kitKey) == true, "the record never reaches the file")
                state.set("ovh.test|origin", "kept-1")
                assertTrue(read(file)?.contains("ovh.test|origin") == true, "every other key still goes to the file")
            } finally {
                seam.api.close()
            }
        } finally {
            drop(root)
        }
    }
}
