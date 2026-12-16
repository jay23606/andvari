package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DevicesApi
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeHostLink
import io.silencelen.andvari.core.app.fake.FakeHostStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The approval of a device link by the master password: its press held off while an ask is awaited, and no ask behind a recovery kit. */
class IphoneDeviceLinkApproveGuardsTest {
    /** The engine's devices, counting every approval and able to hold one until its answer. */
    private class Counted(val inner: DevicesApi) : DevicesApi by inner {
        var biometrics = 0
        var typed = 0
        var gate: CompletableDeferred<ProofResult>? = null

        override suspend fun approveWithPassword(screen: DeviceLinkHost.Approvable, password: String): ProofResult {
            typed++
            gate?.let { return it.await() }
            return inner.approveWithPassword(screen, password)
        }

        override suspend fun approveWithBiometrics(screen: DeviceLinkHost.Approvable, reason: String?): ProofResult {
            biometrics++
            return inner.approveWithBiometrics(screen, reason)
        }
    }

    /** The fake, whose devices are counted. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        val counted = Counted(fake.devices)
        override val devices: DevicesApi get() = counted
        override val snapshot: AppSnapshot get() = fake.snapshot
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes, { 1_000L })
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun page(): List<String> = all().map { it.id }.filter { it.startsWith(PAGE) }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap<String, String>())
            seen()
        }

        fun number(): Long = assertNotNull(m.deviceLinkNumberNow, "the bed: the link's number")
        fun approve(): String = APPROVE + number()

        /** The press on show, with [typed] in the field. */
        fun type(typed: String) {
            press(approve()).tap.press(mapOf<String, String>(FIELD to typed))
            seen()
        }

        fun publish() {
            api.fake.publish()
            seen()
        }

        /** A link started by the card's press and moved on to its step of approval. */
        fun start() {
            if (!m.settingsOnShow()) tap(SETTINGS)
            if (api.snapshot.account?.devices == null) tap(OPEN)
            tap(ADD)
            assertIs<DeviceLinkHost.Shown>(host(), "the bed: a link stands")
            step { it.step = FakeHostStep.APPROVABLE }
        }

        fun host(): DeviceLinkHost? = api.snapshot.account?.deviceLink
        fun hostLink(): FakeHostLink = assertNotNull(api.fake.session?.hostLink, "the bed: the engine's link")
        fun step(change: (FakeHostLink) -> Unit) {
            change(hostLink())
            publish()
        }

        /** Quick unlock set up on this phone, or not; the standing state says so. */
        fun quickUnlock(on: Boolean) {
            api.fake.script.quickUnlock = on
            publish()
            assertEquals(on, assertIs<DeviceLinkHost.Approvable>(host(), "the bed: approvable").biometricsOffered, "the bed: quick unlock $on")
        }

        /** A direct call of the action; the answer it gave. */
        fun direct(number: Long, typed: String): ProofResult? {
            val answers = ArrayList<ProofResult?>()
            screens.actions.approveDeviceLink(number, typed) { answers += it }
            seen()
            assertTrue(answers.size <= 1, "answered once")
            return answers.firstOrNull()
        }
    }

    private companion object {
        const val PAGE = "vault.deviceLink."
        const val SETTINGS = "vault.settings"
        const val OPEN = "vault.settings.devices.open"
        const val ADD = "vault.settings.devices.add"
        const val FIELD = "vault.deviceLink.password"
        const val APPROVE = "vault.deviceLink.approve."

        /** A word that is not the account's. */
        const val WRONG_WORD = "amber-orchard-47"
        val MODES: List<Boolean> = listOf<Boolean>(false, true)
    }

    /** Attack: the approve press drawn on while its approval is awaited, or left off once the approval is answered or faults. */
    @Test
    fun theApprovePressIsOffWhileItsApprovalIsAwaitedAndOnAgainAfterTheAnswer() {
        for (on in MODES) {
            val b = Bed()
            b.start()
            b.quickUnlock(on)
            assertTrue(b.press(b.approve()).enabled, "quick unlock $on: the bed: drawn free")

            // Answered: a wrong password keeps the link on its step of approval.
            val gate = CompletableDeferred<ProofResult>()
            b.asks.gate = gate
            b.type(WRONG_WORD)
            assertEquals(1, b.asks.typed, "quick unlock $on: the bed: asked")
            assertTrue(b.m.deviceLinkApprovalAwaited, "quick unlock $on: the bed: awaited")
            assertFalse(b.press(b.approve()).enabled, "quick unlock $on: off while awaited")
            gate.complete(ProofResult.WRONG_PASSWORD)
            b.seen()
            assertFalse(b.m.deviceLinkApprovalAwaited, "quick unlock $on: the bed: answered")
            assertIs<DeviceLinkHost.Approvable>(b.host(), "quick unlock $on: the bed: still on approval")
            assertTrue(b.press(b.approve()).enabled, "quick unlock $on: on again after the answer")

            // A fault of the engine ends the ask as well.
            val faulting = CompletableDeferred<ProofResult>()
            b.asks.gate = faulting
            b.type(WRONG_WORD)
            assertEquals(2, b.asks.typed, "quick unlock $on: the bed: asked again")
            assertFalse(b.press(b.approve()).enabled, "quick unlock $on: off while the second is awaited")
            faulting.completeExceptionally(IllegalStateException("engine fault"))
            b.seen()
            assertFalse(b.m.deviceLinkApprovalAwaited, "quick unlock $on: the bed: the fault ended it")
            assertTrue(b.press(b.approve()).enabled, "quick unlock $on: on again after a fault")
            assertEquals(0, b.asks.biometrics, "quick unlock $on: no fingerprint or face")
            b.crashes.none()
        }
    }

    /** Attack: an approval asked, or left awaited, behind a recovery kit's page by a press kept from before it or a direct call. */
    @Test
    fun approvingAsksNothingBehindARecoveryKitsPage() {
        for (on in MODES) {
            val k = Bed()
            k.start()
            k.quickUnlock(on)
            val kept = k.press(k.approve())
            assertTrue(kept.enabled, "quick unlock $on: the bed: drawn free")
            val number = k.number()
            k.m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
            k.seen()
            assertNotNull(k.api.snapshot.account?.kit, "quick unlock $on: the bed: a kit stands")
            assertIs<DeviceLinkHost.Approvable>(k.host(), "quick unlock $on: the bed: the link waits under it")
            assertTrue(k.page().isEmpty(), "quick unlock $on: no row of the page: ${k.page()}")

            // The account's own password, by the kept press and by a direct call: the engine would approve it.
            kept.tap.press(mapOf<String, String>(FIELD to FakeScenes.PASSWORD))
            k.seen()
            assertNull(k.direct(number, FakeScenes.PASSWORD), "quick unlock $on: a direct call behind the kit: no answer")
            assertEquals(0, k.asks.typed, "quick unlock $on: nothing asked behind the kit")

            // With the engine holding any ask, none stands awaited under the kit.
            k.asks.gate = CompletableDeferred<ProofResult>()
            kept.tap.press(mapOf<String, String>(FIELD to FakeScenes.PASSWORD))
            k.seen()
            k.direct(number, FakeScenes.PASSWORD)
            assertFalse(k.m.deviceLinkApprovalAwaited, "quick unlock $on: no ask stands under the kit")
            assertEquals(0, k.asks.typed, "quick unlock $on: still nothing asked")
            assertIs<DeviceLinkHost.Approvable>(k.host(), "quick unlock $on: the link still waits under the kit")
            assertEquals(0, k.asks.biometrics, "quick unlock $on: no fingerprint or face")
            k.crashes.none()
        }
    }
}
