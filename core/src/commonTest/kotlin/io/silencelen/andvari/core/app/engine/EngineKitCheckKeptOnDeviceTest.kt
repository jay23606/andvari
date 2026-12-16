package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitAside
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The check of a kit made in Settings, kept on the device while it waits: sealed under the account's key, bound to the
 * server, the account, the kit and the time it was made; back at the same check after a close and a start; set aside
 * from Settings; and wiped on every road that ends it, the end of its day included, locked or not.
 */
class EngineKitCheckKeptOnDeviceTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** One device: what it keeps between runs of the app. */
    private class Device {
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
    }

    private fun app(server: FakeInstance, device: Device): EngineAppApi = EngineAppApi(
        AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.origin to server)), device.state, device.secure, crypto, { server.now },
            baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
    ).also { it.start() }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun signUp(server: FakeInstance, device: Device, email: String = "alice@example.com"): EngineAppApi {
        val a = app(server, device)
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        return a
    }

    private fun settingsKit(a: EngineAppApi): KitScreen = assertNotNull(a.snapshot.account?.kit, "a kit on show in Settings")

    /** A new kit made in Settings, revealed: its groups. */
    private suspend fun makeSettingsKit(a: EngineAppApi): List<String> {
        assertEquals(RecoveryChangeResult.DONE, a.recovery.makeKit(strong))
        val kit = settingsKit(a)
        assertEquals(KitStep.REVEAL, kit.step)
        return assertNotNull(a.kit.kitDocument(kit)).groups
    }

    private fun wrongFor(screen: KitScreen, groups: List<String>): List<String> = screen.groupsToType.map { groups[it % groups.size] }

    private fun key(a: EngineAppApi): String {
        val s = assertNotNull(a.keeper.session)
        return EngineKit.heldKey(s.origin, s.userId)
    }

    /** Every record of a waiting check the device keeps. */
    private fun records(device: Device): List<String> = device.state.keys().filter { it.startsWith(EngineKit.HELD_KEY) }

    /** A Settings kit at its check with one wrong entry: (its groups, the groups asked). */
    private suspend fun atTheCheck(a: EngineAppApi): Pair<List<String>, List<Int>> {
        val groups = makeSettingsKit(a)
        a.kit.proceedToConfirm(settingsKit(a))
        val s = settingsKit(a)
        assertEquals(KitConfirmResult.MISMATCH, a.kit.confirmKit(s, wrongFor(s, groups)))
        return groups to settingsKit(a).groupsToType
    }

    @Test fun theCheckComesBackAfterTheAppIsClosedAndStartedAgainWithItsWrongEntriesCounted() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val (groups, asked) = atTheCheck(a)
        val k = key(a)
        a.close()
        assertNotNull(device.state.get(k), "the waiting check is kept on the device")
        val b = app(server, device)
        assertEquals(AppPhase.LOCKED, b.snapshot.phase)
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        val back = b.at<EntryScreen.Kit>().kit
        assertEquals(KitStep.CONFIRM, back.step)
        assertEquals(KitReason.MADE_IN_SETTINGS, back.reason)
        assertEquals(asked, back.groupsToType)
        assertEquals(1, back.failedTries)
        assertEquals(CopyKey.KIT_CHECK_RESUMED, back.resumedLine)
        assertNull(b.kit.kitDocument(back), "the check never reveals the kit")
        assertEquals(KitConfirmResult.DONE, b.kit.confirmKit(back, asked.map { groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, b.snapshot.phase)
        assertTrue(b.keeper.session!!.recoveryConfirmed)
        assertEquals(emptyList(), records(device), "a confirmed kit leaves nothing on the device")
    }

    @Test fun whatIsKeptHoldsNoGroupNoKitTextAndOpensOnlyForItsOwnServerAccountKitAndTime() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val (groups, _) = atTheCheck(a)
        val record = assertNotNull(device.state.get(key(a)))
        val parts = record.split('|')
        assertEquals(4, parts.size, "version, piece, time made, sealed")
        val sealed = Bytes.fromB64(parts[3])
        for (g in groups) {
            assertFalse(record.contains(g), "a group of the kit in the record")
            assertFalse(contains(sealed, g.encodeToByteArray()), "a group of the kit in the sealed bytes")
        }
        assertFalse(record.contains("andvari-kit:"), "the kit's QR text in the record")
        assertFalse(record.contains("alice"), "the address in the record")
        assertEquals(1, records(device).size)
    }

    @Test fun aTimeMadeMovedLaterCannotStretchTheDayTheCheckIsGoneAndTheUnlockMakesAFreshKit() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val (groups, _) = atTheCheck(a)
        val k = key(a)
        a.lock()
        val parts = assertNotNull(device.state.get(k)).split('|')
        // A day and a half later, with the stored time moved on by a day.
        server.now += EngineKit.HELD_CHECK_MS / 2
        device.state.set(k, listOf(parts[0], parts[1], (parts[2].toLong() + EngineKit.HELD_CHECK_MS).toString(), parts[3]).joinToString("|"))
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val kit = a.at<EntryScreen.Kit>().kit
        assertEquals(KitReason.NEVER_SAVED, kit.reason)
        assertEquals(KitStep.REVEAL, kit.step)
        assertNull(kit.resumedLine)
        assertNotEquals(groups, assertNotNull(a.kit.kitDocument(kit)).groups)
        assertEquals(emptyList(), records(device))
    }

    @Test fun aRecordOfAnotherAccountNeverOpensHereAndIsRemoved() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val alice = Device()
        val a = signUp(server, alice)
        atTheCheck(a)
        val record = assertNotNull(alice.state.get(key(a)))
        val bob = Device()
        val b = signUp(server, bob, "bob@example.com")
        bob.state.set(key(b), record)
        assertEquals(KitConfirmResult.STALE, b.kit.resumeHeldKit())
        assertNull(b.snapshot.account?.kit)
        assertFalse(assertNotNull(b.snapshot.account).heldKitWaiting)
        assertEquals(emptyList(), records(bob))
    }

    @Test fun anAccountSwitchDropsTheWaitingCheck() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        atTheCheck(a)
        a.lock()
        assertEquals(1, records(device).size)
        if (a.signOut() != PlainResult.DONE) a.signOutCheck()?.let { a.signOutConfirmed(it) }
        assertEquals(emptyList(), records(device), "the sign-out before another account removes it")
        assertNull(a.kitFlow.heldSealed)
    }

    @Test fun setAsideAtTheCheckHoldsItSaysSoAndComesBackFromSettings() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val (groups, asked) = atTheCheck(a)
        assertFalse(assertNotNull(a.snapshot.account).heldKitWaiting)
        assertEquals(KitAside.CHECK_HELD, a.kit.setKitAside(settingsKit(a)))
        assertNull(a.snapshot.account?.kit, "the check is off the screen")
        assertTrue(assertNotNull(a.snapshot.account).heldKitWaiting)
        assertFalse(a.kitFlow.holdsKitInTheClear)
        assertEquals(1, records(device).size)
        assertEquals(KitConfirmResult.DONE, a.kit.resumeHeldKit())
        val back = settingsKit(a)
        assertEquals(KitStep.CONFIRM, back.step)
        assertEquals(asked, back.groupsToType)
        assertEquals(1, back.failedTries)
        assertEquals(CopyKey.KIT_CHECK_RESUMED, back.resumedLine)
        assertNull(a.kit.kitDocument(back))
        assertFalse(assertNotNull(a.snapshot.account).heldKitWaiting)
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(back, asked.map { groups[it - 1] }))
        assertNull(a.snapshot.account?.kit)
        assertEquals(emptyList(), records(device))
    }

    @Test fun setAsideAtTheCheckThenALockComesBackAtTheNextUnlock() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val (groups, asked) = atTheCheck(a)
        assertEquals(KitAside.CHECK_HELD, a.kit.setKitAside(settingsKit(a)))
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val back = a.at<EntryScreen.Kit>().kit
        assertEquals(KitStep.CONFIRM, back.step)
        assertEquals(asked, back.groupsToType)
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(back, asked.map { groups[it - 1] }))
        assertEquals(emptyList(), records(device))
    }

    @Test fun setAsideAtTheRevealHoldsTheKitSealedOnTheDevicePastTheScreensIdleLimit() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val gate = CompletableDeferred<Unit>()
        a.kitFlow.wait = { gate.await() }
        val groups = makeSettingsKit(a)
        val reveal = settingsKit(a)
        val limit = assertNotNull(reveal.idleLockAfterMs)
        assertEquals(KitAside.REVEAL_HELD, a.kit.setKitAside(reveal))
        assertNull(a.snapshot.account?.kit, "the kit is off the screen")
        assertTrue(assertNotNull(a.snapshot.account).heldKitWaiting)
        assertTrue(assertNotNull(a.snapshot.account).heldKitAtReveal)
        assertFalse(a.kitFlow.holdsKitInTheClear, "nothing of the kit in memory in the clear")
        assertEquals(listOf(key(a)), records(device))
        // The screen's idle limit no longer ends it: only the day from its making does.
        server.now += limit + 1
        assertEquals(listOf(key(a)), records(device))
        assertTrue(assertNotNull(a.snapshot.account).heldKitWaiting)
        // Shown again in the same session, a kit held at its reveal passes the ask first and stays held until the yes.
        assertEquals(KitConfirmResult.STALE, a.kit.resumeHeldKit())
        assertEquals(io.silencelen.andvari.core.app.SecretUse.SHOW, assertIs<io.silencelen.andvari.core.app.AskState.Asking>(a.snapshot.ask).use)
        assertNull(a.snapshot.account?.kit, "no kit on show before the yes")
        a.answerAskWithPassword(strong.toCharArray())
        val back = settingsKit(a)
        assertEquals(KitStep.REVEAL, back.step)
        assertEquals(CopyKey.KIT_REVEAL_RESUMED, back.resumedLine)
        assertEquals(groups, assertNotNull(a.kit.kitDocument(back)).groups, "the same kit")
        assertFalse(assertNotNull(a.snapshot.account).heldKitWaiting)
        assertFalse(assertNotNull(a.snapshot.account).heldKitAtReveal)
    }

    @Test fun setAsideAtTheRevealThenBackFromSettingsTakesTheAskFirstAndARefusalShowsNothing() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val groups = makeSettingsKit(a)
        assertEquals(KitAside.REVEAL_HELD, a.kit.setKitAside(settingsKit(a)))
        var asked = 0
        a.kitFlow.askBeforeShowingHeldReveal = { asked++; false }
        assertEquals(KitConfirmResult.STALE, a.kit.resumeHeldKit())
        assertEquals(1, asked)
        assertNull(a.snapshot.account?.kit, "a refused ask shows nothing")
        assertFalse(a.kitFlow.holdsKitInTheClear)
        assertTrue(assertNotNull(a.snapshot.account).heldKitAtReveal, "and the kit stays held")
        assertEquals(listOf(key(a)), records(device))
        a.kitFlow.askBeforeShowingHeldReveal = { asked++; true }
        assertEquals(KitConfirmResult.DONE, a.kit.resumeHeldKit())
        assertEquals(2, asked)
        assertEquals(groups, assertNotNull(a.kit.kitDocument(settingsKit(a))).groups)
    }

    @Test fun aSettingsKitAtItsRevealComesBackAtTheUnlockAsTheSameKitWithNoAskBeyondTheUnlock() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val groups = makeSettingsKit(a)
        val first = assertNotNull(a.kit.kitDocument(settingsKit(a)))
        var asked = 0
        a.kitFlow.askBeforeShowingHeldReveal = { asked++; false }
        a.lock()
        assertFalse(a.kitFlow.holdsKitInTheClear)
        val sealed = assertNotNull(a.kitFlow.heldSealed)
        for (g in groups) assertFalse(contains(sealed, g.encodeToByteArray()), "a group of the kit in the held bytes")
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val back = a.at<EntryScreen.Kit>().kit
        assertEquals(0, asked, "the unlock itself is the yes")
        assertEquals(KitStep.REVEAL, back.step)
        assertEquals(KitReason.MADE_IN_SETTINGS, back.reason)
        assertEquals(CopyKey.KIT_REVEAL_RESUMED, back.resumedLine)
        val doc = assertNotNull(a.kit.kitDocument(back))
        assertEquals(groups, doc.groups)
        assertEquals(first.qrPayload, doc.qrPayload)
        assertEquals(first.accountId, doc.accountId)
        assertEquals(first.madeAtMs, doc.madeAtMs, "the time it was made, not the time it came back")
        a.kit.proceedToConfirm(back)
        val check = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(check, check.groupsToType.map { groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        assertTrue(a.keeper.session!!.recoveryConfirmed)
        assertEquals(emptyList(), records(device))
    }

    @Test fun aSettingsKitAtItsRevealComesBackAfterARestartWithinTheDay() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val groups = makeSettingsKit(a)
        a.close()
        assertEquals(1, records(device).size)
        server.now += EngineKit.HELD_CHECK_MS - 60_000L
        val b = app(server, device)
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        val back = b.at<EntryScreen.Kit>().kit
        assertEquals(KitStep.REVEAL, back.step)
        assertEquals(CopyKey.KIT_REVEAL_RESUMED, back.resumedLine)
        assertEquals(groups, assertNotNull(b.kit.kitDocument(back)).groups)
    }

    @Test fun aKitHeldAtItsRevealPastItsDayIsWipedAndTheAccountHasNoConfirmedKit() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val gate = CompletableDeferred<Unit>()
        a.kitFlow.wait = { gate.await() }
        val groups = makeSettingsKit(a)
        a.lock()
        assertEquals(1, records(device).size)
        server.now += EngineKit.HELD_CHECK_MS + 1
        gate.complete(Unit)
        assertEquals(emptyList(), records(device), "removed the moment its day is over, locked")
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertFalse(a.keeper.session!!.recoveryConfirmed, "no confirmed kit")
        val fresh = a.at<EntryScreen.Kit>().kit
        assertEquals(KitReason.NEVER_SAVED, fresh.reason)
        assertEquals(KitStep.REVEAL, fresh.step)
        assertNull(fresh.resumedLine)
        assertNotEquals(groups, assertNotNull(a.kit.kitDocument(fresh)).groups)
    }

    @Test fun aSignOutRemovesAKitHeldAtItsReveal() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        makeSettingsKit(a)
        assertEquals(KitAside.REVEAL_HELD, a.kit.setKitAside(settingsKit(a)))
        assertEquals(1, records(device).size)
        if (a.signOut() != PlainResult.DONE) a.signOutCheck()?.let { a.signOutConfirmed(it) }
        assertEquals(emptyList(), records(device))
        assertNull(a.kitFlow.heldSealed)
        assertFalse(a.kitFlow.holdsKitInTheClear)
    }

    @Test fun onceAtTheCheckTheRevealNeverComesBackOneRecordMovesOn() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val groups = makeSettingsKit(a)
        a.lock()
        val atReveal = assertNotNull(device.state.get(key(a)))
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        a.kit.proceedToConfirm(a.at<EntryScreen.Kit>().kit)
        val asked = a.at<EntryScreen.Kit>().kit.groupsToType
        assertEquals(listOf(key(a)), records(device), "one record for the account")
        assertNotEquals(atReveal, device.state.get(key(a)), "rewritten to the check's form")
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val back = a.at<EntryScreen.Kit>().kit
        assertEquals(KitStep.CONFIRM, back.step, "the check comes back, never the reveal")
        assertEquals(asked, back.groupsToType)
        assertEquals(CopyKey.KIT_CHECK_RESUMED, back.resumedLine)
        assertNull(a.kit.kitDocument(back))
        // Set aside at the check from Settings later: held as a check, not a reveal.
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(back, asked.map { groups[it - 1] }))
        makeSettingsKit(a)
        a.kit.proceedToConfirm(settingsKit(a))
        assertEquals(KitAside.CHECK_HELD, a.kit.setKitAside(settingsKit(a)))
        assertTrue(assertNotNull(a.snapshot.account).heldKitWaiting)
        assertFalse(assertNotNull(a.snapshot.account).heldKitAtReveal)
    }

    @Test fun theRevealRecordHoldsOnlyTheSecretAndIdsAndCannotOpenAsACheck() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val groups = makeSettingsKit(a)
        val doc = assertNotNull(a.kit.kitDocument(settingsKit(a)))
        val record = assertNotNull(device.state.get(key(a)), "kept from its making")
        val parts = record.split('|')
        assertEquals(4, parts.size, "form, piece, time made, sealed")
        assertNotEquals("1", parts[0], "not the check's form")
        // The readable fields are exactly the reveal's form, the kit's piece at the server and the time it was made, so no
        // group of the kit and no address can be in them. The sealed part is checked as its bytes: its base64 text is no
        // plaintext, and a group of the kit, itself four characters of base64, can turn up in such text by chance.
        assertEquals("r1", parts[0], "the reveal's form")
        assertEquals(server.accounts.values.single().pieceId, parts[1], "the kit's piece at the server")
        assertTrue(parts[2].isNotEmpty() && parts[2].all { it in '0'..'9' }, "the time the kit was made")
        val sealed = Bytes.fromB64(parts[3])
        for (g in groups) assertFalse(contains(sealed, g.encodeToByteArray()), "a group of the kit in the sealed bytes")
        assertFalse(record.contains("andvari-kit:"), "the kit's QR text in the record")
        assertFalse(contains(sealed, doc.qrPayload.encodeToByteArray()), "the kit's QR text in the sealed bytes")
        assertFalse(contains(sealed, "alice".encodeToByteArray()), "the address in the sealed bytes")
        // The same sealed bytes under the check's form do not open: the unlock makes a fresh kit.
        a.lock()
        val locked = assertNotNull(device.state.get(key(a))).split('|')
        device.state.set(key(a), listOf("1", locked[1], locked[2], locked[3]).joinToString("|"))
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val kit = a.at<EntryScreen.Kit>().kit
        assertEquals(KitReason.NEVER_SAVED, kit.reason)
        assertNull(kit.resumedLine)
        assertNotEquals(groups, assertNotNull(a.kit.kitDocument(kit)).groups)
    }

    @Test fun theSignUpKitsRevealIsNeitherHeldNorSetAside() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = app(server, device)
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "alice@example.com", true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>().kit
        assertEquals(KitStep.REVEAL, kit.step)
        assertEquals(emptyList(), records(device), "nothing kept on the device for the sign-up kit")
        assertEquals(KitAside.NOT_ASIDE, a.kit.setKitAside(kit))
        assertSame(kit, a.at<EntryScreen.Kit>().kit)
        a.lock()
        assertEquals(emptyList(), records(device))
        assertNull(a.kitFlow.heldSealed)
    }

    @Test fun aKitOfTheJourneyIsNeverSetAside() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = app(server, device)
        assertEquals(KitAside.NOT_ASIDE, a.kit.setKitAside(KitScreen(KitReason.FIRST_KIT, KitStep.CONFIRM, "a@example.com",
            io.silencelen.andvari.core.app.InstanceLabel("h", "https://h.example", io.silencelen.andvari.core.app.ServerKind.entries.first(), true),
            listOf(1, 2, 3), 0)))
        assertEquals(KitConfirmResult.STALE, a.kit.resumeHeldKit())
    }

    @Test fun theDayEndsAndTheCheckIsRemovedWhileLockedWithoutAnyUnlock() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val gate = CompletableDeferred<Unit>()
        a.kitFlow.wait = { gate.await() }
        atTheCheck(a)
        a.lock()
        assertEquals(1, records(device).size)
        server.now += EngineKit.HELD_CHECK_MS + 1
        gate.complete(Unit)
        assertEquals(AppPhase.LOCKED, a.snapshot.phase)
        assertEquals(emptyList(), records(device), "removed the moment its day is over")
    }

    @Test fun aStartAfterTheDayEndedRemovesTheCheckBeforeAnyUnlock() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        atTheCheck(a)
        a.close()
        assertEquals(1, records(device).size)
        server.now += EngineKit.HELD_CHECK_MS + 1
        val b = app(server, device)
        assertEquals(AppPhase.LOCKED, b.snapshot.phase)
        assertEquals(emptyList(), records(device))
    }

    @Test fun threeWrongEntriesAfterARestartRemoveTheCheck() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        val (groups, _) = atTheCheck(a)
        a.close()
        val b = app(server, device)
        assertEquals(VaultUnlockResult.DONE, b.unlock(b.snapshot.locked!!, strong))
        repeat(2) {
            val s = b.at<EntryScreen.Kit>().kit
            assertEquals(KitConfirmResult.MISMATCH, b.kit.confirmKit(s, wrongFor(s, groups)))
        }
        assertEquals(KitStep.NOT_MADE, b.at<EntryScreen.Kit>().kit.step, "the count kept across the restart: two more make three")
        assertEquals(emptyList(), records(device))
    }

    @Test fun aNewKitRemovesTheWaitingCheck() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val device = Device()
        val a = signUp(server, device)
        atTheCheck(a)
        assertEquals(KitAside.CHECK_HELD, a.kit.setKitAside(settingsKit(a)))
        assertEquals(1, records(device).size)
        val held = assertNotNull(device.state.get(key(a)))
        makeSettingsKit(a)
        // The new kit is kept from its making under the same name, at its reveal: the held check is gone.
        assertEquals(listOf(key(a)), records(device))
        val now = assertNotNull(device.state.get(key(a))).split('|')
        assertNotEquals(held.split('|')[1], now[1], "the record is the new kit's")
        assertNotEquals("1", now[0], "at its reveal, not a check")
        assertFalse(assertNotNull(a.snapshot.account).heldKitWaiting)
    }

    private fun contains(hay: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > hay.size) return false
        for (i in 0..hay.size - needle.size) {
            var all = true
            for (j in needle.indices) if (hay[i + j] != needle[j]) { all = false; break }
            if (all) return true
        }
        return false
    }
}
