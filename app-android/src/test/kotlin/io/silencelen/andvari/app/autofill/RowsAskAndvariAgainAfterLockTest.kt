package io.silencelen.andvari.app.autofill

import android.app.Activity
import android.service.autofill.FillResponse
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Companion.FIREFOX
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Source
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A row of the service's direct answer that fills on a pick (a vetted app's own login; a verified browser's login or
 * card), and a row of the unlock's result for a verified browser, is handed to the platform, which keeps the whole answer for its fill session and shows those rows again when
 * the person moves between the fields, without asking andvari. A lock, a sign-out or a wipe in between does not reach
 * them. So such a row must not carry its values to the platform at all: each is guarded by andvari's value gate, an
 * authentication that opens a window of andvari's own which shows nothing, reads the vault again, and hands back that
 * one row's values only while the vault is open. Locked, signed out, or with another session (or none) where the row's
 * item is not: it hands back nothing.
 *
 * These tests pin that route, not the platform's behaviour. If a check on a phone shows the platform already asks
 * andvari again after a lock, this whole class can be dropped without touching the browser trust tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class RowsAskAndvariAgainAfterLockTest {
    private val rig = BrowserTrustRig()
    private val ctx get() = rig.ctx

    private val shop = "com.example.shop"
    private val cardNumber = "4242".repeat(4)

    /** Every value this vault holds that a row could carry. */
    private val canaries = listOf("pw-shpa", "pw-shpb", "a@example.com", "b@example.com", "pw-bank", "me@example.com", cardNumber, "987")

    private lateinit var vault: BrowserTrustRig.Vault

    @Before
    fun setUp() {
        rig.setUp()
        vault = rig.openVault()
        rig.addLogin(vault, "Shop A", "a@example.com", "pw-shpa", "androidapp://$shop")
        rig.addLogin(vault, "Shop B", "b@example.com", "pw-shpb", "androidapp://$shop")
        rig.addLogin(vault, "Bank", "me@example.com", "pw-bank", "https://bank.example")
        rig.addCard(vault, "Visa", cardNumber)
        // A vetted app (the Play Store installed it) and a verified browser (from the store, approved).
        rig.install(shop, Source.PLAY_STORE, rig.cert("the shop app's own certificate"))
        rig.install(FIREFOX, Source.PLAY_STORE, rig.cert("a store build of the browser"))
        // Today's trust rule allows the store's browser; a rule that does not leaves no verified browser to install here.
        browserVerified = BrowserTrustSeam.installVouched(ctx, FIREFOX)
        assertEquals(browserVerified, BrowserTrustSeam.approve(ctx, FIREFOX, rig.digestOf(FIREFOX)))
    }

    private var browserVerified = false

    @After
    fun tearDown() = rig.tearDown()

    /** The verified browser's cases: its login and its card. */
    private fun browserCases(): List<Triple<String, ParsedForm, List<String>>> = if (!browserVerified) emptyList() else listOf(
        Triple("a verified browser's login", rig.pageLoginForm(FIREFOX, "bank.example"), listOf("pw-bank")),
        Triple("a verified browser's card", rig.pageCardForm(FIREFOX, "shop.example"), listOf(cardNumber)),
    )

    /** The cases whose direct answer has rows that fill on a pick, and what those rows fill. */
    private fun cases(): List<Triple<String, ParsedForm, List<String>>> =
        listOf(Triple("a vetted app's own logins", rig.appLoginForm(shop), listOf("pw-shpa", "pw-shpb"))) + browserCases()

    private fun answer(form: ParsedForm): FillResponse? = BrowserTrustSeam.directResponse(ctx, vault.content, form)

    /** The value gate of every row of [r]; fails at the first row that has none. */
    private fun gatesOf(case: String, r: FillResponse?): List<android.content.Intent> {
        val rows = rig.datasets(r)
        assertTrue(rows.isNotEmpty(), "$case: rig: the answer has rows")
        return rows.mapIndexed { i, d -> assertNotNull(BrowserTrustSeam.valueGateOf(d), "$case: row $i fills on a pick with no gate of andvari's") }
    }

    private fun assertHandsBackNothing(case: String, a: BrowserTrustSeam.GateAnswer) {
        assertFalse(a.stillShowing, "$case: the gate shows a window")
        val got = a.dataset?.let { rig.texts(it) }.orEmpty() + rig.datasets(a.response).flatMap { rig.texts(it) }
        assertTrue(a.resultCode != Activity.RESULT_OK || got.isEmpty(), "$case: the gate handed values back: $got")
        for (c in canaries) assertFalse(c in got, "$case: '$c' handed back")
    }

    @Test
    fun todayEveryCaseHasRowsThatFillOnAPick() {
        // Control of the rig: each case's rows fill what the vault holds, today by values in the rows and after the
        // change through the gate (read while the vault is open).
        // Each pick is covered by a fill unlock for its form, as after the autofill unlock: its one fill.
        for ((case, form, expected) in cases()) {
            val filled = rig.datasets(answer(form)).flatMap { row -> vault = rig.fillUnlock(vault, form); rig.fillsOnPick(row) }
            for (e in expected) assertTrue(e in filled, "$case: '$e' does not fill: $filled")
        }
        // The unlock's result for the verified browser fills the same way.
        for ((case, form, expected) in browserCases()) {
            vault = rig.fillUnlock(vault, form)
            val filled = rig.fillsOnPick(BrowserTrustSeam.unlockResult(ctx, vault.content, form))
            for (e in expected) assertTrue(e in filled, "$case, after unlock: '$e' does not fill: $filled")
        }
    }

    @Test
    fun everyRowThatFillsOnAPickIsGuardedByAndvarisGate() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        for ((case, form, _) in cases()) {
            for (gate in gatesOf(case, answer(form))) {
                val component = assertNotNull(gate.component, "$case: the gate names its window")
                assertEquals(ctx.packageName, component.packageName, "$case: the gate is andvari's own window")
                val entry = manifest.substringAfter("android:name=\"${component.className}\"", "").substringBefore("/>")
                assertTrue(entry.contains("android:exported=\"false\""), "$case: only andvari can start the gate")
            }
        }
    }

    @Test
    fun aGuardedRowHoldsNoValueOfItsOwn() {
        for ((case, form, _) in cases()) {
            for ((i, d) in rig.datasets(answer(form)).withIndex()) {
                assertTrue(rig.values(d).all { it == null }, "$case: row $i hands values to the platform: ${rig.texts(d)}")
            }
        }
    }

    @Test
    fun whileOpenEachGateHandsBackItsOwnRowOnlyAndShowsNothing() {
        val (case, form, _) = cases().first() // the vetted app: two logins, two rows
        val gates = gatesOf(case, answer(form))
        assertEquals(2, gates.size, "$case: one row per login")
        val handed = gates.map { gate ->
            // Each pick is covered by a fill unlock for this form, as after the autofill unlock: its one fill.
            vault = rig.fillUnlock(vault, form)
            val a = BrowserTrustSeam.runGate(gate)
            assertFalse(a.stillShowing, "$case: the gate shows a window")
            assertEquals(Activity.RESULT_OK, a.resultCode, "$case: the gate refused while the vault is open")
            rig.texts(assertNotNull(a.dataset, "$case: the gate hands back a row")).toSet()
        }
        // Each gate hands back exactly one login's user name and password, and the two gates two different logins.
        val a = setOf("a@example.com", "pw-shpa")
        val b = setOf("b@example.com", "pw-shpb")
        assertEquals(setOf(a, b), handed.toSet(), "$case: each gate hands back its own row and nothing else: $handed")
    }

    @Test
    fun afterALockTheGatesHandBackNothing() {
        val gates = cases().map { (case, form, _) -> case to gatesOf(case, answer(form)) }
        vault.api.lock()
        assertIs<ContentFillSession.Access.Locked>(ContentFillSession.access(ctx), "rig: the vault is locked")
        for ((case, list) in gates) for (gate in list) assertHandsBackNothing("$case, locked", BrowserTrustSeam.runGate(gate))
    }

    @Test
    fun afterASignOutOrAWipeTheGatesHandBackNothing() {
        val gates = cases().map { (case, form, _) -> case to gatesOf(case, answer(form)) }
        rig.signedOutSession()
        assertIs<ContentFillSession.Access.SignedOut>(ContentFillSession.access(ctx), "rig: nobody is signed in")
        for ((case, list) in gates) for (gate in list) assertHandsBackNothing("$case, signed out", BrowserTrustSeam.runGate(gate))
    }

    @Test
    fun withAnotherSessionOpenWhereTheItemIsNotTheGatesHandBackNothing() {
        val gates = cases().map { (case, form, _) -> case to gatesOf(case, answer(form)) }
        // The session the rows came from is gone (a wipe, a sign-out); another account's vault is open now, empty.
        rig.openVault()
        assertIs<ContentFillSession.Access.Open>(ContentFillSession.access(ctx), "rig: another vault is open")
        for ((case, list) in gates) for (gate in list) assertHandsBackNothing("$case, another session", BrowserTrustSeam.runGate(gate))
    }

    @Test
    fun theUnlocksResultForAVerifiedBrowserIsGatedTheSameWay() {
        // The "Unlock andvari" row's result for a verified browser keeps its rows with their values; the platform keeps
        // that result for the fill session as it keeps a direct answer. Its rows are guarded the same way: andvari's
        // own gate, no value of their own, and nothing handed back after a lock.
        // A trust rule that allows no installable browser leaves no case here (see browserCases).
        if (!browserVerified) return
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val gates = browserCases().map { (case, form, _) ->
            val c = "$case, after unlock"
            val r = BrowserTrustSeam.unlockResult(ctx, vault.content, form)
            val list = gatesOf(c, r)
            for ((i, d) in rig.datasets(r).withIndex()) {
                assertTrue(rig.values(d).all { it == null }, "$c: row $i hands values to the platform: ${rig.texts(d)}")
            }
            for (gate in list) {
                val component = assertNotNull(gate.component, "$c: the gate names its window")
                assertEquals(ctx.packageName, component.packageName, "$c: the gate is andvari's own window")
                val entry = manifest.substringAfter("android:name=\"${component.className}\"", "").substringBefore("/>")
                assertTrue(entry.contains("android:exported=\"false\""), "$c: only andvari can start the gate")
            }
            c to list
        }
        vault.api.lock()
        assertIs<ContentFillSession.Access.Locked>(ContentFillSession.access(ctx), "rig: the vault is locked")
        for ((case, list) in gates) for (gate in list) assertHandsBackNothing("$case, locked", BrowserTrustSeam.runGate(gate))
    }
}
