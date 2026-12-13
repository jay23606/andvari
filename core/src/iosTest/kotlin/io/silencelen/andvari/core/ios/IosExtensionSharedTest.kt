@file:OptIn(ExperimentalForeignApi::class)

package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.PreCutoverStore
import io.silencelen.andvari.core.app.PreCutoverStores
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.FillUnlockRig
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDefaults
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the Safari extension's native handler reads of the new app, and where the new app puts it: the server it uses, in
 * the group's defaults suite; whether andvari is the AutoFill provider, from the same suite; and the save queue's folder.
 */
class IosExtensionSharedTest {
    private val crypto = createCryptoProvider()

    private fun scratch(): String {
        val path = NSTemporaryDirectory() + "andvari-shared-" + NSUUID().UUIDString
        NSFileManager.defaultManager.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null)
        return path
    }

    private fun suiteName(): String = "io.silencelen.andvari.test.${NSUUID().UUIDString}"

    private fun dropSuite(suite: String) = NSUserDefaults(suiteName = suite).removePersistentDomainForName(suite)

    /** A layout with a group folder and the group's defaults suite [suite]. */
    private fun grouped(root: String, suite: String): IosAppLayout =
        IosAppLayout.under("$root/app", "$root/group", "io.silencelen.andvari.test.${NSUUID().UUIDString}", suite)

    /** A layout whose App Group is not provisioned: no group folder and no suite. */
    private fun ungrouped(root: String): IosAppLayout =
        IosAppLayout.under("$root/app", null, "io.silencelen.andvari.test.${NSUUID().UUIDString}")

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private class NoOldStores : PreCutoverStores {
        override fun wipe(store: PreCutoverStore): Boolean = true
    }

    @Test
    fun theAppPublishesTheServerItSignsInToAndClearsItOnceTheServerIsForgotten() = runBlocking<Unit> {
        val suite = suiteName()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val root = scratch()
            val layout = grouped(root, suite)
            val rig = FillUnlockRig(crypto)
            GroupServerShare.follow(rig.app, GroupServerShare(layout.groupSuite), scope)
            assertNull(IosExtensionFill.serverIn(layout), "the first screen names no server")

            rig.signUp()
            val published = assertNotNull(IosExtensionFill.serverIn(layout), "signed in: the server is published")
            assertEquals(OriginCanon.originKey(rig.instance.origin), OriginCanon.originKey(published))
            assertEquals(assertNotNull(rig.app.snapshot.instance).label.origin, published, "the session's server, as the card spells it")

            val a = rig.app
            val check = assertNotNull(a.signOutCheck())
            assertEquals(PlainResult.DONE, if (check.needsConfirmation) a.signOutConfirmed(check) else a.signOut())
            assertEquals(AppPhase.ENTRY, a.snapshot.phase)
            // Signed out, the server stays published while the screen on show still belongs to it, as the earlier app
            // kept its server across a sign-out.
            assertEquals(a.snapshot.instance?.label?.origin, IosExtensionFill.serverIn(layout))

            val card = a.snapshot.instance ?: run {
                a.entry.openSignIn(a.at())
                a.entry.openPasswordSignIn(a.at())
                assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), rig.instance.origin))
                (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
                assertNotNull(a.snapshot.instance, "a card to forget")
            }
            assertNotNull(IosExtensionFill.serverIn(layout), "the server's card is on show")
            assertEquals(PlainResult.DONE, a.instance.forgetServer(card))
            assertNull(IosExtensionFill.serverIn(layout), "a forgotten server is no longer published")
        } finally {
            scope.cancel()
            dropSuite(suite)
        }
    }

    @Test
    fun theSeamAsTheAppBuildsItClearsAServerLeftInTheSuiteAtTheFirstScreen() {
        val suite = suiteName()
        try {
            val root = scratch()
            val layout = grouped(root, suite)
            // Not a first start: the Keychain is not asked to delete anything. A first start lists the Face ID keys of
            // the app's access group, which a test binary is not entitled to, and nothing is built then.
            IosFiles.touch(layout.installMarker)
            GroupServerShare(suite).publish("https://left.example")
            assertEquals("https://left.example", IosExtensionFill.serverIn(layout), "the server left in the suite reads back")
            val seam = assertNotNull(
                IosAppSeam.build(layout, keyWrap = { null }, oldStores = NoOldStores(), bakedSpec = null, protectedDataAvailable = { true }, deviceName = "iPhone", shareContext = Dispatchers.Unconfined, ownKeychainGroup = { PlantedKeychain.OWN_GROUP }),
                "a settled start builds the seam",
            )
            try {
                assertEquals(AppPhase.ENTRY, seam.api.snapshots.value.phase, "no kept session: the first screen")
                assertNull(IosExtensionFill.serverIn(layout), "no session and no server on show: nothing is published")
            } finally {
                seam.api.close()
            }
        } finally {
            dropSuite(suite)
        }
    }

    @Test
    fun theHandlersServerIsNullWithNoGroupWithNothingPublishedAndAfterAClear() {
        val suite = suiteName()
        try {
            val root = scratch()
            val layout = grouped(root, suite)
            assertNull(IosExtensionFill.serverIn(layout), "nothing published")
            val share = GroupServerShare(suite)
            share.publish("https://home.example")
            assertEquals("https://home.example", IosExtensionFill.serverIn(layout))
            // The same suite and key, through a fresh instance, as another process reads them.
            assertEquals("https://home.example", NSUserDefaults(suiteName = suite).stringForKey(IosAppLayout.SERVER_KEY))
            share.publish(null)
            assertNull(IosExtensionFill.serverIn(layout), "cleared")
            assertNull(NSUserDefaults(suiteName = suite).stringForKey(IosAppLayout.SERVER_KEY))

            share.publish("https://home.example")
            assertNull(IosExtensionFill.serverIn(ungrouped(root)), "no group: no server, whatever a suite holds")
            // A share with no suite writes nothing anywhere, and never into the process's own defaults.
            GroupServerShare(null).publish("https://other.example")
            assertNull(NSUserDefaults.standardUserDefaults.stringForKey(IosAppLayout.SERVER_KEY))
        } finally {
            dropSuite(suite)
        }
    }

    @Test
    fun theProviderFlagIsReadFromTheGroupsSuiteAndIsFalseWithNoGroup() {
        val suite = suiteName()
        try {
            val root = scratch()
            val layout = grouped(root, suite)
            // The key the app's Swift writes the flag under.
            assertEquals("autofillProviderEnabled", IosAppLayout.PROVIDER_FLAG_KEY)
            assertFalse(IosExtensionFill.providerFlagIn(layout), "never written")
            NSUserDefaults(suiteName = suite).setBool(true, forKey = IosAppLayout.PROVIDER_FLAG_KEY)
            assertTrue(IosExtensionFill.providerFlagIn(layout))
            assertFalse(IosExtensionFill.providerFlagIn(ungrouped(root)), "no group")
            NSUserDefaults(suiteName = suite).setBool(false, forKey = IosAppLayout.PROVIDER_FLAG_KEY)
            assertFalse(IosExtensionFill.providerFlagIn(layout))
        } finally {
            dropSuite(suite)
        }
    }

    @Test
    fun theShippingSuiteIsTheNewAppsGroupAndOnlyWithAGroup() {
        assertEquals("group.com.andvaripass.app", IosHostChoices.APP_GROUP)
        val shipping = runCatching { IosAppLayout.shipping() }.getOrNull() ?: return
        if (shipping.groupDir == null) assertNull(shipping.groupSuite) else assertEquals(IosHostChoices.APP_GROUP, shipping.groupSuite)
        assertNotEquals<String?>(IOS_APP_GROUP, shipping.groupSuite)
    }

    @Test
    fun theHandlersSavesFolderIsTheOneTheAppsQueueReadsAndNullWithNoGroup() {
        val root = scratch()
        val layout = grouped(root, suiteName())
        val folder = assertNotNull(IosExtensionFill.savesFolderIn(layout))
        assertEquals(layout.saveQueueDir, folder)
        assertEquals("$root/group/saves", folder)
        assertNull(IosExtensionFill.savesFolderIn(ungrouped(root)), "no group: no folder")
    }

    @Test
    fun noneOfTheHandlersWaysThrowsOnALayoutThatCannotBeMade() {
        val broken: () -> IosAppLayout = { error("no layout") }
        assertNull(IosExtensionFill.serverOver(broken))
        assertFalse(IosExtensionFill.providerFlagOver(broken))
        assertNull(IosExtensionFill.savesFolderOver(broken))
        // The test host: whatever the system answers for the group, the shipping ways answer and never throw.
        IosExtensionFill.appServer()
        IosExtensionFill.providerEnabled()
        val group = runCatching { IosAppLayout.shipping().groupDir }.getOrNull()
        if (group == null) assertNull(IosExtensionFill.savesFolder(), "no group folder: no saves folder")
        // A share whose writes fail never throws into the app.
        val writes = intArrayOf(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            GroupServerShare.follow(FillUnlockRig(crypto).app, { writes[0]++; error("cannot write") }, scope)
            assertEquals(1, writes[0], "the first screen's answer was written, and its fault stayed in the share")
        } finally {
            scope.cancel()
        }
    }
}
