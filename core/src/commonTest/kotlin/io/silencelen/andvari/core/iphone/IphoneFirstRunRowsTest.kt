package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.JoinMode
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.launch
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The first screen's choices drawn as rows: the three ways in as equal choices in the design's order, the sign-in below
 * them, the resume of a request for the operator's help only where one waits, the create-account choice as the public
 * instance says, nothing pressable while the engine is busy, and each press acting on the screen as it stands at the tap.
 */
class IphoneFirstRunRowsTest {
    private val mark = "firstRun.mark"
    private val invite = "firstRun.invite"
    private val create = "firstRun.createAccount"
    private val ownServer = "firstRun.ownServer"
    private val gap = "firstRun.gap"
    private val signIn = "firstRun.signIn"
    private val resume = "firstRun.resumeHelp"

    private fun screenOf(b: RowsBed): KClass<*>? = b.api.snapshot.entry?.let { it::class }

    private fun ids(b: RowsBed, l: IphoneRowList): List<String> = b.all(l).map { it.id }

    private fun firstRun(b: RowsBed): EntryScreen.FirstRun = assertIs(b.api.snapshot.entry, "the bed: the first screen is on show")

    /** The world under the first screen changes, and the model is told of the snapshot that follows. */
    private fun change(b: RowsBed, what: () -> Unit) {
        what()
        b.api.fake.script.changed()
        b.m.onSnapshot(b.api.snapshot)
    }

    /** The words the row must show: the key's own text, and a mark of a placeholder only where the key itself has one. */
    private fun sameWords(expected: IphoneText, actual: IphoneText?, label: String) {
        assertNotNull(actual, "$label: has words")
        assertEquals(expected.shown(), actual.shown(), "$label: the key's own words")
        assertEquals(expected.isPlaceholder, actual.isPlaceholder, "$label: shown as a placeholder only where its key is one")
    }

    private fun placeholderOf(text: IphoneText?, label: String): IphonePlaceholder = assertIs<IphoneText.Ph>(text, label).placeholder

    /** Attack: the create-account choice drawn in a build that has no public instance. */
    @Test
    fun withoutAPublicInstanceThereIsNoCreateAccountChoice() {
        val with = RowsBed(FakeScene.FIRST_RUN)
        assertTrue(firstRun(with).offersPublicInstance, "the bed: this build has a public instance")
        assertTrue(create in ids(with, with.screens.rows), "the bed: the choice stands where there is one")

        val b = RowsBed(FakeScene.FIRST_RUN_NO_PUBLIC_INSTANCE)
        assertFalse(firstRun(b).offersPublicInstance, "the bed: no public instance")
        val l = b.screens.rows
        assertEquals(listOf(mark, invite, ownServer, gap, signIn), ids(b, l), "the Mark, the invite, the own server, a gap, the sign-in")
        val keys = b.all(l).filterIsInstance<IphoneRow.Press>().map { it.label.shown() }
        assertTrue(IphoneText.of(CopyKey.FIRST_CREATE_ACCOUNT).shown() !in keys, "no create-account words: $keys")
        b.crashes.none()
    }

    /** Attack: a full sign-up drawn pressable or in other words; a mode not known drawn as closed; links or closed drawn open. */
    @Test
    fun theCreateAccountChoiceSaysWhatThePublicInstanceSays() {
        val full = RowsBed(FakeScene.FIRST_RUN_SIGNUP_FULL)
        assertTrue(firstRun(full).signup.full, "the bed: sign-up is full")
        val f = full.row<IphoneRow.Press>(full.screens.rows, create)
        sameWords(IphoneText.of(CopyKey.FIRST_SIGNUP_FULL), f.label, "full")
        assertFalse(f.enabled, "full: disabled")
        sameWords(IphoneText.of(CopyKey.FIRST_CREATE_ACCOUNT_LINE), f.under, "full: the line under it")
        full.crashes.none()

        val unknown = RowsBed(FakeScene.FIRST_RUN_SIGNUP_NOT_KNOWN)
        assertEquals(JoinMode.NOT_KNOWN, firstRun(unknown).signup.mode, "the bed: the mode is not known")
        val ul = unknown.screens.rows
        val u = unknown.row<IphoneRow.Press>(ul, create)
        sameWords(IphoneText.of(CopyKey.FIRST_CREATE_ACCOUNT), u.label, "not known")
        assertTrue(u.enabled, "not known: enabled")
        sameWords(IphoneText.of(CopyKey.FIRST_CREATE_ACCOUNT_LINE), u.under, "not known: the line under it")
        val closedWords = setOf(IphonePlaceholder.FIRST_SIGNUP_CLOSED, IphonePlaceholder.FIRST_SIGNUP_CLOSED_LINE, IphonePlaceholder.FIRST_SIGNUP_INVITATION_ONLY, IphonePlaceholder.FIRST_SIGNUP_INVITATION_ONLY_LINE)
        for (p in unknown.all(ul).filterIsInstance<IphoneRow.Press>()) {
            assertTrue(p.enabled, "not known: ${p.id} enabled")
            assertTrue(p.label.shown() != IphoneText.of(CopyKey.FIRST_SIGNUP_FULL).shown(), "not known: ${p.id} does not say full")
            for (t in listOfNotNull(p.label, p.under)) assertTrue((t as? IphoneText.Ph)?.placeholder !in closedWords, "not known: ${p.id} does not say closed")
        }
        unknown.crashes.none()

        // The modes the design gives no wording for are drawn as the Android app draws them: disabled, in the iPhone's own lines.
        val modes = listOf(
            JoinMode.CLOSED to (IphonePlaceholder.FIRST_SIGNUP_CLOSED to IphonePlaceholder.FIRST_SIGNUP_CLOSED_LINE),
            JoinMode.INVITATION_ONLY to (IphonePlaceholder.FIRST_SIGNUP_INVITATION_ONLY to IphonePlaceholder.FIRST_SIGNUP_INVITATION_ONLY_LINE),
        )
        for ((mode, words) in modes) {
            val b = RowsBed(FakeScene.FIRST_RUN)
            change(b) { b.api.fake.script.publicInstance.mode = mode }
            assertEquals(mode, firstRun(b).signup.mode, "the bed: $mode")
            val p = b.row<IphoneRow.Press>(b.screens.rows, create)
            assertEquals(words.first, placeholderOf(p.label, "$mode: its label"), "$mode: its label")
            assertEquals(words.second, placeholderOf(p.under, "$mode: the line under it"), "$mode: the line under it")
            assertFalse(p.enabled, "$mode: disabled")
            b.crashes.none()
        }
    }

    /** Attack: a press drawn enabled while the engine is busy, or a tap kept from before the busy acts. */
    @Test
    fun nothingIsPressableWhileTheEngineIsBusy() {
        val cases = listOf(invite, create, ownServer, signIn).map { it to FakeScene.FIRST_RUN } + (resume to FakeScene.FIRST_RUN_HELP_WAITING)
        for ((id, scene) in cases) {
            val b = RowsBed(scene)
            val kept = b.row<IphoneRow.Press>(b.screens.rows, id)
            assertTrue(kept.enabled, "$id, the bed: enabled while the engine is not busy")
            b.api.fake.script.holdNext()
            b.crashes.scope.launch { b.api.fake.openAppLink("andvari://held") }
            assertTrue(b.api.snapshot.busy, "the bed: the engine is busy")
            val busy = b.screens.rows
            for (p in b.all(busy).filterIsInstance<IphoneRow.Press>()) assertFalse(p.enabled, "$scene: ${p.id} disabled while busy")
            val before = b.api.snapshot.entry
            kept.tap.press(emptyMap())
            assertSame(before, b.api.snapshot.entry, "$id: a tap kept from before the busy leaves the screen on show")
            b.crashes.none()
        }
    }

    /** Attack: a kept press acts with the screen object it was read with, or acts after the screen moved on. */
    @Test
    fun aKeptPressActsOnTheScreenAsItStandsAtTheTap() {
        for (id in listOf(invite, ownServer, signIn, create)) {
            val b = RowsBed(FakeScene.FIRST_RUN_SIGNUP_NOT_KNOWN)
            val old = firstRun(b)
            val kept = b.row<IphoneRow.Press>(b.screens.rows, id)
            change(b) { b.api.fake.script.publicStatusNotFetched = false }
            val newer = firstRun(b)
            assertNotSame(old, newer, "the bed: a newer first screen")

            val twin = RowsBed(FakeScene.FIRST_RUN_SIGNUP_NOT_KNOWN)
            change(twin) { twin.api.fake.script.publicStatusNotFetched = false }
            val a = twin.screens.actions
            val s = firstRun(twin)
            when (id) {
                invite -> a.openInviteEntry(s)
                ownServer -> a.openOwnServer(s)
                signIn -> a.openSignIn(s)
                else -> a.createAccountOnAndvari(s) { }
            }
            assertTrue(twin.api.snapshot.entry !== s, "$id, the bed: its call moves on from the newer screen")

            kept.tap.press(emptyMap())
            assertTrue(b.api.snapshot.entry !== newer, "$id: acted with the newer screen")
            assertEquals(screenOf(twin), screenOf(b), "$id: where its plain call leads")
            b.crashes.none()
        }

        val b = RowsBed(FakeScene.FIRST_RUN)
        val kept = b.row<IphoneRow.Press>(b.screens.rows, invite)
        b.screens.actions.openSignIn(firstRun(b))
        b.m.onSnapshot(b.api.snapshot)
        val choice = assertIs<EntryScreen.SignInChoice>(b.api.snapshot.entry, "the bed: the sign-in choice is on show")
        kept.tap.press(emptyMap())
        assertSame(choice, b.api.snapshot.entry, "a press kept from the first screen does nothing on another screen")
        b.crashes.none()
    }

    /** Attack: the choices out of order, of unequal style, one preselected, or a setup-link choice drawn on a phone. */
    @Test
    fun theChoicesStandInTheDesignsOrderInOneStyle() {
        val b = RowsBed(FakeScene.FIRST_RUN)
        assertFalse(b.api.snapshot.busy, "the bed: the engine is not busy")
        val l = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.m.placeOf(b.api.snapshot)), l.screenKey, "the screen's key")
        assertEquals(listOf(mark, invite, create, ownServer, gap, signIn), ids(b, l), "the Mark, the three choices, a gap, the sign-in")
        assertTrue(b.all(l).none { it is IphoneRow.Pick || it is IphoneRow.Tick }, "nothing is chosen in advance")
        val keys = listOf(invite to CopyKey.FIRST_SCAN_INVITE, create to CopyKey.FIRST_CREATE_ACCOUNT, ownServer to CopyKey.FIRST_OWN_SERVER)
        for ((i, pair) in keys.withIndex()) {
            val (id, key) = pair
            val p = assertIs<IphoneRow.Press>(l.rows[i + 1], id)
            assertEquals(id, p.id)
            sameWords(IphoneText.of(key), p.label, id)
            assertEquals(IphonePressStyle.CHOICE, p.style, "$id: one of the equal choices")
            assertTrue(p.enabled, "$id: enabled")
            assertFalse(p.busy, "$id: not busy")
            assertTrue(p.sends.isEmpty(), "$id: sends no typed text")
            assertFalse(p.returnsFile, "$id: makes no file")
        }
        assertNull(b.row<IphoneRow.Press>(l, invite).under, "the invite: no line under it")
        assertNull(b.row<IphoneRow.Press>(l, ownServer).under, "the own server: no line under it")
        sameWords(IphoneText.of(CopyKey.FIRST_CREATE_ACCOUNT_LINE), b.row<IphoneRow.Press>(l, create).under, "the line under create-account")
        assertIs<IphoneRow.Gap>(l.rows[4], "then a gap")
        val s = assertIs<IphoneRow.Press>(l.rows[5], "then the sign-in")
        sameWords(IphoneText.of(CopyKey.FIRST_SIGN_IN), s.label, "the sign-in")
        assertEquals(IphonePressStyle.QUIET, s.style, "the sign-in: as text, below the choices")
        assertTrue(s.enabled, "the sign-in: enabled")

        val moves = listOf(invite to EntryScreen.InviteEntry::class, ownServer to EntryScreen.OwnServer::class, signIn to EntryScreen.SignInChoice::class)
        for ((id, expected) in moves) {
            val each = RowsBed(FakeScene.FIRST_RUN)
            each.row<IphoneRow.Press>(each.screens.rows, id).tap.press(emptyMap())
            assertEquals(expected, screenOf(each), "$id: the screen its call leads to")
            each.crashes.none()
        }

        // A build that takes setup links (the desktop's) still draws no choice for one on the iPhone's rows.
        val crashes = Crashes()
        val api = FaultyEngine(FakeScenes.desktopAt(FakeScene.FIRST_RUN))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        assertTrue(assertIs<EntryScreen.FirstRun>(api.snapshot.entry).takesSetupLinks, "the bed: this build takes setup links")
        val desk = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        assertEquals(listOf(mark, invite, create, ownServer, gap, signIn), desk.map { it.id }, "the same choices, none for a setup link")
        crashes.none()
        b.crashes.none()
    }

    /** Attack: the resume drawn where no request waits, missing where one does, or reaching another call. */
    @Test
    fun theResumeStandsOnlyWhereARequestWaits() {
        val none = RowsBed(FakeScene.FIRST_RUN)
        assertFalse(firstRun(none).operatorHelpWaiting, "the bed: no request waits")
        assertTrue(resume !in ids(none, none.screens.rows), "no resume without a request")

        val b = RowsBed(FakeScene.FIRST_RUN_HELP_WAITING)
        assertTrue(firstRun(b).operatorHelpWaiting, "the bed: a request waits")
        val l = b.screens.rows
        assertEquals(listOf(mark, invite, create, ownServer, gap, signIn, resume), ids(b, l), "the resume last, after the sign-in")
        val r = b.row<IphoneRow.Press>(l, resume)
        assertEquals(IphonePlaceholder.RESUME_OPERATOR_HELP, placeholderOf(r.label, "the resume"), "the resume's line")
        assertEquals(IphonePressStyle.QUIET, r.style, "the resume: as text")
        assertTrue(r.enabled, "the resume: enabled")

        val twin = RowsBed(FakeScene.FIRST_RUN_HELP_WAITING)
        twin.screens.actions.resumeOperatorHelp(firstRun(twin)) { }
        r.tap.press(emptyMap())
        assertEquals(screenOf(twin), screenOf(b), "the resume: where its plain call leads")
        assertTrue(screenOf(b) != EntryScreen.FirstRun::class, "the bed: the resume moves on")
        b.crashes.none()
    }

    /** Attack: the frame after the first screen's own rows, or a change of what another screen draws. */
    @Test
    fun theFrameStandsFirstAndEveryOtherScreenIsAsBefore() {
        val b = RowsBed(FakeScene.FIRST_RUN)
        val own = ids(b, b.screens.rows)
        assertTrue(own.none { it.startsWith("frame.") }, "the bed: nothing above it yet: $own")
        b.m.fault(null)
        val all = ids(b, b.screens.rows)
        val frame = all.take(all.size - own.size)
        assertTrue(frame.isNotEmpty() && frame.all { it.startsWith("frame.") }, "the frame's rows first: $all")
        assertEquals(own, all.drop(frame.size), "then the screen's own, as they were")
        b.crashes.none()

        val built = mapOf<KClass<*>, List<String>>(
            EntryScreen.SignInChoice::class to listOf("signInChoice.mark", "signInChoice.title", "signInChoice.link", "signInChoice.password", "signInChoice.forgot", "signInChoice.gap", "signInChoice.back"),
            EntryScreen.Forgot::class to listOf("forgot.mark", "forgot.title", "forgot.kit", "forgot.operator", "forgot.gap", "forgot.back"),
            EntryScreen.LinkRequired::class to listOf("linkRequired.mark", "linkRequired.title", "linkRequired.body", "linkRequired.gap", "linkRequired.link", "linkRequired.cancel"),
        )
        var firstRuns = 0
        for (scene in FakeScene.entries) {
            val each = RowsBed(scene)
            val s = each.api.snapshot
            val place = each.m.placeOf(s)
            val l = each.screens.rows
            assertEquals(keyWithVault(each.screens.form, place, s, l), l.screenKey, "$scene: its key")
            val shown = place.screen
            when {
                shown == EntryScreen.FirstRun::class -> {
                    firstRuns++
                    val all = ids(each, l)
                    // Old data still on the device: its first notice stands first, above the first screen's rows.
                    val notice = all.takeWhile { it.startsWith("frame.oldData.") }
                    assertEquals(if (scene == FakeScene.OLD_DATA_LEFT) 4 else 0, notice.size, "$scene: the notice of old data: $all")
                    val got = all.drop(notice.size)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("firstRun.") }, "$scene: the first screen's rows: $got")
                }
                shown != null && shown in built -> assertEquals(built[shown], ids(each, l), "$scene: as before")
                shown == EntryScreen.SignInServer::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("signInServer.") }, "$scene: the server choice's rows: $got")
                }
                shown == EntryScreen.OwnServer::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("ownServer.") }, "$scene: the own server's rows: $got")
                }
                shown == EntryScreen.SignIn::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("signIn.") }, "$scene: the sign-in's rows: $got")
                }
                shown == EntryScreen.TrustGate::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("trustGate.") }, "$scene: the gate's rows: $got")
                }
                shown == EntryScreen.Server::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("server.") }, "$scene: the server's rows: $got")
                }
                shown == EntryScreen.AddressMismatch::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("addressMismatch.") }, "$scene: the mismatch's rows: $got")
                }
                shown == EntryScreen.JoinInvite::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("joinInvite.") }, "$scene: the rows of an invitation without an account: $got")
                }
                shown == EntryScreen.SignUpEmail::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("signUpEmail.") }, "$scene: the rows of sign-up's first step: $got")
                }
                shown == EntryScreen.SignUpCode::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("signUpCode.") }, "$scene: the rows of sign-up's code step: $got")
                }
                shown == EntryScreen.NotTakingAccounts::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("notTaking.") }, "$scene: the rows of a server taking no accounts: $got")
                }
                s.entry.let { it is EntryScreen.ServerChanged && IphoneServerRows.serverChangedDrawn(it) } -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("serverChanged.") }, "$scene: the changed server's rows: $got")
                }
                shown == EntryScreen.LinkDeviceWaiting::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("linkWaiting.") }, "$scene: the waiting link's rows: $got")
                }
                shown == EntryScreen.LinkDeviceEntry::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("linkEntry.") }, "$scene: the link entry's rows: $got")
                }
                shown == EntryScreen.LinkDeviceCode::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("linkCode.") }, "$scene: the link code's rows: $got")
                }
                shown == EntryScreen.InviteEntry::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("inviteEntry.") }, "$scene: the invitation entry's rows: $got")
                }
                shown == EntryScreen.LinkDevicePassword::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("linkPassword.") }, "$scene: the link password's rows: $got")
                }
                shown == EntryScreen.KitEntry::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("kitEntry.") }, "$scene: the kit entry's rows: $got")
                }
                shown == EntryScreen.KitRecover::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("kitRecover.") }, "$scene: the kit recovery's rows: $got")
                }
                shown == EntryScreen.ReplacePassword::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("replacePassword.") }, "$scene: the new master password's rows: $got")
                }
                shown == EntryScreen.AskOperator::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("askOperator.") }, "$scene: the operator's help's rows: $got")
                }
                shown == EntryScreen.OperatorHelp::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("operatorHelp.") }, "$scene: the request's rows: $got")
                }
                shown == EntryScreen.CheckAccount::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("checkAccount.") }, "$scene: the check's rows: $got")
                }
                shown == EntryScreen.LinkDeviceEnded::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("linkEnded.") }, "$scene: the ended link's rows: $got")
                }
                shown == EntryScreen.RecoveryWarning::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("recoveryWarning.") }, "$scene: the warning's rows: $got")
                }
                shown == EntryScreen.CreateAccount::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("createAccount.") }, "$scene: the new account's rows: $got")
                }
                shown == io.silencelen.andvari.core.app.LockedScreen::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith("lock.") }, "$scene: the lock screen's rows: $got")
                }
                shown == EntryScreen.Kit::class -> {
                    val got = ids(each, l)
                    assertTrue(got.isNotEmpty() && got.all { it.startsWith(IphoneKitRows.ENTRY) }, "$scene: the kit's rows: $got")
                }
                drawsOpenVault(place, s) -> assertOpenVaultRows(l, scene)
                else -> {
                    val line = assertIs<IphoneRow.Line>(l.rows.single(), "$scene: one line")
                    assertEquals("notDrawn." + (place.screen?.simpleName ?: "none"), line.id, "$scene: its id")
                    assertEquals(IphonePlaceholder.SCREEN_NOT_DRAWN, placeholderOf(line.text, "$scene"), "$scene: the line that says so")
                }
            }
            each.crashes.none()
        }
        assertTrue(firstRuns > 1, "the bed: first screens were seen")
    }
}
