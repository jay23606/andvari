@file:OptIn(ExperimentalForeignApi::class)

package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.ExtensionAvailability
import io.silencelen.andvari.core.app.ExtensionFill
import io.silencelen.andvari.core.app.ExtensionGate
import io.silencelen.andvari.core.app.ExtensionUnlock
import io.silencelen.andvari.core.app.FillSite
import io.silencelen.andvari.core.app.FillUnlockRecord
import io.silencelen.andvari.core.app.SaveKeyPublication
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.ContentFillSnapshot
import io.silencelen.andvari.core.app.content.FillSnapshotItem
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.onboard.VaultKeySeal
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.PlatformKeyWrap
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.client.session.quickUnlockAad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The entry an iPhone extension fills by ([IosExtensionFill]): built through its internal constructor over the files of a
 * scratch folder laid out as the App Group's, and a key wrap that records its calls. WRITTEN ON LINUX, NEVER RUN: the
 * first Mac run of `:core:iosSimulatorArm64Test` is the first time any of this runs.
 */
class IosExtensionFillTest {
    private val crypto = createCryptoProvider()
    private val origin = "https://vault.example.com"
    private val userId = "0b0b0b0b-0000-4000-8000-000000000001"
    private val loginId = "11111111-1111-4111-8111-111111111111"
    private val cardId = "22222222-2222-4222-8222-222222222222"
    private val vaultId = "33333333-3333-4333-8333-333333333333"
    private val slot = "andvari.ovh." + "0123456789abcdef".repeat(2) + ".qk"
    private val uvk = ByteArray(32) { (it * 7 + 3).toByte() }

    private fun scratch(): String {
        val path = NSTemporaryDirectory() + "andvari-extension-" + NSUUID().UUIDString
        NSFileManager.defaultManager.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null)
        return path
    }

    private fun names(dir: String): Set<String> = IosFiles.list(dir).orEmpty().toSet()

    /** The group folder's three stores over [layout], and the entry over them with [wrap]. */
    private inner class Bed(val layout: IosAppLayout, val wrap: PlatformKeyWrap, val clocks: TestClocks = TestClocks()) {
        val group: String = assertNotNull(layout.groupDir)
        val record = FileFillUnlock(assertNotNull(layout.fillUnlockPath), FileClasses.OPEN_OR_NEW)
        val fill = FileFillSnapshots(assertNotNull(layout.fillSnapshotPath), FileClasses.OPEN_OR_NEW)
        val saves = FileSaveQueue(assertNotNull(layout.saveQueueDir))

        fun entry(): IosExtensionFill = IosExtensionFill(ExtensionFill(crypto, record, fill, saves, wrap, clocks))

        fun record(sealed: ByteArray, at: String = origin) = FillUnlockRecord(
            FillUnlockRecord.VERSION, FillUnlockRecord.KIND, at, userId, "alice@example.com", slot, Bytes.toB64(sealed),
            clocks.wall, clocks.mono, clocks.wall - clocks.mono, clocks.boot, clocks.wall, true, clocks.wall,
        )

        fun snapshot(): ByteArray {
            val items = listOf(
                FillSnapshotItem(loginId, vaultId, 1, 1, ItemDoc("login", "Bank", login = LoginData("ana", "pw-bank", listOf("https://bank.test"), "JBSWY3DPEHPK3PXP"))),
                FillSnapshotItem(cardId, vaultId, 1, 1, ItemDoc("card", "Visa", card = CardData("Ana", "4242424242424242", "07", "31", "123"))),
            )
            return VaultKeySeal.seal(crypto, uvk, userId, ContentFillSnapshot.PURPOSE, ContentFillSnapshot(origin = origin, userId = userId, items = items, writtenAtMs = 1).encode())
        }
    }

    private fun bed(wrap: PlatformKeyWrap = TestKeyWrap()): Bed {
        val root = scratch()
        return Bed(IosAppLayout.under("$root/app", "$root/group", "io.silencelen.andvari.test.${NSUUID().UUIDString}"), wrap)
    }

    /** Sealed bytes of [uvk] under [wrap]'s key for [slot], bound to [at] and the account. */
    private suspend fun sealUnder(wrap: PlatformKeyWrap, at: String = origin): ByteArray {
        val prepared = assertIs<KeyWrapPrepare.Prepared>(wrap.prepare(slot, assertNotNull(quickUnlockAad(at, userId))))
        return assertNotNull(prepared.sealer.seal(uvk))
    }

    private fun IosExtensionFill.fillsNothing(why: String) {
        assertEquals(emptyList(), logins(listOf(FillSite.domain("bank.test"))), why)
        assertFalse(matches(loginId, listOf(FillSite.domain("bank.test"))), why)
        assertNull(credential(loginId), why)
        assertEquals(emptyList(), cards(), why)
        assertNull(cardField(cardId, "number"), why)
        assertNull(oneTimeCode(loginId), why)
    }

    private fun IosExtensionFill.fillsTheBed(why: String) {
        assertEquals(listOf("Bank"), logins(listOf(FillSite.domain("bank.test"))).map { it.name }, why)
        assertTrue(matches(loginId, listOf(FillSite.domain("bank.test"))), why)
        assertEquals("ana", credential(loginId)?.username, why)
        assertEquals(listOf("Visa"), cards().map { it.name }, why)
        assertEquals("4242424242424242", cardField(cardId, "number"), why)
        assertNotNull(oneTimeCode(loginId), why)
    }

    @Test
    fun withNothingHandedOverTheEntrySendsThePersonToTheAppAndNeverPrompts() = runBlocking<Unit> {
        val wrap = TestKeyWrap()
        val b = bed(wrap)
        val entry = b.entry()
        assertEquals(ExtensionGate.NOTHING_TO_FILL, assertIs<ExtensionAvailability.Refused>(entry.availability()).gate)
        assertEquals(ExtensionGate.NOTHING_TO_FILL, assertIs<ExtensionUnlock.Refused>(entry.unlock()).gate)
        assertEquals(0, wrap.prompts, "the wrap is never asked")
        assertTrue(wrap.released.isEmpty())
        entry.fillsNothing("no record")
        entry.close()
    }

    @Test
    fun aPlantedRecordFillsNothingAndLeavesEveryFileAndKeyAsItWas() = runBlocking<Unit> {
        // Bytes that are no record at all.
        val wrap = TestKeyWrap()
        val b = bed(wrap)
        val planted = "not a record".encodeToByteArray()
        val snapshot = b.snapshot()
        assertTrue(b.record.write(planted))
        assertTrue(b.fill.write(snapshot))
        val entry = b.entry()
        assertEquals(ExtensionGate.NOTHING_TO_FILL, assertIs<ExtensionAvailability.Refused>(entry.availability()).gate)
        assertEquals(ExtensionGate.NOTHING_TO_FILL, assertIs<ExtensionUnlock.Refused>(entry.unlock()).gate)
        entry.fillsNothing("bytes that are no record")
        assertContentEquals(planted, b.record.read(), "the record file holds the same bytes")
        assertContentEquals(snapshot, b.fill.read(), "the fill snapshot is untouched")
        assertEquals(0, wrap.prompts)
        assertTrue(wrap.keys.isEmpty(), "no key made")
        assertTrue(wrap.destroyed.isEmpty(), "no key destroyed")
        entry.close()

        // A record bound to another origin, sealed under the shared key: the key opens, the snapshot does not.
        val other = TestKeyWrap()
        val o = bed(other)
        val sealed = sealUnder(other, "https://other.example.com")
        val made = other.prepared
        val keys = other.keys.keys.toSet()
        val bytes = o.record(sealed, "https://other.example.com").encode()
        assertTrue(o.record.write(bytes))
        assertTrue(o.fill.write(snapshot))
        val second = o.entry()
        assertEquals(ExtensionUnlock.FillCopyUnreadable, second.unlock())
        second.fillsNothing("a record of another origin")
        assertContentEquals(bytes, o.record.read(), "the record file holds the same bytes")
        assertContentEquals(snapshot, o.fill.read(), "the fill snapshot is untouched")
        assertEquals(made, other.prepared, "no key made")
        assertEquals(keys, other.keys.keys.toSet())
        assertTrue(other.destroyed.isEmpty(), "no key destroyed")
        second.close()
    }

    @Test
    fun aSaveGoesIntoTheSavesFolderAloneAndNeedsNoUnlock() = runBlocking<Unit> {
        val wrap = TestKeyWrap()
        val b = bed(wrap)
        val pair = crypto.boxKeypairFromSeed(ByteArray(32) { 9 })
        b.saves.publish(Json.encodeToString(SaveKeyPublication.serializer(), SaveKeyPublication(origin = origin, userId = userId, identityPub = Bytes.toB64(pair.publicKey))).encodeToByteArray())
        val record = b.record(sealUnder(wrap)).encode()
        val snapshot = b.snapshot()
        assertTrue(b.record.write(record))
        assertTrue(b.fill.write(snapshot))
        val prompts = wrap.prompts
        val groupBefore = names(b.group)
        val savesBefore = names(assertNotNull(b.layout.saveQueueDir))

        val entry = b.entry()
        assertEquals(SaveQueued.QUEUED, entry.queueSave(FillSite.url("https://bank.test"), null, "ana", "pw-new"))
        assertEquals(prompts, wrap.prompts, "no prompt: nothing was unlocked")
        assertEquals(groupBefore, names(b.group), "nothing new beside the saves folder")
        val added = names(assertNotNull(b.layout.saveQueueDir)) - savesBefore
        assertEquals(1, added.size, "one entry in the saves folder")
        assertEquals(1, b.saves.entries().size)
        assertContentEquals(record, b.record.read(), "the record is untouched")
        assertContentEquals(snapshot, b.fill.read(), "the fill snapshot is untouched")
        entry.fillsNothing("still locked")
        entry.close()
    }

    @Test
    fun afterACloseEveryReadAnswersAsBeforeAnUnlockAndASecondCloseDoesNothing() = runBlocking<Unit> {
        val wrap = TestKeyWrap()
        val b = bed(wrap)
        assertTrue(b.record.write(b.record(sealUnder(wrap)).encode()))
        assertTrue(b.fill.write(b.snapshot()))
        val entry = b.entry()
        entry.fillsNothing("before the unlock")
        assertIs<ExtensionAvailability.Ready>(entry.availability())
        assertEquals(ExtensionUnlock.Unlocked, entry.unlock())
        entry.fillsTheBed("unlocked")
        entry.close()
        entry.fillsNothing("after a close")
        entry.close()
        entry.fillsNothing("after a second close")
        assertTrue(wrap.destroyed.isEmpty())
    }

    @Test
    fun overALayoutWithNoGroupFolderThereIsNoEntryAndNothingThrows() {
        val root = scratch()
        assertNull(IosExtensionFill.over(IosAppLayout.under("$root/app", null, "io.silencelen.andvari.test.${NSUUID().UUIDString}")))
        assertEquals(emptySet(), names(root), "nothing written")
        // The test host: whatever the system answers for the group, building the shipping entry never throws.
        val entry = IosExtensionFill.shipping()
        val group = runCatching { IosAppLayout.shipping().groupDir }.getOrNull()
        if (group == null) assertNull(entry, "no group folder: no entry") else entry?.close()
    }

    @Test
    fun withoutTheGroupsMarkerTheExtensionsWrapNeitherOpensNorMakesAKey() = runBlocking<Unit> {
        val root = scratch()
        val layout = IosAppLayout.under("$root/app", "$root/group", "io.silencelen.andvari.test.${NSUUID().UUIDString}")
        val enclave = StandInEnclave(crypto)
        val wrap = IosAppSeam.extensionFaceIdKeyWrap(layout, crypto, ::standInWords, enclave)
        val b = Bed(layout, wrap)
        // The app's own marker alone (in the app's container, which an extension cannot see) opens nothing here.
        assertTrue(IosFiles.touch(layout.earlierKeysMarker))
        assertTrue(b.record.write(b.record(ByteArray(64) { 1 }).encode()))
        assertTrue(b.fill.write(b.snapshot()))
        val entry = b.entry()
        assertEquals(ExtensionGate.NO_BIOMETRIC, assertIs<ExtensionAvailability.Refused>(entry.availability()).gate)
        assertEquals(ExtensionGate.NO_BIOMETRIC, assertIs<ExtensionUnlock.Refused>(entry.unlock()).gate)
        assertIs<KeyWrapPrepare.Failed>(wrap.prepare(slot, assertNotNull(quickUnlockAad(origin, userId))), "no key made")
        assertEquals(0, enclave.prompts, "the enclave is never asked")
        assertEquals(0, enclave.keyCount)
        assertTrue(enclave.deleted.isEmpty())
        entry.fillsNothing("no group marker")

        // Beside it, in the same bed: once the group's marker stands, the same entry reaches the key and fills.
        assertTrue(IosFiles.touch(assertNotNull(layout.groupEarlierKeysMarker)))
        assertTrue(b.record.write(b.record(sealUnder(wrap)).encode()))
        val prompts = enclave.prompts
        assertEquals(ExtensionUnlock.Unlocked, entry.unlock())
        assertEquals(prompts + 1, enclave.prompts, "one prompt")
        entry.fillsTheBed("the group's marker stands")
        entry.close()
        assertTrue(enclave.deleted.isEmpty(), "nothing destroyed")
    }
}
