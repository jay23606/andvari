package io.silencelen.andvari.app.autofill

import android.app.Activity
import android.content.Intent
import android.os.Looper
import android.service.autofill.Dataset
import android.view.autofill.AutofillManager
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Companion.FIREFOX
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Source
import io.silencelen.andvari.app.trust.BuildConstants
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.app.trust.TrustSeam
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillRequester
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.Clocks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How the value gate behaves when a login row is picked, with the real engine behind the app's one session, Ask Again
 * on (it is on unless turned off), on a phone, for a login page in an approved browser.
 *
 * - Right after a fill unlock made for this very form, the gate hands the login's values back at once and shows nothing.
 * - With the vault open and no 30 seconds running, the gate shows the fill ask and hands nothing back until it is
 *   answered; the master password then gives the values.
 * - A cancelled ask gives nothing, and no ask is left on show.
 * - A fill unlock made for a request whose package was blank lets no form fill without the ask. No login can be offered
 *   to a form whose package is blank (ContentFill offers by package, or by a trusted browser's domain), so the gate is
 *   opened for the browser's form, the one form the login is offered to.
 *
 * The engine runs over a made-up server, as in the engine tests of the trust model; the browser is installed and
 * approved through [BrowserTrustRig].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FillValueGateAskTest {
    private val rig = BrowserTrustRig()
    private val ctx get() = rig.ctx
    private val crypto = createCryptoProvider()
    private val master = "correct horse Battery 9 staple"
    private val user = "me@example.com"
    private val loginWord = "pw-bank"
    private val cardNumber = "4111111111111111"

    /** The engine's and the model's monotonic clock, moved by the cases. */
    private val mono = longArrayOf(1_000_000L)

    private val builtField = TrustSeam::class.java.getDeclaredField("built").also { it.isAccessible = true }

    private lateinit var api: EngineAppApi
    private lateinit var model: TrustModel
    private lateinit var form: ParsedForm
    private lateinit var gate: Intent

    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
    }

    /** One account's item plane over the made-up instance. */
    private class Server(val instance: FakeInstance) : WireClient by instance {
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            val user = instance.accounts.values.firstOrNull()?.userId
            fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
            return when (route) {
                WireRoute.ACCOUNT_STATE_GET -> {
                    val (sealed, seq) = states[user] ?: (null to 0L)
                    ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(sealed, seq)))
                }
                WireRoute.ACCOUNT_STATE_PUT -> {
                    val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                    val seq = states[user]?.second ?: 0L
                    if (put.baseSeq != seq) return WireResult.Refused(409, WireError("stale_state", "m"))
                    states[user!!] = put.sealedState to seq + 1
                    ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(put.sealedState, seq + 1)))
                }
                WireRoute.SYNC -> {
                    val since = query?.removePrefix("since=")?.toLongOrNull()
                    val personal = instance.accounts.values.firstOrNull()?.personalWrap?.vaultId
                    val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val served = items.values.filter { it.vaultId == personal }
                    ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, emptyList(), served, emptyList<String>(), emptyList(), 0, 0)))
                }
                WireRoute.PUSH -> {
                    val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = req.mutations.map { m ->
                        val r = rev++
                        val body = m.item
                        items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                            body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                        MutationResult(m.mutationId, "applied", newItemRev = r)
                    }
                    ok(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)))
                }
                WireRoute.VAULTS_DELETED -> ok("[]")
                WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                else -> instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    private inline fun <reified T : EntryScreen> AppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun register(a: AppApi, email: String) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Someone", master, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    @Before
    fun setUp() {
        rig.setUp()
        val server = Server(FakeInstance(crypto))
        val clocks = object : Clocks {
            override fun wallMs(): Long = server.instance.now
            override fun monotonicMs(): Long = mono[0]
            override fun bootId(): String? = "boot-one"
        }
        api = EngineAppApi(
            AppEngine(
                AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.instance.origin to server)), MemoryDeviceState(), MemoryDeviceState(),
                crypto, { server.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined,
                work = Dispatchers.Unconfined, clocks = clocks, cacheFiles = Files(), keepsAtRest = { true },
            ),
        )
        runBlocking {
            api.start()
            register(api, "someone@example.com")
        }
        model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { mono[0] }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }
        builtField.set(TrustSeam, model)

        val content = assertNotNull(api.content, "rig: the vault is open")
        val personal = assertNotNull(content.vaultsForNewItems().firstOrNull { it.personal }, "rig: a personal vault").vaultId
        assertEquals(ActionResult.Ok, runBlocking { content.saveLogin(null, LoginInput("Bank", user, loginWord, listOf("https://bank.example"), "", "", false), personal) })
        assertEquals(ActionResult.Ok, runBlocking { content.saveCard(null, CardInput("Visa", "Me Example", cardNumber, "07", "2031", "123", "", "", false), personal) })

        rig.install(FIREFOX, Source.PLAY_STORE, rig.cert("the browser's own certificate"))
        assertTrue(BrowserTrustSeam.approve(ctx, FIREFOX, rig.digestOf(FIREFOX)), "rig: the browser is approved")
        form = rig.pageLoginForm(FIREFOX, "bank.example")
        val rows = rig.datasets(BrowserTrustSeam.directResponse(ctx, content, form))
        assertEquals(1, rows.size, "rig: one login, one row")
        gate = assertNotNull(BrowserTrustSeam.valueGateOf(rows.single()), "rig: the row is behind the value gate")
        assertEquals(FillValueGateActivity::class.java.name, gate.component?.className, "rig: the row's gate is the value gate")
    }

    /** Every gate this test launched: each is destroyed after the test, so none stays started into the next test. */
    private val launched = ArrayList<ActivityController<FillValueGateActivity>>()

    @After
    fun tearDown() {
        for (c in launched) runCatching { if (!c.get().isDestroyed) c.pause().stop().destroy() }
        launched.clear()
        rig.tearDown()
        runCatching { api.close() }
    }

    /** The vault is locked and opened again by a fill unlock bound to [requester]. */
    private fun fillUnlock(requester: FillRequester) {
        api.lock()
        val locked = assertNotNull(api.snapshot.locked, "rig: the vault is locked")
        runBlocking { api.unlockForFilling(locked, master, requester) }
        model.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "rig: the fill unlock opened the vault")
    }

    /**
     * Fires the gate as the platform does on a pick of the row behind [intent] (the login's row by default); a gate that
     * stays is brought to the front.
     */
    private fun launch(intent: Intent = gate): Activity {
        val c = Robolectric.buildActivity(FillValueGateActivity::class.java, Intent(intent)).create()
        launched += c
        if (!c.get().isFinishing) c.start().resume()
        shadowOf(Looper.getMainLooper()).idle()
        return c.get()
    }

    /** The values the gate handed back, or none. */
    private fun handedBack(a: Activity): List<String> {
        val result = shadowOf(a).resultIntent ?: return emptyList()
        @Suppress("DEPRECATION")
        val row = result.getParcelableExtra<Dataset>(AutofillManager.EXTRA_AUTHENTICATION_RESULT) ?: return emptyList()
        return rig.texts(row)
    }

    private fun assertGaveTheLogin(case: String, a: Activity) {
        assertTrue(a.isFinishing, "$case: the gate finished")
        assertEquals(Activity.RESULT_OK, shadowOf(a).resultCode, "$case: the gate handed back no values")
        val values = handedBack(a)
        assertTrue(user in values && loginWord in values, "$case: the values are the login's, got $values")
    }

    @Test
    fun afterAFillUnlockForThisFormTheGateGivesTheValuesAtOnce() {
        fillUnlock(fillRequester(form))
        val a = launch()
        assertTrue(a.isFinishing, "after a fill unlock for this form: the gate finished at once")
        assertNull(api.snapshot.ask, "after a fill unlock for this form: no ask is on show")
        assertGaveTheLogin("after a fill unlock for this form", a)
    }

    @Test
    fun withTheVaultOpenAndNoGraceTheGateShowsTheFillAskThenGivesTheValues() {
        mono[0] += 31_000L
        val a = launch()
        val asking = assertIs<AskState.Asking>(api.snapshot.ask, "vault open, no grace: the gate put the fill ask on show")
        assertEquals(SecretUse.FILL, asking.use, "vault open, no grace: the ask is for filling")
        assertFalse(a.isFinishing, "vault open, no grace: the gate waits on the ask")
        assertNull(shadowOf(a).resultIntent, "vault open, no grace: nothing is handed back before the answer")
        model.answerAsk(master.toCharArray())
        shadowOf(Looper.getMainLooper()).idle()
        assertGaveTheLogin("after the yes to the fill ask", a)
    }

    @Test
    fun aCancelledAskGivesNothingAndLeavesNoAsk() {
        mono[0] += 31_000L
        val a = launch()
        model.cancelAsk()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(a.isFinishing, "cancelled ask: the gate finished")
        assertEquals(Activity.RESULT_CANCELED, shadowOf(a).resultCode, "cancelled ask: the gate refused")
        assertEquals(emptyList<String>(), handedBack(a), "cancelled ask: no row is handed back")
        assertNull(api.snapshot.ask, "cancelled ask: no ask is left on show")
    }

    @Test
    fun aFillUnlockForABlankPackageLetsNoFormFillWithoutTheAsk() {
        val blank = fillRequester(rig.appLoginForm(""))
        assertEquals(FillRequester("", null), blank, "rig: a form whose package is blank asks for this requester")
        fillUnlock(blank)
        val a = launch()
        val asking = assertIs<AskState.Asking>(api.snapshot.ask, "fill unlock for a blank package: the gate still asks")
        assertEquals(SecretUse.FILL, asking.use, "fill unlock for a blank package: the ask is for filling")
        assertFalse(a.isFinishing, "fill unlock for a blank package: the gate waits on the ask")
        assertNull(shadowOf(a).resultIntent, "fill unlock for a blank package: nothing is handed back before the answer")
    }

    @Test
    fun onACardFormAfterAFillUnlockForThisFormTheGateGivesTheCardAtOnce() {
        val content = assertNotNull(api.content, "rig: the vault is open")
        val cardId = assertNotNull(content.fillCards().singleOrNull { it.name == "Visa" }, "rig: the seeded card").itemId
        val cardForm = rig.pageCardForm(FIREFOX, "shop.example")
        fillUnlock(fillRequester(cardForm))
        val a = launch(FillValueGateActivity.bake(ctx, cardForm, cardId))
        assertTrue(a.isFinishing, "card, after a fill unlock for this form: the gate finished at once")
        assertNull(api.snapshot.ask, "card, after a fill unlock for this form: no ask is on show")
        assertEquals(Activity.RESULT_OK, shadowOf(a).resultCode, "card, after a fill unlock for this form: the gate handed back no values")
        val values = handedBack(a)
        assertTrue(cardNumber in values, "card, after a fill unlock for this form: the values hold the card's number, got $values")
    }
}
