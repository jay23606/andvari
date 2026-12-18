package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.DevicesApi
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.KitApi
import io.silencelen.andvari.core.app.KitWipedNotice
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.NewAccountRememberedNotice
import io.silencelen.andvari.core.app.OldDataLeft
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.RecoveryApi
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Settings' card AutoFill on the iPhone's new screens: the phone hands the model whether andvari is its AutoFill provider,
 * the card draws that state, and its one press asks the phone, never the engine, to open the phone's own settings.
 */
class IphoneAutofillCardTest {
    /**
     * The fake, whose snapshot can say busy, whose content's state can say busy (the content is always handed through one
     * wrapper per instance, so that the flag changes no instance), and which counts every call made of it while asked to.
     * Reads of the snapshot, of its flow and of the content are not calls.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var stateBusy = false
        var counting = false
        val calls = ArrayList<String>()
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = if (stateBusy) busyContentState(inner.state) else inner.state
        }

        private inline fun <T> call(name: String, real: () -> T): T {
            if (counting) calls += name
            return real()
        }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }

        override fun observe(listener: (AppSnapshot) -> Unit): Subscription = call("observe") { fake.observe(listener) }
        override fun start() = call("start") { fake.start() }
        override fun close() = call("close") { fake.close() }
        override suspend fun unlock(screen: LockedScreen, password: String): VaultUnlockResult = call("unlock") { fake.unlock(screen, password) }
        override suspend fun quickUnlock(screen: LockedScreen): QuickUnlockResult = call("quickUnlock") { fake.quickUnlock(screen) }
        override fun lock() = call("lock") { fake.lock() }
        override fun signInAgain(screen: LockedScreen) = call("signInAgain") { fake.signInAgain(screen) }
        override fun dismissKitWiped(notice: KitWipedNotice) = call("dismissKitWiped") { fake.dismissKitWiped(notice) }
        override fun dismissNewAccountRemembered(notice: NewAccountRememberedNotice) = call("dismissNewAccountRemembered") { fake.dismissNewAccountRemembered(notice) }
        override fun dismissPolicyWipe(notice: PolicyWipeNotice) = call("dismissPolicyWipe") { fake.dismissPolicyWipe(notice) }
        override fun policyWipeOwed(origin: String, userId: String): Boolean = call("policyWipeOwed") { fake.policyWipeOwed(origin, userId) }
        override fun returnedToForeground() = call("returnedToForeground") { fake.returnedToForeground() }
        override fun wentAway() = call("wentAway") { fake.wentAway() }
        override fun networkReturned() = call("networkReturned") { fake.networkReturned() }
        override suspend fun signOut(): PlainResult = call("signOut") { fake.signOut() }
        override fun signOutCheck(): SignOutCheck? = call("signOutCheck") { fake.signOutCheck() }
        override fun waitingInMemory(): Int? = call("waitingInMemory") { fake.waitingInMemory() }
        override suspend fun signOutConfirmed(check: SignOutCheck): PlainResult = call("signOutConfirmed") { fake.signOutConfirmed(check) }
        override suspend fun sendBeforeSignOut(check: SignOutCheck): SendFirstResult = call("sendBeforeSignOut") { fake.sendBeforeSignOut(check) }
        override suspend fun tryOpeningAgain(check: SignOutCheck): PlainResult = call("tryOpeningAgain") { fake.tryOpeningAgain(check) }
        override fun forgetAfterUnknownDeletionCheck(): ForgetUnknownDeletion? = call("forgetAfterUnknownDeletionCheck") { fake.forgetAfterUnknownDeletionCheck() }
        override suspend fun forgetAfterUnknownDeletion(check: ForgetUnknownDeletion): PlainResult = call("forgetAfterUnknownDeletion") { fake.forgetAfterUnknownDeletion(check) }
        override fun retryOldDataRemoval(notice: OldDataLeft): Boolean = call("retryOldDataRemoval") { fake.retryOldDataRemoval(notice) }
        override fun acknowledgeOldData(notice: OldDataLeft) = call("acknowledgeOldData") { fake.acknowledgeOldData(notice) }
        override fun dismissSignInNotice() = call("dismissSignInNotice") { fake.dismissSignInNotice() }
        override fun retryAfterSeconds(): Int = call("retryAfterSeconds") { fake.retryAfterSeconds() }
        override suspend fun openAppLink(url: String): InviteResult = call("openAppLink") { fake.openAppLink(url) }
        override val entry: EntryApi get() = call("entry") { fake.entry }
        override val kit: KitApi get() = call("kit") { fake.kit }
        override val instance: InstanceApi get() = call("instance") { fake.instance }
        override val contacts: ContactsApi get() = call("contacts") { fake.contacts }
        override val links: LinksApi get() = call("links") { fake.links }
        override val vaults: SharedVaultsApi get() = call("vaults") { fake.vaults }
        override val devices: DevicesApi get() = call("devices") { fake.devices }
        override val recovery: RecoveryApi get() = call("recovery") { fake.recovery }
        override val settings: AccountSettingsApi get() = call("settings") { fake.settings }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes)
        val parts = ArrayList<IphoneScreenPart>()
        val screens = IphoneScreens(m, crashes.scope, { parts += it })

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun title(id: String): IphoneRow.Title = assertIs<IphoneRow.Title>(all().single { it.id == id }, id)
        fun card(): List<String> = ids().filter { it.startsWith(ROOT) }
        fun stateOnShow(): IphonePlaceholder = assertIs<IphoneText.Ph>(line(LINE).text, "the state line").placeholder

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun open() {
            tap(SETTINGS)
            assertTrue(m.settingsOnShow(), "the bed: the page")
        }

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == SETTINGS_BACK }, SETTINGS_BACK).tap.press(emptyMap())
            seen()
        }

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun busyList(): IphoneRowList {
            api.busy = true
            val s = api.snapshot
            api.busy = false
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        /** The phone, as Swift is at a change: it takes the ask the model holds, if one stands. How often it was asked. */
        fun phone(): Int {
            var asked = 0
            repeat(3) { if (m.takeAutofillSettingsAsk()) asked++ }
            return asked
        }

        /** The card's press tapped, with every call of the fake counted over the tap alone. */
        fun tapOpenCounted(): List<String> {
            val p = press(OPEN)
            api.calls.clear()
            api.counting = true
            p.tap.press(emptyMap())
            api.counting = false
            return ArrayList(api.calls)
        }
    }

    private companion object {
        const val SETTINGS = "vault.settings"
        const val SETTINGS_BACK = "vault.settings.back"
        const val SETTINGS_TITLE = "vault.settings.title"
        const val ROOT = IphoneAutofillRows.ROOT
        const val TITLE = IphoneAutofillRows.TITLE
        const val LINE = IphoneAutofillRows.LINE
        const val OPEN = IphoneAutofillRows.OPEN
    }

    private fun noThrow(label: String, f: () -> Unit) = assertNull(runCatching(f).exceptionOrNull(), "$label: nothing thrown")

    /** Attack: the card missing before the phone said anything, or a press drawn for a state nobody knows. */
    @Test
    fun nothingHandedDrawsTheTitleAndTheNotKnownMarkAndNoPress() {
        val b = Bed()
        b.open()
        assertNull(b.m.autofillProvider.value, "nothing handed yet")
        assertEquals(IphonePlaceholder.AUTOFILL_TITLE, assertIs<IphoneText.Ph>(b.title(TITLE).text, "title").placeholder)
        assertEquals(IphonePlaceholder.AUTOFILL_NOT_KNOWN, b.stateOnShow())
        assertEquals(IphoneLineLook.PLAIN, b.line(LINE).look)
        assertEquals(listOf(TITLE, LINE), b.card(), "no press")
        b.crashes.none()
    }

    /** Attack: a press where the provider is on, none where it is off, or one that stays enabled while work runs. */
    @Test
    fun onDrawsNoPressAndOffDrawsTheQuietRowEnabledOnlyWhileNothingIsBusy() {
        val b = Bed()
        b.open()
        b.m.autofillProviderIs(true)
        assertEquals(IphonePlaceholder.AUTOFILL_ON, b.stateOnShow())
        assertEquals(listOf(TITLE, LINE), b.card(), "on: no press")

        b.m.autofillProviderIs(false)
        assertEquals(IphonePlaceholder.AUTOFILL_OFF, b.stateOnShow())
        assertEquals(listOf(TITLE, LINE, OPEN), b.card(), "off: the press")
        val p = b.press(OPEN)
        assertEquals(IphonePressStyle.QUIET, p.style)
        assertEquals("key", p.symbol, "led by its symbol")
        assertEquals(IphonePlaceholder.AUTOFILL_OPEN_SETTINGS, assertIs<IphoneText.Ph>(p.label, "label").placeholder)
        assertTrue(p.enabled, "free: enabled")
        assertFalse(p.busy, "not busy")

        assertFalse(b.press(OPEN, b.busyList()).enabled, "the engine busy: not enabled")
        b.api.stateBusy = true
        assertFalse(b.press(OPEN).enabled, "the content busy: not enabled")
        b.api.stateBusy = false
        assertTrue(b.press(OPEN).enabled, "free again: enabled")
        b.crashes.none()
    }

    /** Attack: the page waits for a new engine snapshot before it draws what the phone said. */
    @Test
    fun theWatchedPartChangesAndTheRowsFollowWithNoNewSnapshot() {
        val b = Bed()
        b.open()
        b.screens.rows
        val shot = b.api.fake.snapshot

        b.parts.clear()
        b.m.autofillProviderIs(false)
        assertEquals(listOf(IphoneScreenPart.AUTOFILL_PROVIDER), b.parts, "off: the watcher fires")
        assertEquals(IphonePlaceholder.AUTOFILL_OFF, b.stateOnShow())
        assertTrue(OPEN in b.ids(), "off: the press")

        b.parts.clear()
        b.m.autofillProviderIs(true)
        assertEquals(listOf(IphoneScreenPart.AUTOFILL_PROVIDER), b.parts, "on: the watcher fires")
        assertEquals(IphonePlaceholder.AUTOFILL_ON, b.stateOnShow())
        assertFalse(OPEN in b.ids(), "on: no press")

        b.parts.clear()
        b.m.autofillProviderIs(true)
        assertEquals(emptyList(), b.parts, "the same fact again: no change")
        assertSame(shot, b.api.fake.snapshot, "no new engine snapshot")
        b.crashes.none()
    }

    /** Attack: the hand-in throws into Swift in some state of the model, or the fact is lost at a lock. */
    @Test
    fun theHandInThrowsNothingInAnyStateAndOutlastsALock() {
        val first = Bed(FakeScene.FIRST_RUN)
        assertEquals(AppPhase.ENTRY, first.api.snapshot.phase, "the bed: the entry")
        noThrow("the entry") { first.m.autofillProviderIs(false) }
        first.crashes.none()

        val locked = Bed(FakeScene.LOCKED)
        assertEquals(AppPhase.LOCKED, locked.api.snapshot.phase, "the bed: locked")
        noThrow("locked") { locked.m.autofillProviderIs(true) }
        locked.crashes.none()

        val busy = Bed()
        busy.open()
        busy.api.busy = true
        busy.api.stateBusy = true
        noThrow("busy") { busy.m.autofillProviderIs(false) }
        busy.api.busy = false
        busy.api.stateBusy = false
        busy.crashes.none()

        val out = Bed()
        out.m.run({ signOut() })
        out.seen()
        assertEquals(AppPhase.ENTRY, out.api.snapshot.phase, "the bed: signed out")
        noThrow("signed out") { out.m.autofillProviderIs(true) }
        out.crashes.none()

        val closed = Bed()
        closed.screens.close()
        noThrow("closed") { closed.m.autofillProviderIs(false) }
        noThrow("closed, the ask") { closed.m.takeAutofillSettingsAsk() }
        noThrow("closed, the answer") { closed.m.autofillSettingsAnswered() }
        closed.crashes.none()

        val kept = Bed()
        kept.m.autofillProviderIs(false)
        kept.lock()
        assertEquals(false, kept.m.autofillProvider.value, "kept over the lock")
        kept.unlock()
        kept.open()
        assertEquals(IphonePlaceholder.AUTOFILL_OFF, kept.stateOnShow(), "the fact still stands after the unlock")
        kept.crashes.none()
    }

    /** Attack: the press asks the engine, asks the phone twice for one wish, or never again after the phone answered. */
    @Test
    fun aTapAsksThePhoneOnceAndTheEngineNothing() {
        val b = Bed()
        b.open()
        b.m.autofillProviderIs(false)
        assertEquals(0, b.phone(), "nothing asked before a tap")

        assertEquals(emptyList(), b.tapOpenCounted(), "the engine is asked nothing")
        assertTrue(b.m.autofillSettingsAsked.value, "the ask stands")
        assertEquals(1, b.phone(), "the phone is asked once")

        assertEquals(emptyList(), b.tapOpenCounted(), "a second tap: the engine is asked nothing")
        assertEquals(0, b.phone(), "a second tap before the phone answered asks nothing")

        b.m.autofillSettingsAnswered()
        b.tapOpenCounted()
        b.tapOpenCounted()
        assertEquals(1, b.phone(), "two taps before the phone took the ask: once")

        b.m.autofillSettingsAnswered()
        assertEquals(0, b.phone(), "the answer alone asks nothing")
        assertEquals(emptyList(), b.tapOpenCounted(), "after the answer: the engine is asked nothing")
        assertEquals(1, b.phone(), "after the answer a new tap asks again")
        b.crashes.none()
    }

    /** Attack: an ask left standing opens the phone's settings later, out of nothing, after the page or the vault went. */
    @Test
    fun aStandingAskIsDroppedByALockASignOutAndLeavingSettings() {
        for (road in listOf("lock", "sign-out", "leave")) {
            val b = Bed()
            b.open()
            b.m.autofillProviderIs(false)
            b.tapOpenCounted()
            assertTrue(b.m.autofillSettingsAsked.value, "$road: the bed: the ask stands")
            when (road) {
                "lock" -> b.lock()
                "sign-out" -> {
                    b.m.run({ signOut() })
                    b.seen()
                }
                else -> b.back()
            }
            assertFalse(b.m.autofillSettingsAsked.value, "$road: the ask goes")
            assertEquals(0, b.phone(), "$road: nothing asks the phone")
            if (road == "lock") {
                b.unlock()
                b.open()
                assertEquals(0, b.phone(), "$road: nothing asks the phone after the unlock")
            }
            if (road == "leave") {
                b.open()
                assertEquals(0, b.phone(), "$road: nothing asks the phone when the page is back")
            }
            b.crashes.none()
        }
    }

    /** Attack: the phone took the ask and its answer never comes, so the press stays dead after the app is back. */
    @Test
    fun anAnswerThatNeverComesIsLetGoWhenTheAppReturnsToTheForeground() {
        val b = Bed()
        b.open()
        b.m.autofillProviderIs(false)
        b.tapOpenCounted()
        assertEquals(1, b.phone(), "the bed: the phone took the ask")
        b.tapOpenCounted()
        assertEquals(0, b.phone(), "the bed: still waiting for the answer")

        b.m.returnedToForeground()
        assertTrue(b.m.settingsOnShow(), "the page stands")
        b.tapOpenCounted()
        assertEquals(1, b.phone(), "a new tap asks the phone again, once")
        assertEquals(0, b.phone(), "and nothing more stands")
        b.crashes.none()
    }

    /** Attack: the same, with Settings closed and opened again in place of the foreground. */
    @Test
    fun anAnswerThatNeverComesIsLetGoWhenSettingsIsOpenedAgain() {
        val b = Bed()
        b.open()
        b.m.autofillProviderIs(false)
        b.tapOpenCounted()
        assertEquals(1, b.phone(), "the bed: the phone took the ask")

        b.back()
        b.open()
        b.tapOpenCounted()
        assertEquals(1, b.phone(), "a new tap asks the phone again, once")
        assertEquals(0, b.phone(), "and nothing more stands")
        b.crashes.none()
    }

    /** Attack: the phone's late answer, after the wait was let go, throws or takes away a new ask that stands. */
    @Test
    fun aLateAnswerAfterTheLetGoChangesNothingAndThrowsNothing() {
        for (road in listOf("foreground", "reopen")) {
            val b = Bed()
            b.open()
            b.m.autofillProviderIs(false)
            b.tapOpenCounted()
            assertEquals(1, b.phone(), "$road: the bed: the phone took the ask")
            if (road == "foreground") {
                b.m.returnedToForeground()
            } else {
                b.back()
                b.open()
            }
            noThrow("$road: the late answer, nothing standing") { b.m.autofillSettingsAnswered() }
            assertFalse(b.m.autofillSettingsAsked.value, "$road: no ask appears")
            assertEquals(0, b.phone(), "$road: nothing asks the phone")

            b.tapOpenCounted()
            assertTrue(b.m.autofillSettingsAsked.value, "$road: the new ask stands")
            noThrow("$road: the late answer, an ask standing") { b.m.autofillSettingsAnswered() }
            assertTrue(b.m.autofillSettingsAsked.value, "$road: the new ask still stands")
            assertEquals(1, b.phone(), "$road: the new ask is there to take")
            b.crashes.none()
        }
    }

    /** Attack: the card out of Android's order, or drawn on a page that is not Settings. */
    @Test
    fun theCardStandsAfterTheBackupAndBeforeQuickUnlockAndOnNoOtherPage() {
        val b = Bed()
        b.m.autofillProviderIs(false)
        assertTrue(b.ids().none { it.startsWith(ROOT) }, "the vault list: ${b.ids()}")
        b.open()
        val ids = b.ids()
        assertEquals(ids.indexOf(IphoneVaultRows.SETTINGS_BACKUP_CSV) + 1, ids.indexOf(TITLE), "after the backup's presses: $ids")
        assertEquals(ids.indexOf(TITLE) + 1, ids.indexOf(LINE), "$ids")
        assertEquals(ids.indexOf(LINE) + 1, ids.indexOf(OPEN), "$ids")
        assertEquals(ids.indexOf(OPEN) + 1, ids.indexOf(IphoneQuickUnlockRows.TITLE), "before quick unlock: $ids")

        b.back()
        val content = assertNotNull(b.api.fake.fakeContent, "the bed: the vault is open")
        content.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        val itemId = content.state.items.single().itemId
        b.crashes.scope.launch { content.deleteItem(itemId) }
        b.seen()
        b.open()
        b.tap(IphoneVaultRows.SETTINGS_PAGES_TRASH)
        assertNotNull(b.m.contentState.value?.trash, "the bed: the Trash")
        assertFalse(SETTINGS_TITLE in b.ids(), "the bed: another page: ${b.ids()}")
        assertTrue(b.ids().none { it.startsWith(ROOT) }, "the Trash: ${b.ids()}")

        b.lock()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: locked")
        assertTrue(b.ids().none { it.startsWith(ROOT) }, "the lock screen: ${b.ids()}")

        val first = Bed(FakeScene.FIRST_RUN)
        first.m.autofillProviderIs(false)
        assertTrue(first.ids().none { it.startsWith(ROOT) }, "the first screen: ${first.ids()}")
        b.crashes.none()
        first.crashes.none()
    }
}
