package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.RecoveryQuestion
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** One request to make an account: the screen it was asked for and what the input held. */
private class CreateAsked(val screen: EntryScreen.CreateAccount, val email: String, val name: String, val typed: String, val ticked: Boolean)

/** The engine's fake, keeping each request to make an account; it may hold the call open, answer in the fake's place, or fail. */
private class CreateRecorder(val inner: FaultyEngine) : AppApi by inner {
    val asked = ArrayList<CreateAsked>()
    var hold: CompletableDeferred<Unit>? = null
    var reply: CreateAccountResult? = null
    var fault = false

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun createAccount(screen: EntryScreen.CreateAccount, input: NewAccountInput): CreateAccountResult {
            asked += CreateAsked(screen, input.email, input.displayName, input.password, input.ageConfirmed)
            hold?.await()
            if (fault) throw IllegalStateException("the engine call failed")
            return reply ?: inner.entry.createAccount(screen, input)
        }
    }
}

/** The iPhone's model and screens over the new account's form. */
private class CreateBed(scene: FakeScene = FakeScene.CREATE_ACCOUNT) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = CreateRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun shown(): EntryScreen.CreateAccount = assertIs(api.snapshot.entry, "the bed: the new account's form is on show")

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** The rows of a screen made from the shown one with the given parts, under [key]. */
    fun made(
        fixed: String? = null,
        invitedBy: String? = null,
        age: Boolean = true,
        recovery: RecoveryQuestion? = null,
        busy: Boolean = false,
    ): Pair<EntryScreen.CreateAccount, IphoneRowList> {
        val s = api.snapshot
        val on = shown()
        val key = screens.rows.screenKey
        val screen = EntryScreen.CreateAccount(assertNotNull(on.flow, "the bed: a journey"), on.via, on.instance, fixed, invitedBy, age, recovery, on.whoCanRecover)
        val snap = AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, busy)
        return screen to IphoneEntryRows.createAccount(screens.form, key, { snap }, screens.actions)
    }

    /** What Swift hands at a press: the address and the two passwords (the name is the form's echo). */
    fun typed(first: String, second: String, email: String = ADDRESS): Map<String, String> =
        mapOf(EMAIL to email, NEW to first, AGAIN to second)

    companion object {
        const val PREFIX = "createAccount."
        const val INSTANCE = "createAccount.instance"
        const val ORIGIN = "createAccount.origin"
        const val SELF_NAMED = "createAccount.selfNamed"
        const val INVITED_BY = "createAccount.invitedBy"
        const val FIXED_EMAIL = "createAccount.fixedEmail"
        const val EMAIL = "createAccount.email"
        const val NAME = "createAccount.name"
        const val NAME_UNDER = "createAccount.nameUnder"
        const val NEW = "createAccount.new"
        const val AGAIN = "createAccount.again"
        const val AGE = "createAccount.age"
        const val FIELDS_GAP = "createAccount.fieldsGap"
        const val KIT_ONLY = "createAccount.kitOnly"
        const val KIT_ONLY_GAP = "createAccount.kitOnlyGap"
        const val CREATE = "createAccount.create"
        const val GAP = "createAccount.gap"
        const val BACK = "createAccount.back"
        const val ADDRESS = "  ada@example.com "
        const val NAME_TYPED = "  Ada Lovelace  "
        const val FIXED = "fixed@example.com"
    }
}

/**
 * The new account's form drawn as rows: the server, the person who sent the link, the address or its field, the name,
 * the new master password twice, the age tick, where no recovery question stands the kit-only line, and the create;
 * the create asking once with what the fields hold, never with two passwords that differ, and letting both passwords go
 * at every answer.
 */
class IphoneCreateAccountRowsTest {
    private val typedNew = "  correct horse  "
    private val marker = "correct horse"
    private val scenes = listOf(FakeScene.CREATE_ACCOUNT, FakeScene.CREATE_ACCOUNT_INVITED, FakeScene.CREATE_ACCOUNT_ENROLLED, FakeScene.CREATE_ACCOUNT_RECOVERY_CHOICE)

    private fun question(): RecoveryQuestion =
        assertNotNull(CreateBed(FakeScene.CREATE_ACCOUNT_RECOVERY_CHOICE).shown().recovery, "the bed: a scene with the recovery question")

    private fun expectedIds(screen: EntryScreen.CreateAccount): List<String> {
        val ids = arrayListOf("createAccount.mark")
        if (screen.instance.name.isNotEmpty()) ids += CreateBed.INSTANCE
        ids += CreateBed.ORIGIN
        if (screen.instance.selfNamed) ids += CreateBed.SELF_NAMED
        if (screen.invitedBy != null) ids += CreateBed.INVITED_BY
        ids += if (screen.fixedEmail != null) CreateBed.FIXED_EMAIL else CreateBed.EMAIL
        ids += listOf(CreateBed.NAME, CreateBed.NAME_UNDER, CreateBed.NEW, CreateBed.AGAIN)
        if (screen.ageConfirmRequired) ids += CreateBed.AGE
        ids += CreateBed.FIELDS_GAP
        val q = screen.recovery
        if (q == null) {
            ids += listOf(CreateBed.KIT_ONLY, CreateBed.KIT_ONLY_GAP)
        } else {
            ids += "createAccount.recovery.question"
            if (q.takeoverTitle != null) ids += listOf("createAccount.recovery.takeover", "createAccount.recovery.takeoverBody")
            ids += listOf("createAccount.recovery.onlyMe", "createAccount.recovery.operator", "createAccount.recovery.gap")
        }
        ids += listOf(CreateBed.CREATE, CreateBed.GAP, CreateBed.BACK)
        return ids
    }

    /** Every text a row carries, its id too, as shown. */
    private fun words(r: IphoneRow): List<String> = listOf(r.id) + when (r) {
        is IphoneRow.Title -> listOf(r.text.shown())
        is IphoneRow.Line -> listOf(r.text.shown())
        is IphoneRow.Notice -> listOf(r.text.shown())
        is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
        is IphoneRow.Back -> listOf(r.label.shown())
        is IphoneRow.Input -> listOf(r.label.shown())
        is IphoneRow.Tick -> listOf(r.label.shown())
        is IphoneRow.Waiting -> listOf(r.text.shown())
        else -> emptyList()
    }

    private fun checkList(b: CreateBed, list: IphoneRowList, screen: EntryScreen.CreateAccount, what: String) {
        val all = b.all(list).map { it.id }
        assertEquals(all.size, all.toSet().size, "$what: no two rows share an id: $all")
        assertEquals(expectedIds(screen), b.ids(list), "$what: the phone's order")
        val fixed = screen.fixedEmail
        if (fixed != null) {
            val line = b.row<IphoneRow.Line>(CreateBed.FIXED_EMAIL, list)
            assertEquals(fixed, line.text.shown(), "$what: the fixed address as its line")
            assertEquals(IphoneLineLook.QUIET, line.look, "$what: the fixed address quiet")
            assertTrue(b.all(list).none { it.id == CreateBed.EMAIL }, "$what: no address field")
        } else {
            val email = b.row<IphoneRow.Input>(CreateBed.EMAIL, list)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.EMAIL_FIELD).shown(), email.label.shown(), "$what: the address's label")
            assertEquals(IphoneInputKind.EMAIL, email.kind, "$what: an email, not a sign-in's")
            assertTrue(email.echo, "$what: the address echoed")
        }
        screen.invitedBy?.let {
            assertEquals(IphoneText.ph(IphonePlaceholder.INVITED_BY, it).shown(), b.row<IphoneRow.Line>(CreateBed.INVITED_BY, list).text.shown(), "$what: who sent the link")
        }
        val name = b.row<IphoneRow.Input>(CreateBed.NAME, list)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.DISPLAY_NAME_FIELD).shown(), name.label.shown(), "$what: the name's label")
        assertEquals(IphoneInputKind.NAME, name.kind, "$what: a name")
        assertTrue(name.echo, "$what: the name echoed")
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.DISPLAY_NAME_UNDER).shown(), b.row<IphoneRow.Line>(CreateBed.NAME_UNDER, list).text.shown(), "$what: the line under the name")
        for ((id, ph) in listOf(CreateBed.NEW to IphonePlaceholder.NEW_PASSWORD_FIELD, CreateBed.AGAIN to IphonePlaceholder.NEW_PASSWORD_AGAIN_FIELD)) {
            val field = b.row<IphoneRow.Input>(id, list)
            assertEquals(IphoneSentences.placeholder(ph).shown(), field.label.shown(), "$what $id: the label")
            assertEquals(IphoneInputKind.NEW_MASTER_PASSWORD, field.kind, "$what $id: a new password")
            assertTrue(field.kind.secret, "$what $id: a secret kind")
            assertTrue(field.eye, "$what $id: the eye")
            assertFalse(field.echo, "$what $id: never echoed")
            assertEquals(id == CreateBed.NEW, field.strength, "$what $id: the strength lines under the first only")
        }
        if (screen.ageConfirmRequired) {
            val tick = b.row<IphoneRow.Tick>(CreateBed.AGE, list)
            assertEquals(IphoneText.of(CopyKey.AGE_13_OR_OLDER).shown(), tick.label.shown(), "$what: the tick's sentence")
        }
        if (screen.recovery == null) {
            assertEquals(IphoneSentences.key(CopyKey.RECOVERY_KIT_ONLY).shown(), b.row<IphoneRow.Line>(CreateBed.KIT_ONLY, list).text.shown(), "$what: the kit-only line")
        } else {
            assertTrue(b.all(list).none { it.id == CreateBed.KIT_ONLY }, "$what: no kit-only line")
        }
        val create = b.row<IphoneRow.Press>(CreateBed.CREATE, list)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.CREATE_ACCOUNT_BUTTON).shown(), create.label.shown(), "$what: the create's label")
        assertEquals(IphonePressStyle.MAIN, create.style, "$what: the main press")
        assertIs<IphoneRow.Back>(b.all(list).single { it.id == CreateBed.BACK }, "$what: the way back")
    }

    /** Attack: a row missing or out of order, an id twice, an address field beside a fixed address, the create before the recovery question or missing, an echoed password. */
    @Test
    fun theLists() {
        var withQuestion = 0
        var without = 0
        for (scene in scenes) {
            val b = CreateBed(scene)
            val shown = b.shown()
            if (shown.recovery == null) without++ else withQuestion++
            val l = b.screens.rows
            assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "$scene: the screen's key")
            assertFalse(l.centred, "$scene: the rows stand at the top")
            checkList(b, l, shown, "$scene")
            b.crashes.none()
        }
        assertTrue(withQuestion >= 1 && without >= 1, "the bed: scenes with and without the question: $withQuestion, $without")

        val q = question()
        for (fixed in listOf(null, CreateBed.FIXED)) for (invited in listOf(null, "Bo")) for (age in listOf(true, false)) for (recovery in listOf(null, q)) {
            val what = "fixed $fixed, invited $invited, tick $age, question ${recovery != null}"
            val b = CreateBed()
            val (screen, list) = b.made(fixed = fixed, invitedBy = invited, age = age, recovery = recovery)
            checkList(b, list, screen, what)
            if (age) assertTrue(b.row<IphoneRow.Tick>(CreateBed.AGE, list).enabled, "$what: the tick enabled while not busy")
            if (recovery == null) assertTrue(b.row<IphoneRow.Press>(CreateBed.CREATE, list).enabled, "$what: the create enabled while not busy")
            b.crashes.none()
        }
    }

    /** Attack: the address or the name untrimmed, a typed address beside a fixed one, the password changed, the tick other than it stands, a double tap asking twice. */
    @Test
    fun theCreateAsksOnceWithWhatTheFieldsHold() {
        val engine = CreateBed()
        val on = engine.shown()
        assertNull(on.recovery, "the bed: no recovery question")
        engine.api.hold = CompletableDeferred()
        engine.api.reply = CreateAccountResult.WEAK_PASSWORD
        engine.screens.rows
        engine.screens.typed(CreateBed.NAME, CreateBed.NAME_TYPED)
        val kept = engine.row<IphoneRow.Press>(CreateBed.CREATE)
        kept.tap.press(engine.typed(typedNew, typedNew))
        kept.tap.press(engine.typed(typedNew, typedNew))
        assertNotNull(engine.api.hold).complete(Unit)
        engine.seen()
        val one = engine.api.asked.single()
        assertSame(on, one.screen, "the screen on show")
        assertEquals(CreateBed.ADDRESS.trim(), one.email, "the address trimmed")
        assertEquals(CreateBed.NAME_TYPED.trim(), one.name, "the name trimmed")
        assertEquals(typedNew, one.typed, "the password exactly as typed")
        engine.crashes.none()

        for (fixed in listOf(null, CreateBed.FIXED)) for (age in listOf(true, false)) for (ticked in listOf(true, false)) {
            val what = "fixed $fixed, tick asked $age, ticked $ticked"
            val b = CreateBed()
            val (screen, list) = b.made(fixed = fixed, age = age)
            b.screens.form.tick(CreateBed.AGE, ticked)
            b.screens.form.typed(CreateBed.NAME, CreateBed.NAME_TYPED)
            b.api.reply = CreateAccountResult.WEAK_PASSWORD
            b.api.hold = CompletableDeferred()
            val press = b.row<IphoneRow.Press>(CreateBed.CREATE, list)
            press.tap.press(b.typed(typedNew, typedNew))
            press.tap.press(b.typed(typedNew, typedNew))
            assertNotNull(b.api.hold).complete(Unit)
            val asked = b.api.asked.single()
            assertSame(screen, asked.screen, "$what: the screen at the tap")
            assertEquals(fixed ?: CreateBed.ADDRESS.trim(), asked.email, "$what: the address")
            assertEquals(CreateBed.NAME_TYPED.trim(), asked.name, "$what: the name trimmed")
            assertEquals(typedNew, asked.typed, "$what: the password exactly as typed")
            assertEquals(age && ticked, asked.ticked, "$what: the tick as the form holds it")
            b.crashes.none()
        }

        for ((first, second) in listOf("" to "", "" to typedNew, typedNew to "")) {
            val b = CreateBed()
            b.row<IphoneRow.Press>(CreateBed.CREATE).tap.press(b.typed(first, second))
            b.seen()
            assertTrue(b.api.asked.isEmpty(), "'$first' and '$second': an empty password asks nothing")
            b.crashes.none()
        }

        val blank = CreateBed()
        blank.api.reply = CreateAccountResult.WEAK_PASSWORD
        blank.screens.rows
        blank.screens.typed(CreateBed.NAME, "   ")
        blank.row<IphoneRow.Press>(CreateBed.CREATE).tap.press(blank.typed(typedNew, typedNew))
        blank.seen()
        assertEquals("", blank.api.asked.single().name, "a blank name goes as no name, as the phone sends it")
        blank.crashes.none()
    }

    /** Attack: two passwords that differ (also by one space at the end) reaching the engine, nothing said, or the fields let go. */
    @Test
    fun theTwoPasswords() {
        for ((first, second) in listOf(typedNew to "$typedNew ", typedNew to typedNew.trim(), "abc" to "abd", "abc" to "ABC")) {
            val b = CreateBed()
            val list = b.screens.rows
            val resetNew = b.row<IphoneRow.Input>(CreateBed.NEW, list).reset
            val resetAgain = b.row<IphoneRow.Input>(CreateBed.AGAIN, list).reset
            b.row<IphoneRow.Press>(CreateBed.CREATE, list).tap.press(b.typed(first, second))
            b.seen()
            assertTrue(b.api.asked.isEmpty(), "'$first' and '$second': nothing asked")
            assertEquals(ModelLine.PASSWORDS_DIFFER, b.m.saidOn(b.api.snapshot)?.words?.own, "'$first' and '$second': the model says so")
            assertEquals(resetNew, b.row<IphoneRow.Input>(CreateBed.NEW).reset, "'$first' and '$second': the first keeps what was typed")
            assertEquals(resetAgain, b.row<IphoneRow.Input>(CreateBed.AGAIN).reset, "'$first' and '$second': the second keeps what was typed")
            b.crashes.none()
        }
        val b = CreateBed()
        b.api.reply = CreateAccountResult.WEAK_PASSWORD
        b.row<IphoneRow.Press>(CreateBed.CREATE).tap.press(b.typed(typedNew, typedNew))
        b.seen()
        assertEquals(typedNew, b.api.asked.single().typed, "equal: asked once")
        b.crashes.none()
    }

    /** Attack: a password left in a field, in the form, in a row's text or id, or in the said line, after any answer or none. */
    @Test
    fun thePasswordsDoNotStay() {
        val answers: List<CreateAccountResult?> = CreateAccountResult.entries + null
        for (answer in answers) {
            val what = answer?.name ?: "no answer"
            val b = CreateBed()
            if (answer == null) b.api.fault = true else b.api.reply = answer
            val addressField = b.shown().fixedEmail == null
            b.screens.rows
            b.screens.typed(CreateBed.EMAIL, CreateBed.ADDRESS)
            b.screens.typed(CreateBed.NAME, CreateBed.NAME_TYPED)
            b.screens.typed(CreateBed.NEW, typedNew)
            b.screens.typed(CreateBed.AGAIN, typedNew)
            val resetNew = b.screens.form.resetOf(CreateBed.NEW)
            val resetAgain = b.screens.form.resetOf(CreateBed.AGAIN)
            b.row<IphoneRow.Press>(CreateBed.CREATE).tap.press(b.typed(typedNew, typedNew))
            b.seen()
            assertEquals(1, b.api.asked.size, "$what: the bed: asked once")
            assertEquals(resetNew + 1, b.screens.form.resetOf(CreateBed.NEW), "$what: the first is let go")
            assertEquals(resetAgain + 1, b.screens.form.resetOf(CreateBed.AGAIN), "$what: the second is let go")
            val list = b.screens.rows
            if (b.api.snapshot.entry is EntryScreen.CreateAccount) {
                assertEquals(resetNew + 1, b.row<IphoneRow.Input>(CreateBed.NEW, list).reset, "$what: the first drawn empty")
                assertEquals(resetAgain + 1, b.row<IphoneRow.Input>(CreateBed.AGAIN, list).reset, "$what: the second drawn empty")
            }
            if (addressField) assertEquals(CreateBed.ADDRESS, b.screens.form.echoed(CreateBed.EMAIL), "$what: the address stays")
            assertEquals(CreateBed.NAME_TYPED, b.screens.form.echoed(CreateBed.NAME), "$what: the name stays")
            assertTrue(b.screens.form.keptTexts.values.none { it.contains(marker) }, "$what: kept nowhere")
            val texts = b.all(list).flatMap { words(it) }
            assertTrue(texts.none { it.contains(marker) }, "$what: in no row: $texts")
            assertFalse(b.screens.form.said?.shown().orEmpty().contains(marker), "$what: not in the said line")
            b.crashes.none()
        }
    }

    /** Attack: the tick or the create enabled or acting while the engine is busy, the create not drawn busy. */
    @Test
    fun nothingWhileBusy() {
        val made = CreateBed()
        val (_, list) = made.made(age = true, busy = true)
        assertFalse(made.row<IphoneRow.Tick>(CreateBed.AGE, list).enabled, "the tick disabled while busy")
        val press = made.row<IphoneRow.Press>(CreateBed.CREATE, list)
        assertFalse(press.enabled, "the create disabled while busy")
        assertTrue(press.busy, "the create drawn busy")
        press.tap.press(made.typed(typedNew, typedNew))
        assertTrue(made.api.asked.isEmpty(), "a made busy list asks nothing")
        made.crashes.none()

        val b = CreateBed()
        val kept = b.row<IphoneRow.Press>(CreateBed.CREATE)
        assertTrue(kept.enabled, "the bed: the create enabled before")
        b.holdBusy()
        val busy = b.row<IphoneRow.Press>(CreateBed.CREATE)
        assertFalse(busy.enabled, "the create disabled while busy")
        assertTrue(busy.busy, "the create drawn busy while busy")
        kept.tap.press(b.typed(typedNew, typedNew))
        busy.tap.press(b.typed(typedNew, typedNew))
        assertTrue(b.api.asked.isEmpty(), "nothing asked while busy")
        b.crashes.none()
    }

    /** Attack: a create kept from this list acting on another screen or another journey's form, or what was set here showing there. */
    @Test
    fun nothingOfTheFormElsewhere() {
        val w = CreateBed(FakeScene.CREATE_ACCOUNT_RECOVERY_CHOICE)
        val real = w.shown()
        val (_, list) = w.made(age = true)
        w.screens.form.typed(CreateBed.NAME, CreateBed.NAME_TYPED)
        val keptHere = w.row<IphoneRow.Press>(CreateBed.CREATE, list)
        w.faulty.fake.entry.reviewOperatorRecovery(real)
        w.seen()
        assertIs<EntryScreen.RecoveryWarning>(w.api.snapshot.entry, "the bed: the warning is on show")
        w.screens.rows
        keptHere.tap.press(w.typed(typedNew, typedNew))
        w.seen()
        assertTrue(w.api.asked.isEmpty(), "nothing asked on the warning")
        w.crashes.none()

        val b = CreateBed()
        b.screens.rows
        b.screens.typed(CreateBed.EMAIL, CreateBed.ADDRESS)
        b.screens.typed(CreateBed.NAME, CreateBed.NAME_TYPED)
        if (b.shown().ageConfirmRequired) b.screens.tick(CreateBed.AGE, true)
        val kept = b.row<IphoneRow.Press>(CreateBed.CREATE)
        b.screens.actions.startOver()
        b.seen()
        b.faulty.fake.entry.openInviteEntry(assertIs(b.api.snapshot.entry, "the bed: the first screen"))
        b.seen()
        val invite = assertIs<EntryScreen.InviteEntry>(b.api.snapshot.entry, "the bed: the invitation's screen")
        val link = b.faulty.fake.script.enrolLink(b.faulty.fake.script.publicInstance, "bo@example.com")
        b.crashes.scope.launch { b.faulty.fake.entry.submitInvite(invite, link, PayloadSource.PASTED) }
        b.seen()
        b.shown()
        val other = b.screens.rows
        kept.tap.press(b.typed(typedNew, typedNew))
        b.seen()
        assertTrue(b.api.asked.isEmpty(), "nothing asked on another journey's form")
        assertEquals("", b.screens.form.echoed(CreateBed.EMAIL), "the address not there")
        assertEquals("", b.screens.form.echoed(CreateBed.NAME), "the name not there")
        assertFalse(b.screens.form.ticked(CreateBed.AGE), "the tick not there")
        b.all(other).filterIsInstance<IphoneRow.Tick>().filter { it.id == CreateBed.AGE }.forEach { assertFalse(it.on, "the tick drawn clear") }
        val texts = b.all(other).flatMap { words(it) }
        assertTrue(texts.none { it.contains(CreateBed.NAME_TYPED.trim()) || it.contains(CreateBed.ADDRESS.trim()) }, "in no row: $texts")
        b.crashes.none()
    }

    /** Attack: a scene whose list cannot be built, or another drawn screen's ids changed by this one. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        val built = drawnEntryIds
        val prefixes = drawnEntryPrefixes
        var shownHere = 0
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val s = b.api.snapshot
            val place = b.m.placeOf(s)
            val l = b.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            assertEquals(keyWithVault(b.screens.form, place, s, l), l.screenKey, "$scene: its key")
            val shown = place.screen
            val own = b.all(l).map { it.id }.filter { !it.startsWith("frame.") }
            when {
                shown != null && shown in built -> assertEquals(built[shown], own, "$scene: its ids")
                shown != null && shown in prefixes -> {
                    if (shown == EntryScreen.CreateAccount::class) shownHere++
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                drawsOpenVault(place, s) -> assertTrue(own.isNotEmpty() && own.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $own")
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(shownHere >= 4, "the bed: scenes show the screen: $shownHere")
    }
}
