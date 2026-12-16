package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.launch
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The sign-in choice ("Already have an account? Sign in") drawn as rows: what the phone's screen draws, in its order and
 * with its words, each press reaching the plain call the phone's button makes, nothing pressable while the engine is
 * busy, and every other screen still drawn as the one line that says it is not drawn yet.
 */
class IphoneSignInChoiceRowsTest {
    private val link = "signInChoice.link"
    private val signIn = "signInChoice.password"
    private val forgot = "signInChoice.forgot"
    private val back = "signInChoice.back"

    /** A model on the first screen, moved to the sign-in choice as a person gets there, so that back has somewhere to go. */
    private fun choice(): RowsBed = RowsBed(FakeScene.FIRST_RUN).also { b ->
        b.screens.actions.openSignIn(assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry))
        b.m.onSnapshot(b.api.snapshot)
        assertIs<EntryScreen.SignInChoice>(b.api.snapshot.entry, "the bed: the sign-in choice is on show")
    }

    private fun screenOf(b: RowsBed): KClass<*>? = b.api.snapshot.entry?.let { it::class }

    private fun press(b: RowsBed, list: IphoneRowList, id: String) = b.row<IphoneRow.Press>(list, id).tap.press(emptyMap())

    /** The words the row must show: the key's own text, and a mark of a placeholder only where the key itself has one. */
    private fun sameWords(expected: IphoneText, actual: IphoneText, label: String) {
        assertEquals(expected.shown(), actual.shown(), "$label: the key's own words")
        assertEquals(expected.isPlaceholder, actual.isPlaceholder, "$label: shown as a placeholder only where its key is one")
    }

    /** Attack: a row missing, out of the phone's order, in another style, with other words, disabled, or two rows under one id. */
    @Test
    fun theListIsThePhonesScreenInItsOrder() {
        val b = RowsBed(FakeScene.SIGN_IN_CHOICE)
        assertFalse(b.api.snapshot.busy, "the bed: the engine is not busy")
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.m.placeOf(b.api.snapshot)), l.screenKey, "the screen's key")
        assertFalse(l.centred, "the rows stand at the top, as the phone's column does")
        assertFalse(l.backRefused, "the screen can be left")
        assertFalse(l.keepAwake, "the screen keeps nothing awake")
        val rows = l.rows
        assertEquals(7, rows.size, "the Mark, title, three presses, gap, back: ${rows.map { it.id }}")
        val ids = b.all(l).map { it.id }
        assertEquals(ids.size, ids.toSet().size, "no two rows share an id: $ids")
        assertTrue(ids.all { it.startsWith("signInChoice.") }, "every id names the screen: $ids")

        assertEquals("signInChoice.mark", assertIs<IphoneRow.Mark>(rows[0], "first: the Mark").id)
        val title = assertIs<IphoneRow.Title>(rows[1], "then the title")
        sameWords(IphoneText.of(CopyKey.FIRST_SIGN_IN), title.text, "the title")
        assertFalse(title.small, "the phone's large title")

        val keys = listOf(link to CopyKey.SIGN_IN_LINK_DEVICE, signIn to CopyKey.SIGN_IN_PASSWORD, forgot to CopyKey.SIGN_IN_FORGOT)
        keys.forEachIndexed { i, (id, key) ->
            val p = assertIs<IphoneRow.Press>(rows[2 + i], "press ${i + 1}")
            assertEquals(id, p.id, "press ${i + 1}")
            sameWords(IphoneText.of(key), p.label, id)
            assertEquals(IphonePressStyle.SECOND, p.style, "$id: the phone's second button")
            assertTrue(p.enabled, "$id: enabled while the engine is not busy")
            assertFalse(p.busy, "$id: not busy")
            assertNull(p.under, "$id: no line under it")
            assertTrue(p.sends.isEmpty(), "$id: sends no typed text")
            assertFalse(p.returnsFile, "$id: makes no file")
        }
        assertIs<IphoneRow.Gap>(rows[5], "then a gap")
        val b5 = assertIs<IphoneRow.Back>(rows[6], "last: the back")
        assertEquals(back, b5.id)
        sameWords(IphoneText.ph(IphonePlaceholder.BACK), b5.label, "the back")
        assertTrue(b5.enabled, "the back is enabled while the engine is not busy")
        assertTrue(rows.none { it is IphoneRow.Line }, "the screen says no line")
        b.crashes.none()
    }

    /** Attack: a press reaches another call than its own, or none, or the back goes nowhere. */
    @Test
    fun eachPressMakesItsOwnCall() {
        fun after(call: (IphoneActions, EntryScreen.SignInChoice) -> Unit): KClass<*>? = choice().let { twin ->
            call(twin.screens.actions, assertIs(twin.api.snapshot.entry))
            screenOf(twin)
        }
        val cases = listOf(
            link to after { a, s -> a.openLinkDevice(s) },
            signIn to after { a, s -> a.openPasswordSignIn(s) },
            forgot to after { a, s -> a.openForgot(s) },
        )
        assertEquals(EntryScreen.Forgot::class, cases[2].second, "the bed: forgot leads to the forgotten password")
        assertEquals(3, cases.map { it.second }.toSet().size, "the bed: the three calls lead to three screens: $cases")
        for ((id, expected) in cases) {
            val b = choice()
            press(b, b.screens.rows, id)
            assertEquals(expected, screenOf(b), "$id: the screen its call leads to")
            b.crashes.none()
        }
        val b = choice()
        b.row<IphoneRow.Back>(b.screens.rows, back).tap.press(emptyMap())
        assertEquals(EntryScreen.FirstRun::class, screenOf(b), "back: the screen before")
        b.crashes.none()
    }

    /** Attack: a press or the back drawn enabled while the engine is busy, or a tap kept from before the busy acts. */
    @Test
    fun nothingIsPressableWhileTheEngineIsBusy() {
        for (id in listOf(link, signIn, forgot, back)) {
            val b = RowsBed(FakeScene.SIGN_IN_CHOICE)
            val kept = b.all(b.screens.rows).single { it.id == id }
            // An intent that the engine holds midway: the snapshot is busy, on the same screen.
            b.api.fake.script.holdNext()
            b.crashes.scope.launch { b.api.fake.openAppLink("andvari://held") }
            assertTrue(b.api.snapshot.busy, "the bed: the engine is busy")
            val busy = b.screens.rows
            for (p in b.all(busy).filterIsInstance<IphoneRow.Press>()) assertFalse(p.enabled, "${p.id}: disabled while busy")
            assertFalse(b.row<IphoneRow.Back>(busy, back).enabled, "the back: disabled while busy")
            val before = b.api.snapshot.entry
            when (kept) {
                is IphoneRow.Press -> kept.tap.press(emptyMap())
                is IphoneRow.Back -> kept.tap.press(emptyMap())
                else -> error("$id is not a tap")
            }
            assertSame(before, b.api.snapshot.entry, "$id: a tap kept from before the busy leaves the screen on show")
            b.crashes.none()
        }
    }

    /** Attack: a press kept from the sign-in choice still acts after the screen moved on. */
    @Test
    fun aKeptPressDoesNothingOnAnotherScreen() {
        val b = choice()
        val l = b.screens.rows
        val kept = b.row<IphoneRow.Press>(l, signIn)
        press(b, l, forgot)
        assertIs<EntryScreen.Forgot>(b.api.snapshot.entry, "the bed: the forgotten password is on show")
        kept.tap.press(emptyMap())
        assertIs<EntryScreen.Forgot>(b.api.snapshot.entry, "the kept press leaves the forgotten password on show")
        b.crashes.none()
    }

    /** Attack: drawing the sign-in choice changes what another screen draws. */
    @Test
    fun everyOtherScreenStaysTheLineThatSaysItIsNotDrawn() {
        val phases = HashSet<AppPhase>()
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val s = b.api.snapshot
            // The forgotten password, the first screen and the server choice are drawn as their own rows too
            // (IphoneForgotRowsTest, IphoneFirstRunRowsTest, IphoneSignInServerRowsTest), and so is the sign-in, its password
            // and its two-step code (IphoneSignInRowsTest, IphoneSignInCodeRowsTest), and the screen that asks for a link
            // (IphoneLinkRequiredRowsTest), and the Trust Gate (IphoneTrustGateRowsTest), and "Use your own server"
            // (IphoneOwnServerRowsTest), and the server the app is connected to (IphoneServerScreenRowsTest), and the
            // address that served a card made for another address (IphoneAddressMismatchRowsTest), and the server an
            // invitation led to that takes no new accounts (IphoneNotTakingAccountsRowsTest), and the claimed device link
            // waiting for the other device (IphoneLinkWaitingRowsTest), and the screen that takes a device link
            // (IphoneLinkEntryRowsTest), and the digits of a device link (IphoneLinkCodeRowsTest), and the screen that
            // takes an invitation (IphoneInviteEntryRowsTest), and the master password of a device link
            // (IphoneLinkPasswordRowsTest), and the server an invitation led to where the person has no account yet
            // (IphoneJoinInviteRowsTest), and the code step of sign-up (IphoneSignUpCodeRowsTest), and the screen that
            // takes a recovery kit (IphoneKitEntryRowsTest), and a device link that ended (IphoneLinkEndedRowsTest), and
            // the warning before the operator's recovery (IphoneRecoveryWarningRowsTest), and the new account's form
            // (IphoneCreateAccountRowsTest), and the screen before a kit recovers its account (IphoneKitRecoverRowsTest),
            // and the new master password after a recovery (IphoneReplacePasswordRowsTest), and the screen that asks the
            // operator for help (IphoneAskOperatorRowsTest), and the request for that help on its plain way
            // (IphoneOperatorHelpRowsTest), and the check of the account a recovery delivered (IphoneCheckAccountRowsTest),
            // and the lock screen (IphoneLockRowsTest).
            if (s.phase == AppPhase.LOCKED) continue
            if (s.entry is EntryScreen.KitEntry || s.entry is EntryScreen.LinkDeviceEnded || s.entry is EntryScreen.RecoveryWarning) continue
            if (s.entry is EntryScreen.CreateAccount || s.entry is EntryScreen.KitRecover || s.entry is EntryScreen.ReplacePassword) continue
            if (s.entry is EntryScreen.AskOperator || s.entry is EntryScreen.OperatorHelp || s.entry is EntryScreen.CheckAccount || s.entry is EntryScreen.Kit) continue
            if (s.entry is EntryScreen.LinkDeviceCode || s.entry is EntryScreen.InviteEntry || s.entry is EntryScreen.LinkDevicePassword) continue
            if (s.entry is EntryScreen.JoinInvite || s.entry is EntryScreen.SignUpEmail || s.entry is EntryScreen.SignUpCode) continue
            if (s.entry is EntryScreen.SignInChoice || s.entry is EntryScreen.Forgot || s.entry is EntryScreen.FirstRun || s.entry is EntryScreen.SignInServer) continue
            if (s.entry is EntryScreen.SignIn || s.entry is EntryScreen.LinkRequired || s.entry is EntryScreen.TrustGate) continue
            if (s.entry is EntryScreen.OwnServer || s.entry is EntryScreen.Server || s.entry is EntryScreen.AddressMismatch) continue
            if (s.entry.let { it is EntryScreen.ServerChanged && IphoneServerRows.serverChangedDrawn(it) }) continue
            if (s.entry is EntryScreen.NotTakingAccounts || s.entry is EntryScreen.LinkDeviceWaiting || s.entry is EntryScreen.LinkDeviceEntry) continue
            phases += s.phase
            val place = b.m.placeOf(s)
            val l = b.screens.rows
            assertEquals(keyWithVault(b.screens.form, place, s, l), l.screenKey, "$scene: its key")
            if (drawsOpenVault(place, s)) {
                assertOpenVaultRows(l, scene)
                b.crashes.none()
                continue
            }
            val line = assertIs<IphoneRow.Line>(l.rows.single(), "$scene: one line")
            assertEquals("notDrawn." + (place.screen?.simpleName ?: "none"), line.id, "$scene: its id")
            assertEquals(IphoneLineLook.QUIET, line.look, "$scene: quiet")
            assertEquals(IphonePlaceholder.SCREEN_NOT_DRAWN, assertIs<IphoneText.Ph>(line.text).placeholder, "$scene: the line that says so")
            b.crashes.none()
        }
        // The kit's screens were the last of the journey not drawn: only the open vault's phase is left.
        assertTrue(AppPhase.UNLOCKED in phases, "the bed: every phase not drawn was seen: $phases")
    }

    /** Attack: a press whose call faults is left busy, lets the fault out, or says it otherwise than the plain call. */
    @Test
    fun aPressWhoseCallFaultsEndsAndSaysItAsThePlainCall() {
        val toChoice = FaultRow("rows.signInChoice", FakeScene.FIRST_RUN, setUp = { b ->
            b.actions.openSignIn(b.entry())
            b.seen()
        }) { _ -> { _ -> } }
        val calls = listOf<Pair<String, (IphoneActions, EntryScreen.SignInChoice) -> Unit>>(
            link to { a, s -> a.openLinkDevice(s) },
            signIn to { a, s -> a.openPasswordSignIn(s) },
            forgot to { a, s -> a.openForgot(s) },
            back to { a, _ -> a.back() },
        )
        for ((id, plain) in calls) {
            val twin = FaultBed(toChoice)
            twin.api.membersThrow = true
            plain(twin.actions, twin.entry())

            val b = FaultBed(toChoice)
            val l = b.screens.rows
            b.api.membersThrow = true
            val askedBefore = b.api.asked.size
            val thrown = runCatching {
                when (val r = b.all(l).single { it.id == id }) {
                    is IphoneRow.Press -> r.tap.press(emptyMap())
                    is IphoneRow.Back -> r.tap.press(emptyMap())
                    else -> error("$id is not a tap")
                }
            }.exceptionOrNull()
            assertNull(thrown, "$id: the press lets no fault out")
            assertEquals(twin.api.asked.drop(askedBefore), b.api.asked.drop(askedBefore), "$id: the engine was asked as by the plain call")
            assertTrue(b.api.asked.size > askedBefore, "$id: the engine was asked")
            assertEquals(twin.faultsSaid.map { it.line }, b.faultsSaid.map { it.line }, "$id: said as the plain call says it")
            assertEquals(twin.place(), b.place(), "$id: where the plain call leaves the journey")
            b.crashes.none()

            assertFalse(b.api.snapshot.busy, "$id: the engine is not left busy")
            val after = b.screens.rows
            for (p in b.all(after).filterIsInstance<IphoneRow.Press>()) {
                assertFalse(p.busy, "$id: ${p.id} is not left busy")
                assertTrue(p.enabled, "$id: ${p.id} can be pressed again")
            }
            assertTrue(b.row<IphoneRow.Back>(after, back).enabled, "$id: the back can be pressed again")
            b.crashes.none()
        }
    }

    private fun FaultBed.all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    private inline fun <reified T : IphoneRow> FaultBed.row(list: IphoneRowList, id: String): T = assertIs<T>(all(list).single { it.id == id }, id)
}
