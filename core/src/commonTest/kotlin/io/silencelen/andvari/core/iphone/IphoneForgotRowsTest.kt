package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ServerPurpose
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
 * The forgotten password ("Forgot your master password?") drawn as rows: what the phone's screen draws, in its order and
 * with its words, each press reaching the plain call the phone's button makes, nothing pressable while the engine is
 * busy, and every other screen still drawn as before.
 */
class IphoneForgotRowsTest {
    private val kit = "forgot.kit"
    private val operator = "forgot.operator"
    private val back = "forgot.back"

    /** A model on the first screen, moved through the sign-in choice to the forgotten password as a person gets there. */
    private fun forgot(): RowsBed = RowsBed(FakeScene.FIRST_RUN).also { b ->
        b.screens.actions.openSignIn(assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry))
        b.m.onSnapshot(b.api.snapshot)
        b.screens.actions.openForgot(assertIs<EntryScreen.SignInChoice>(b.api.snapshot.entry))
        b.m.onSnapshot(b.api.snapshot)
        assertIs<EntryScreen.Forgot>(b.api.snapshot.entry, "the bed: the forgotten password is on show")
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
        for (b in listOf(RowsBed(FakeScene.FORGOT), forgot())) {
            assertIs<EntryScreen.Forgot>(b.api.snapshot.entry, "the bed: the forgotten password is on show")
            assertFalse(b.api.snapshot.busy, "the bed: the engine is not busy")
            val l = b.screens.rows
            assertEquals(IphoneScreenRows.keyOf(b.m.placeOf(b.api.snapshot)), l.screenKey, "the screen's key")
            assertFalse(l.centred, "the rows stand at the top, as the phone's column does")
            assertFalse(l.backRefused, "the screen can be left")
            assertFalse(l.keepAwake, "the screen keeps nothing awake")
            val rows = l.rows
            assertEquals(6, rows.size, "the Mark, title, two presses, gap, back: ${rows.map { it.id }}")
            val ids = b.all(l).map { it.id }
            assertEquals(ids.size, ids.toSet().size, "no two rows share an id: $ids")
            assertTrue(ids.all { it.startsWith("forgot.") }, "every id names the screen: $ids")

            assertEquals("forgot.mark", assertIs<IphoneRow.Mark>(rows[0], "first: the Mark").id)
            val title = assertIs<IphoneRow.Title>(rows[1], "then the title")
            sameWords(IphoneText.of(CopyKey.SIGN_IN_FORGOT), title.text, "the title")
            assertFalse(title.small, "the phone's large title")

            val keys = listOf(kit to CopyKey.SIGN_IN_SCAN_KIT, operator to CopyKey.LOST_PASSWORD_AND_KIT)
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
            assertIs<IphoneRow.Gap>(rows[4], "then a gap")
            val b4 = assertIs<IphoneRow.Back>(rows[5], "last: the back")
            assertEquals(back, b4.id)
            sameWords(IphoneText.ph(IphonePlaceholder.BACK), b4.label, "the back")
            assertTrue(b4.enabled, "the back is enabled while the engine is not busy")
            assertTrue(rows.none { it is IphoneRow.Line }, "the screen says no line")
            b.crashes.none()
        }
    }

    /** Attack: a press reaches another call than its own, or none, or the back goes nowhere. */
    @Test
    fun eachPressMakesItsOwnCall() {
        fun after(call: (IphoneActions, EntryScreen.Forgot) -> Unit): RowsBed = forgot().also { twin ->
            call(twin.screens.actions, assertIs(twin.api.snapshot.entry))
        }
        val byKit = after { a, s -> a.openKitEntry(s) }
        val byOperator = after { a, s -> a.openAskOperator(s) }
        assertEquals(EntryScreen.KitEntry::class, screenOf(byKit), "the bed: the kit's call leads to the kit's entry")
        val server = assertIs<EntryScreen.SignInServer>(byOperator.api.snapshot.entry, "the bed: the operator's call leads to the server choice")
        assertEquals(ServerPurpose.ASK_OPERATOR, server.purpose, "the bed: a server choice for the operator's help")

        fun purposeOf(b: RowsBed): ServerPurpose? = (b.api.snapshot.entry as? EntryScreen.SignInServer)?.purpose
        for ((id, twin, member) in listOf(Triple(kit, byKit, "openKitEntry"), Triple(operator, byOperator, "openAskOperator"))) {
            val b = forgot()
            val askedBefore = b.api.asked.size
            press(b, b.screens.rows, id)
            assertEquals(screenOf(twin), screenOf(b), "$id: the screen its call leads to")
            assertEquals(purposeOf(twin), purposeOf(b), "$id: for the purpose its call gives")
            assertEquals(listOf(member), b.api.asked.drop(askedBefore), "$id: the engine's own call, once")
            b.crashes.none()
        }
        val b = forgot()
        b.row<IphoneRow.Back>(b.screens.rows, back).tap.press(emptyMap())
        assertEquals(EntryScreen.SignInChoice::class, screenOf(b), "back: the sign-in choice")
        b.crashes.none()
    }

    /** Attack: a press or the back drawn enabled while the engine is busy, or a tap kept from before the busy acts. */
    @Test
    fun nothingIsPressableWhileTheEngineIsBusy() {
        for (id in listOf(kit, operator, back)) {
            val b = RowsBed(FakeScene.FORGOT)
            val kept = b.all(b.screens.rows).single { it.id == id }
            when (kept) {
                is IphoneRow.Press -> assertTrue(kept.enabled, "the bed: $id was drawn enabled")
                is IphoneRow.Back -> assertTrue(kept.enabled, "the bed: $id was drawn enabled")
                else -> error("$id is not a tap")
            }
            // An intent that the engine holds midway: the snapshot is busy, on the same screen.
            b.api.fake.script.holdNext()
            b.crashes.scope.launch { b.api.fake.openAppLink("andvari://held") }
            assertTrue(b.api.snapshot.busy, "the bed: the engine is busy")
            assertIs<EntryScreen.Forgot>(b.api.snapshot.entry, "the bed: still the forgotten password")
            val busy = b.screens.rows
            val presses = b.all(busy).filterIsInstance<IphoneRow.Press>()
            assertEquals(listOf(kit, operator), presses.map { it.id }, "both presses are still drawn while busy")
            for (p in presses) assertFalse(p.enabled, "${p.id}: disabled while busy")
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

    /** Attack: a press kept from the forgotten password still acts after the screen moved on. */
    @Test
    fun aKeptPressDoesNothingOnAnotherScreen() {
        val b = forgot()
        val l = b.screens.rows
        val kept = b.row<IphoneRow.Press>(l, operator)
        press(b, l, kit)
        val onShow = assertIs<EntryScreen.KitEntry>(b.api.snapshot.entry, "the bed: the kit's entry is on show")
        kept.tap.press(emptyMap())
        assertSame(onShow, b.api.snapshot.entry, "the kept press leaves the kit's entry on show")
        b.crashes.none()
    }

    /** Attack: drawing the forgotten password changes the sign-in choice's list or what another screen draws. */
    @Test
    fun theSignInChoiceAndEveryOtherScreenStayAsBefore() {
        val choice = RowsBed(FakeScene.SIGN_IN_CHOICE)
        assertEquals(
            listOf("signInChoice.mark", "signInChoice.title", "signInChoice.link", "signInChoice.password", "signInChoice.forgot", "signInChoice.gap", "signInChoice.back"),
            choice.screens.rows.rows.map { it.id },
            "the sign-in choice's rows, in their order",
        )
        choice.crashes.none()

        val phases = HashSet<AppPhase>()
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val s = b.api.snapshot
            if (s.entry is EntryScreen.SignInChoice || s.entry is EntryScreen.Forgot || s.entry is EntryScreen.FirstRun || s.entry is EntryScreen.SignInServer) continue
            if (s.entry is EntryScreen.SignIn || s.entry is EntryScreen.LinkRequired || s.entry is EntryScreen.TrustGate) continue
            if (s.entry is EntryScreen.OwnServer || s.entry is EntryScreen.Server || s.entry is EntryScreen.AddressMismatch) continue
            if (s.entry.let { it is EntryScreen.ServerChanged && IphoneServerRows.serverChangedDrawn(it) }) continue
            if (s.entry is EntryScreen.NotTakingAccounts || s.entry is EntryScreen.LinkDeviceWaiting || s.entry is EntryScreen.LinkDeviceEntry) continue
            if (s.entry is EntryScreen.LinkDeviceCode || s.entry is EntryScreen.InviteEntry || s.entry is EntryScreen.LinkDevicePassword) continue
            if (s.entry is EntryScreen.JoinInvite || s.entry is EntryScreen.SignUpEmail || s.entry is EntryScreen.SignUpCode) continue
            if (s.entry is EntryScreen.KitEntry || s.entry is EntryScreen.LinkDeviceEnded || s.entry is EntryScreen.RecoveryWarning) continue
            if (s.entry is EntryScreen.CreateAccount || s.entry is EntryScreen.KitRecover || s.entry is EntryScreen.ReplacePassword) continue
            if (s.entry is EntryScreen.AskOperator || s.entry is EntryScreen.OperatorHelp || s.entry is EntryScreen.CheckAccount || s.entry is EntryScreen.Kit) continue
            if (s.phase == AppPhase.LOCKED) continue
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
        val toForgot = FaultRow("rows.forgot", FakeScene.FIRST_RUN, setUp = { b ->
            b.actions.openSignIn(b.entry())
            b.seen()
            b.actions.openForgot(b.entry())
            b.seen()
        }) { _ -> { _ -> } }
        val calls = listOf<Pair<String, (IphoneActions, EntryScreen.Forgot) -> Unit>>(
            kit to { a, s -> a.openKitEntry(s) },
            operator to { a, s -> a.openAskOperator(s) },
            back to { a, _ -> a.back() },
        )
        for ((id, plain) in calls) {
            val twin = FaultBed(toForgot)
            twin.api.membersThrow = true
            plain(twin.actions, twin.entry())

            val b = FaultBed(toForgot)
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
