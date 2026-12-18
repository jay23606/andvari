package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CompareScreen
import io.silencelen.andvari.core.app.ConnectResult
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.OperatorHelpStage
import io.silencelen.andvari.core.app.OwnNameResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RecoveryApi
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.RecoveryRequestRow
import io.silencelen.andvari.core.app.RecoveryScreen
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.UncomparedShareWarning
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.CompletableDeferred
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
 * The prompts drawn above the vault's pages: a shared vault offered to the account and a contact's changed key, in one
 * section at the top of every page that builds it.
 */
class IphonePromptsAboveTest {
    /**
     * The fake, whose snapshot can say busy and carry the case's own prompts, comparison and warning before a share,
     * which records each opening of a comparison for a new key, each answer to an offered vault and each create, at once
     * or when a case lets them.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var prompts: List<AccountPrompt>? = null
        var comparing: CompareScreen? = null
        var warning: UncomparedShareWarning? = null
        val compared = ArrayList<AccountPrompt.KeyChanged>()
        val answered = ArrayList<Pair<Boolean, AccountPrompt.IncomingVault>>()
        var created = 0
        var compareGate: CompletableDeferred<PlainResult>? = null
        var createGate: CompletableDeferred<VaultActionResult>? = null
        var compareAnswer = PlainResult.DONE

        inner class Contacts(inner: ContactsApi) : ContactsApi by inner {
            override suspend fun openCompareForNewKey(prompt: AccountPrompt.KeyChanged): PlainResult {
                compared += prompt
                val r = compareGate?.await() ?: compareAnswer
                if (r == PlainResult.DONE) comparing = CompareScreen.Waiting(prompt.userId, prompt.label)
                return r
            }

            override suspend fun usePeople(prompt: AccountPrompt.PeopleList, userIds: List<String>): PlainResult {
                used += prompt to userIds.toList()
                if (useThrows) throw IllegalStateException("the bed")
                return useGate?.await() ?: useAnswer
            }

            override fun peopleLater(prompt: AccountPrompt.PeopleList) {
                peopleLaters += prompt
            }

            override suspend fun useOnThisDevice(prompt: AccountPrompt.NewPerson): PlainResult {
                usedHere += prompt
                if (hereThrows) throw IllegalStateException("the bed")
                return hereGate?.await() ?: hereAnswer
            }

            override fun dontUseOnThisDevice(prompt: AccountPrompt.NewPerson) {
                notUsedHere += prompt
            }
        }

        /** Each Use on this device and each Don't use of a person made on another device, with its prompt object. */
        val usedHere = ArrayList<AccountPrompt.NewPerson>()
        val notUsedHere = ArrayList<AccountPrompt.NewPerson>()
        var hereGate: CompletableDeferred<PlainResult>? = null
        var hereAnswer = PlainResult.DONE
        var hereThrows = false

        /** Each retry and each drop of a connection a sign-in still owes, with its prompt object; the name this phone keeps. */
        val retried = ArrayList<AccountPrompt.ConnectionNotMade>()
        val dropped = ArrayList<AccountPrompt.ConnectionNotMade>()
        var retryGate: CompletableDeferred<ConnectResult>? = null
        var retryAnswer = ConnectResult.DONE
        var retryThrows = false
        var keptName: String? = "Ann"
        val namesKept = ArrayList<String>()

        inner class Links(inner: LinksApi) : LinksApi by inner {
            override fun ownName(): String? = keptName

            override fun setOwnName(name: String): OwnNameResult {
                namesKept += name
                keptName = name
                return OwnNameResult.DONE
            }

            override suspend fun retryConnection(prompt: AccountPrompt.ConnectionNotMade): ConnectResult {
                retried += prompt
                if (retryThrows) throw IllegalStateException("the bed")
                return retryGate?.await() ?: retryAnswer
            }

            override fun dropConnection(prompt: AccountPrompt.ConnectionNotMade) {
                dropped += prompt
            }
        }

        override val links: LinksApi get() = Links(fake.links)

        /** Each use of a list of people with its prompt object and the ids sent, and each Later of one. */
        val used = ArrayList<Pair<AccountPrompt.PeopleList, List<String>>>()
        val peopleLaters = ArrayList<AccountPrompt.PeopleList>()
        var useGate: CompletableDeferred<PlainResult>? = null
        var useAnswer = PlainResult.DONE
        var useThrows = false

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun acceptIncoming(prompt: AccountPrompt.IncomingVault): VaultActionResult {
                answered += true to prompt
                return VaultActionResult.DONE
            }

            override suspend fun declineIncoming(prompt: AccountPrompt.IncomingVault): VaultActionResult {
                answered += false to prompt
                return VaultActionResult.DONE
            }

            override suspend fun createVault(name: String): VaultActionResult {
                created++
                return createGate?.await() ?: VaultActionResult.DONE
            }
        }

        val cancels = ArrayList<RecoveryRequestRow>()
        val wasMe = ArrayList<AccountPrompt.RecoveryRequest>()
        var cancelGate: CompletableDeferred<PlainResult>? = null
        var openGate: CompletableDeferred<Unit>? = null
        var cancelAnswer = PlainResult.DONE

        /** Each open of the recovery screen; while [openRefusal] is set it is answered and nothing opens; [openThrows] throws. */
        var opens = 0
        var openRefusal: PlainResult? = null
        var openThrows = false

        inner class Recovery(private val inner: RecoveryApi) : RecoveryApi by inner {
            override suspend fun openRecovery(): PlainResult {
                opens++
                if (openThrows) throw IllegalStateException("the bed")
                openGate?.await()
                return openRefusal ?: inner.openRecovery()
            }

            override suspend fun cancelRecoveryRequest(request: RecoveryRequestRow): PlainResult {
                cancels += request
                return cancelGate?.await() ?: cancelAnswer
            }

            override fun recoveryRequestWasMe(prompt: AccountPrompt.RecoveryRequest) {
                wasMe += prompt
            }

            override suspend fun answerRecoveryKeyChanged(prompt: AccountPrompt.RecoveryKeyChanged, keep: Boolean, password: String): RecoveryChangeResult {
                keyAnswers += Asked(prompt, keep, password)
                return operatorGate?.await() ?: operatorAnswer
            }

            override fun recoveryKeyChangedLater(prompt: AccountPrompt.RecoveryKeyChanged) {
                keyLaters += prompt
            }

            override suspend fun answerKeepOperatorRecovery(prompt: AccountPrompt.KeepOperatorRecovery, keep: Boolean, password: String): RecoveryChangeResult {
                keepAnswers += Asked(prompt, keep, password)
                return operatorGate?.await() ?: operatorAnswer
            }

            override fun keepOperatorRecoveryNotNow(prompt: AccountPrompt.KeepOperatorRecovery) {
                notNows += prompt
            }

            override suspend fun makeKit(password: String): RecoveryChangeResult {
                kits += password
                return kitAnswer
            }
        }

        /** The answers to a changed recovery key and to Keep that, each with its prompt object, its keep and its text. */
        val keyAnswers = ArrayList<Asked<AccountPrompt.RecoveryKeyChanged>>()
        val keyLaters = ArrayList<AccountPrompt.RecoveryKeyChanged>()
        val keepAnswers = ArrayList<Asked<AccountPrompt.KeepOperatorRecovery>>()
        val notNows = ArrayList<AccountPrompt.KeepOperatorRecovery>()
        var operatorGate: CompletableDeferred<RecoveryChangeResult>? = null
        var operatorAnswer = RecoveryChangeResult.DONE

        /** Each text a new kit was asked with on Settings' card Recovery, and the card's answer to it. */
        val kits = ArrayList<String>()
        var kitAnswer = RecoveryChangeResult.WRONG_PASSWORD

        override val recovery: RecoveryApi get() = Recovery(fake.recovery)

        /** While set, an open of the Trash waits for it and answers what it is completed with. */
        var trashGate: CompletableDeferred<ActionResult>? = null
        var trashOpens = 0
        private var handed: Content? = null

        /** The next read hands another content over the same vault, as an unlock does. */
        fun handAnother() {
            handed = null
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override suspend fun openTrash(): ActionResult {
                trashOpens++
                val g = trashGate ?: return inner.openTrash()
                return g.await()
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }

        override val contacts: ContactsApi get() = Contacts(fake.contacts)

        override val vaults: SharedVaultsApi get() = Vaults(fake.vaults)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withParts(a, prompts ?: a.prompts, comparing ?: a.comparing, warning ?: a.shareWarning) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(drawn().rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)

        /** The rows of the vault's pages, drawn from this bed's own snapshot. */
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun offer(vararg p: AccountPrompt) {
            api.prompts = p.toList()
            seen()
        }

        fun open() {
            screens.actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the Sharing page")
        }

        fun keyIds(): List<String> = ids().filter { it.startsWith(KEY_AT) }
        fun compares(): List<String> = keyIds().filter { it.endsWith(".compare") }
        fun saids(): List<String> = keyIds().filter { it.endsWith(".said") }
        fun offerIds(): List<String> = ids().filter { it.startsWith(INCOMING_AT) }
        fun sectionPresses(): List<IphoneRow.Press> =
            all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(KEY_AT) || it.id.startsWith(INCOMING_AT) }

        fun recIds(): List<String> = ids().filter { it.startsWith(REC_AT) }
        fun recKinds(): List<String> = recIds().map { kind(it) }
        fun recPresses(): List<IphoneRow.Press> = all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(REC_AT) }
        fun cancelOf(p: AccountPrompt.RecoveryRequest, r: RecoveryRequestRow): String =
            "$REC_AT${screens.actions.recoveryPromptNumber(p)}.${screens.actions.recoveryPromptRowNumber(r)}.cancel"
        fun wasMeOf(p: AccountPrompt.RecoveryRequest): String = "$REC_AT${screens.actions.recoveryPromptNumber(p)}.wasMe"
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(row(id), id)

        /** The engine's own prompt for one request the fake lists, with Settings open and its card Recovery closed. */
        fun asked(): AccountPrompt.RecoveryRequest {
            assertNotNull(api.fake.script.someoneAsksOperator(AppPlatform.ANDROID), "the bed: a request")
            seen()
            screens.actions.openSettings()
            seen()
            assertTrue(m.settingsOnShow(), "the bed: Settings")
            return assertIs<AccountPrompt.RecoveryRequest>(api.snapshot.account?.prompts.orEmpty().singleOrNull { it is AccountPrompt.RecoveryRequest })
        }
    }

    private companion object {
        const val CREATE = "vault.sharing.create"
        const val NAME = "vault.sharing.create.name"
        const val TITLE = "vault.above.prompts.title"
        const val KEY_AT = "vault.above.prompts.key."
        const val INCOMING_AT = "vault.sharing.incoming."
        const val REC_AT = "vault.above.prompts.recovery."
        const val CARD_AT = "vault.settings.recovery."
        const val RK_AT = "vault.above.prompts.recoveryKey."
        const val KO_AT = "vault.above.prompts.keepOperator."
        const val PL_AT = "vault.above.prompts.people."
        const val NP_AT = "vault.above.prompts.newPerson."
        const val CN_AT = "vault.above.prompts.connection."
        const val FINISH_AT = "vault.above.prompts.finishSetup."
        const val WORD_A = "q1w"
        const val WORD_B = "z9k"
        const val DAY_MS = 86_400_000L

        /** The server named in the two operator prompts: its name and address must stand in no row's id. */
        fun hearth(): InstanceLabel = InstanceLabel("Hearth", "https://hearth.example", ServerKind.PRIVATE_SERVER, false)

        /** A kind of prompt the section draws as one line with no press, beside the kind a case is about. */
        fun undrawn(): AccountPrompt = AccountPrompt.FinishServerSetup("https://setup.example")

        /** The kind of a row: its id with [root] and every number dropped. */
        fun kind(id: String, root: String = REC_AT): String = id.removePrefix(root).split('.').filter { it.toLongOrNull() == null }.joinToString(".")

        fun request(id: String, flags: Boolean = false): RecoveryRequestRow =
            RecoveryRequestRow(id, OperatorHelpStage.HOLDING, 1_800_000_000_000L, 1_800_000_000_000L, 1_800_000_000_000L + 7 * DAY_MS, AppPlatform.WINDOWS, flags, flags, flags)

        fun keyText(key: CopyKey): String = IphoneSentences.key(key).shown()

        fun lineOf(p: AccountPrompt.KeyChanged): String =
            IphoneText.of(CopyLine(CopyKey.CONTACT_KEY_CHANGED, listOf(ItemText.label(p.label)))).shown()

        fun withParts(a: AccountSnapshot, p: List<AccountPrompt>, comparing: CompareScreen?, warning: UncomparedShareWarning?) = AccountSnapshot(
            email = a.email,
            accountId = a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = p,
            vaults = a.vaults,
            contacts = a.contacts,
            comparing = comparing,
            links = a.links,
            opened = a.opened,
            members = a.members,
            shareWarning = warning,
            moving = a.moving,
            devices = a.devices,
            deviceLink = a.deviceLink,
            recovery = a.recovery,
            kit = a.kit,
            deletion = a.deletion,
            quickUnlock = a.quickUnlock,
            policy = a.policy,
            twoStep = a.twoStep,
            kitAfterMove = a.kitAfterMove,
            contentRevision = a.contentRevision,
            signedOutByServer = a.signedOutByServer,
            sessionNotConfirmed = a.sessionNotConfirmed,
            endLine = a.endLine,
            inviteNotUsed = a.inviteNotUsed,
            liveUpdates = a.liveUpdates,
            unfinishedMoves = a.unfinishedMoves,
            movesStoredOutside = a.movesStoredOutside,
            signInNotice = a.signInNotice,
            kitDueAtOpening = a.kitDueAtOpening,
            moveNotes = a.moveNotes,
            waitingNotices = a.waitingNotices,
            restoredStop = a.restoredStop,
        )
    }

    /** Attack: no section, the line or the press missing or in other words, another prompt or no prompt asked, or twice. */
    @Test
    fun aChangedKeyStandsAboveTheListWithItsLineAndOnePressThatOpensItsComparison() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(p)
        val ids = b.ids()
        val key = b.keyIds()
        assertEquals(2, key.size, "$ids")
        val start = ids.indexOf(TITLE)
        assertTrue(start >= 0, "the section's title: $ids")
        assertEquals(listOf(TITLE) + key, ids.subList(start, start + 3), "the title, then the prompt")
        assertTrue(start < ids.indexOf(IphoneVaultRows.SEARCH), "above the search: $ids")
        val title = assertIs<IphoneRow.Title>(b.row(TITLE))
        assertEquals(IphonePlaceholder.PROMPTS, assertIs<IphoneText.Ph>(title.text).placeholder)
        val line = assertIs<IphoneRow.Line>(b.row(key[0]))
        assertEquals(lineOf(p), line.text.shown())
        val press = b.press(key[1])
        assertEquals(IphoneText.of(CopyKey.COMPARE_CODES).shown(), press.label.shown())
        assertEquals(IphonePressStyle.SECOND, press.style)
        assertTrue(press.enabled && !press.busy, "free")
        assertEquals(emptyList(), press.sends)

        b.tap(key[1])
        assertEquals(1, b.api.compared.size, "once")
        assertSame(p, b.api.compared.single())
        assertEquals("user-k", b.api.snapshot.account?.comparing?.userId, "the comparison of the person the line names")
        b.crashes.none()
    }

    /** Attack: one press for two people, a press that asks for the other person, a person's id carried in a row's id. */
    @Test
    fun twoChangedKeysForTwoPeopleHaveTheirOwnLinesAndPressesAndNoIdNamesAPerson() {
        val b = Bed()
        val first = AccountPrompt.KeyChanged("user-first-q7", "Ann")
        val second = AccountPrompt.KeyChanged("user-second-q7", "Bo")
        b.offer(first, second)
        val key = b.keyIds()
        assertEquals(4, key.size, "$key")
        val lines = key.filter { it.endsWith(".line") }
        val presses = b.compares()
        assertEquals(2, lines.size, "$key")
        assertEquals(2, presses.size, "$key")
        assertEquals(2, presses.toSet().size, "two ids")
        assertEquals(listOf(lineOf(first), lineOf(second)), lines.map { assertIs<IphoneRow.Line>(b.row(it)).text.shown() }, "the snapshot's order")
        for (id in b.ids()) assertFalse("q7" in id || "user-" in id, id)

        b.tap(presses[1])
        assertEquals(1, b.api.compared.size)
        assertSame(second, b.api.compared.single())
        b.crashes.none()
    }

    /** Attack: a press kept from an earlier picture that asks after its prompt was renewed or answered, a number reused. */
    @Test
    fun aKeptPressAsksNothingOnceItsPromptWasAnsweredOrRenewedAndTheRenewedOneGetsANewNumber() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(p)
        val earlier = b.keyIds()
        val kept = b.press(b.compares().single()).tap

        // Renewed by the engine: a new object for the same person.
        val renewed = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(renewed)
        kept.press(emptyMap())
        b.seen()
        var answered: PlainResult? = PlainResult.DONE
        b.screens.actions.compareNewKey(p) { answered = it }
        assertNull(answered, "nothing asked: null")
        assertEquals(emptyList(), b.api.compared, "renewed")
        val renewedIds = b.keyIds()
        assertEquals(2, renewedIds.size, "$renewedIds")
        assertTrue(renewedIds.none { it in earlier }, "a new number: $earlier $renewedIds")

        // Answered: it no longer stands.
        val keptRenewed = b.press(b.compares().single()).tap
        b.offer()
        keptRenewed.press(emptyMap())
        kept.press(emptyMap())
        b.seen()
        b.screens.actions.compareNewKey(renewed) {}
        assertEquals(emptyList(), b.api.compared, "answered")
        assertEquals(emptyList(), b.keyIds(), "nothing drawn")

        // The same object back: numbered anew, and the press kept from before it went asks nothing.
        b.offer(renewed)
        val back = b.keyIds()
        assertTrue(back.none { it in earlier || it in renewedIds }, "a number never given twice: $back")
        keptRenewed.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.compared, "kept from before it went")
        b.tap(b.compares().single())
        assertSame(renewed, b.api.compared.single())
        b.crashes.none()
    }

    /** Attack: a press drawn on or a kept press that asks while busy, while another ask runs, or under another screen. */
    @Test
    fun thePressesAreOffAndAKeptPressAsksNothingWhileBusyWhileAnotherAskRunsAndUnderAnotherScreen() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        val offer = AccountPrompt.IncomingVault("vault-in", "Ann", "Team", 3L)
        b.offer(offer, p)
        assertEquals(3, b.sectionPresses().size, "the bed: three presses")
        assertTrue(b.sectionPresses().all { it.enabled }, "free")
        val kept = b.press(b.compares().single()).tap
        val keptAccept = b.press(b.offerIds().single { it.endsWith(".accept") }).tap
        fun keptAsk() {
            kept.press(emptyMap())
            keptAccept.press(emptyMap())
            b.seen()
            b.screens.actions.compareNewKey(p) {}
            b.screens.actions.acceptIncomingVault(offer) {}
        }

        // Busy.
        b.api.busy = true
        b.seen()
        assertTrue(b.sectionPresses().none { it.enabled }, "off while busy")
        keptAsk()
        assertEquals(emptyList(), b.api.compared, "busy")
        assertEquals(emptyList(), b.api.answered, "busy")
        b.api.busy = false
        b.seen()
        assertTrue(b.sectionPresses().all { it.enabled }, "free again")

        // An ask of the section awaited.
        val gate = CompletableDeferred<PlainResult>()
        b.api.compareGate = gate
        b.tap(b.compares().single())
        assertEquals(1, b.api.compared.size, "the bed: asked")
        assertTrue(b.sectionPresses().none { it.enabled }, "off while the comparison is awaited")
        keptAsk()
        assertEquals(1, b.api.compared.size, "one at a time")
        assertEquals(emptyList(), b.api.answered, "nothing beside it")
        b.api.compareGate = null
        gate.complete(PlainResult.STALE)
        b.seen()
        assertTrue(b.sectionPresses().all { it.enabled }, "after the answer")

        // A create of the Sharing page awaited.
        b.open()
        val createGate = CompletableDeferred<VaultActionResult>()
        b.api.createGate = createGate
        b.press(CREATE).tap.press(mapOf(NAME to "Team"))
        b.seen()
        assertEquals(1, b.api.created, "the bed: the create asked")
        assertTrue(b.sectionPresses().none { it.enabled }, "off while the create is awaited")
        keptAsk()
        assertEquals(1, b.api.compared.size, "the create")
        assertEquals(emptyList(), b.api.answered, "the create")
        createGate.complete(VaultActionResult.DONE)
        b.seen()
        assertTrue(b.sectionPresses().all { it.enabled }, "after the create")
        b.screens.actions.closeSharing()
        b.seen()

        // The comparison's own page in front.
        b.tap(b.compares().single())
        assertEquals(2, b.api.compared.size, "the bed: opened")
        assertNotNull(b.api.snapshot.account?.comparing, "the bed: the comparison stands")
        assertTrue(b.sectionPresses().none { it.enabled }, "off under the comparison")
        keptAsk()
        assertEquals(2, b.api.compared.size, "the comparison")
        assertEquals(emptyList(), b.api.answered, "the comparison")
        b.api.comparing = null
        b.seen()

        // The page of the people in front.
        b.open()
        b.screens.actions.openPeople {}
        b.seen()
        val s = b.api.snapshot
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "the bed: the page of the people stands")
        keptAsk()
        assertEquals(2, b.api.compared.size, "the people")
        assertEquals(emptyList(), b.api.answered, "the people")
        b.crashes.none()
    }

    /** Attack: a refusal said nowhere, said twice, said in the place of the prompt, or a prompt that goes with it. */
    @Test
    fun aRefusalIsSaidUnderThePromptAndThePromptStaysDrawn() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(p)
        b.api.compareAnswer = PlainResult.FAILED
        b.tap(b.compares().single())
        assertEquals(1, b.api.compared.size, "the bed: asked")
        val key = b.keyIds()
        assertEquals(listOf("line", "said", "compare"), key.map { it.substringAfterLast('.') }, "$key")
        val said = assertIs<IphoneRow.Line>(b.row(key[1]))
        assertEquals(IphoneLineLook.ERROR, said.look)
        val s = b.api.snapshot
        val words = b.m.wordsFor(PlainResult.FAILED) ?: Words.ofResult()
        val expected = assertNotNull(IphoneSentences.said(Said(b.m.placeOf(s), PlainResult.FAILED, words)))
        assertEquals(expected.shown(), said.text.shown())
        assertNull(b.m.saidOn(s), "said once, under the prompt")
        assertEquals(lineOf(p), assertIs<IphoneRow.Line>(b.row(key[0])).text.shown(), "the prompt stays")
        assertTrue(b.press(key[2]).enabled, "and can be pressed again")

        // A lock lets the line go.
        b.m.lock()
        b.seen()
        assertTrue(b.ids().none { it.endsWith(".said") && it.startsWith(KEY_AT) }, "gone with the lock")
        b.crashes.none()
    }

    /** Attack: an offer drawn twice on the Sharing page, missing on a page that builds the top, or answered from nowhere. */
    @Test
    fun theOfferedVaultIsDrawnOnceOnEveryPageThatBuildsTheTopAndIsAcceptedFromTheList() {
        val b = Bed()
        val offer = AccountPrompt.IncomingVault("vault-in", "Ann", "Team", 3L)
        b.offer(offer)
        val listIds = b.offerIds()
        assertEquals(listOf("line", "accept", "decline"), listIds.map { it.substringAfterLast('.') }, "$listIds")
        for (id in listIds) assertTrue(id.startsWith("vault.sharing.incoming.vault-in.3."), id)
        assertEquals(1, b.ids().count { it == TITLE }, "one title")
        assertTrue(b.ids().indexOf(TITLE) < b.ids().indexOf(listIds[0]), "the title first")

        b.open()
        assertEquals(listIds, b.offerIds(), "the Sharing page: the same rows, once")
        assertEquals(1, b.ids().count { it == TITLE }, "one title on the Sharing page")
        b.screens.actions.closeSharing()
        b.seen()

        b.screens.actions.openSettings()
        b.seen()
        assertTrue(b.m.settingsOnShow(), "the bed: Settings")
        assertEquals(listIds, b.offerIds(), "Settings")
        b.screens.actions.closeSettings()
        b.seen()

        b.tap(listIds[1])
        assertEquals(1, b.api.answered.size, "accepted from the list")
        assertTrue(b.api.answered.single().first)
        assertSame(offer, b.api.answered.single().second)
        b.crashes.none()
    }

    /** Attack: the quiet line kept for the two drawn kinds, or dropped while another kind waits, or the two kinds hidden by it. */
    @Test
    fun theQuietLineStandsOnlyForAKindNotDrawnYet() {
        val b = Bed()
        val a = assertNotNull(b.api.snapshot.account)
        assertTrue(a.kitAfterMove == null && a.unfinishedMoves.isEmpty(), "the bed: no kit due and no unfinished move")
        val offer = AccountPrompt.IncomingVault("vault-in", "Ann", "Team", 3L)
        val key = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(offer, key)
        val ids = b.ids()
        assertFalse(IphoneVaultRows.ABOVE_MORE in ids, "$ids")
        fun drawnKinds(l: List<String>) = l.filter { it == TITLE || it.startsWith(KEY_AT) || it.startsWith(INCOMING_AT) }
        assertEquals(6, drawnKinds(ids).size, "$ids")

        b.offer(offer, undrawn(), key)
        val withPerson = b.ids()
        assertEquals(0, withPerson.count { it == IphoneVaultRows.ABOVE_MORE }, "$withPerson")
        assertEquals(1, withPerson.count { it.startsWith(FINISH_AT) }, "$withPerson")
        assertEquals(drawnKinds(ids), drawnKinds(withPerson), "the two drawn kinds beside it")
        b.crashes.none()
    }

    /** Attack: a refusal said under a new object the engine hands for the same person, or under another person's prompt. */
    @Test
    fun aRefusalIsSaidOnlyUnderThePromptObjectItWasAskedFor() {
        val b = Bed()
        val first = AccountPrompt.KeyChanged("user-k", "Kim")
        val other = AccountPrompt.KeyChanged("user-o", "Lee")
        b.offer(first, other)
        val firstAt = b.compares()[0].removeSuffix("compare")
        b.api.compareAnswer = PlainResult.FAILED
        b.tap(b.compares()[0])
        assertEquals(listOf(first), b.api.compared, "the bed: asked for the first")
        assertEquals(listOf(firstAt + "said"), b.saids(), "under the first only: ${b.ids()}")

        val renewed = AccountPrompt.KeyChanged("user-k", "Kim Two")
        b.offer(renewed, other)
        assertEquals(2, b.compares().size, "the bed: the renewed prompt drawn")
        assertEquals(emptyList(), b.saids(), "nothing under the renewed object: ${b.ids()}")
        assertNull(b.m.keyChangedSaid(renewed))
        assertNull(b.m.keyChangedSaid(other))
        b.crashes.none()
    }

    /** Attack: a refusal kept by the person and said under an equal object that stands after its own object went. */
    @Test
    fun aRefusalGoesWithItsObjectAndIsNotSaidUnderAnEqualObjectThatStandsLater() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(p)
        b.api.compareAnswer = PlainResult.FAILED
        b.tap(b.compares().single())
        assertEquals(1, b.saids().size, "the bed: said")

        // The page hidden for a moment while its object stands: still said when the page is back.
        b.open()
        b.screens.actions.openPeople {}
        b.seen()
        val s = b.api.snapshot
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "the bed: the page of the people stands")
        b.screens.actions.closePeople()
        b.seen()
        assertEquals(1, b.saids().size, "kept while its object stands: ${b.ids()}")

        // The object goes while nothing of the section is drawn; an equal object stands later.
        b.offer()
        val equal = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(equal)
        assertEquals(1, b.compares().size, "the bed: the equal object drawn")
        assertEquals(emptyList(), b.saids(), "nothing under the equal object: ${b.ids()}")

        // Nor under the first object when it stands again.
        b.offer(p)
        assertEquals(emptyList(), b.saids(), "nothing once its object went: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: an answer that arrives after its object went, kept and said under a prompt that stands then or later. */
    @Test
    fun aRefusalThatArrivesAfterItsObjectWentIsKeptNowhere() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(p)

        // By the model's own act.
        val gate = CompletableDeferred<PlainResult>()
        b.api.compareGate = gate
        var answer: PlainResult? = null
        assertNotNull(b.m.openCompareForNewKeyAnswering(p) { answer = it }, "the bed: asked")
        assertEquals(listOf(p), b.api.compared, "the bed: asked for it")
        b.offer()
        b.api.compareGate = null
        gate.complete(PlainResult.FAILED)
        b.seen()
        assertEquals(PlainResult.FAILED, answer, "the bed: the answer arrived")
        b.offer(p)
        assertEquals(emptyList(), b.saids(), "nothing under the same object back: ${b.ids()}")
        val equal = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(equal)
        assertEquals(emptyList(), b.saids(), "nothing under an equal object: ${b.ids()}")

        // By a tap, the object renewed while the answer is awaited.
        val tapGate = CompletableDeferred<PlainResult>()
        b.api.compareGate = tapGate
        b.tap(b.compares().single())
        assertEquals(listOf(p, equal), b.api.compared, "the bed: asked by the tap")
        val renewed = AccountPrompt.KeyChanged("user-k", "Kim Two")
        b.offer(renewed)
        b.api.compareGate = null
        tapGate.complete(PlainResult.FAILED)
        b.seen()
        assertEquals(emptyList(), b.saids(), "nothing under the renewed object: ${b.ids()}")
        b.offer(equal)
        assertEquals(emptyList(), b.saids(), "nothing later: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: a changed key's press on or asking under a warning before a share; the offered vault's presses touched. */
    @Test
    fun aChangedKeysPressIsOffWhileAWarningBeforeAShareStandsAndTheOfferedVaultIsAsBefore() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        val offer = AccountPrompt.IncomingVault("vault-in", "Ann", "Team", 3L)
        b.offer(offer, p)
        assertTrue(b.sectionPresses().all { it.enabled }, "the bed: free")
        val kept = b.press(b.compares().single()).tap

        b.api.warning = UncomparedShareWarning("vault-w", "Home", "user-w", "Bo", MemberRole.READER)
        b.seen()
        assertNotNull(b.api.snapshot.account?.shareWarning, "the bed: the warning stands")
        assertFalse(b.press(b.compares().single()).enabled, "off while the warning stands")
        kept.press(emptyMap())
        b.seen()
        b.screens.actions.compareNewKey(p) {}
        assertNull(b.m.openCompareForNewKeyAnswering(p) {}, "the act refuses")
        assertEquals(emptyList(), b.api.compared, "nothing asked while the warning stands")

        val offerPresses = b.sectionPresses().filter { it.id.startsWith(INCOMING_AT) }
        assertEquals(2, offerPresses.size, "the bed: the offered vault's two presses")
        assertTrue(offerPresses.all { it.enabled }, "the offered vault's presses as before")
        b.tap(b.offerIds().single { it.endsWith(".accept") })
        assertEquals(listOf(true to offer), b.api.answered, "accepting as before")
        b.tap(b.offerIds().single { it.endsWith(".decline") })
        assertEquals(listOf(true to offer, false to offer), b.api.answered, "declining as before")

        b.api.warning = null
        b.seen()
        assertTrue(b.press(b.compares().single()).enabled, "on once the warning went")
        b.tap(b.compares().single())
        assertEquals(listOf(p), b.api.compared, "asked once the warning went")
        b.crashes.none()
    }

    /** Attack: a kept press of the section that asks the engine while the Links page stands in front. */
    @Test
    fun underTheLinksPageAKeptPressOfEachKindAsksNothing() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        val offer = AccountPrompt.IncomingVault("vault-in", "Ann", "Team", 3L)
        b.offer(offer, p)
        val compare = b.press(b.compares().single()).tap
        val accept = b.press(b.offerIds().single { it.endsWith(".accept") }).tap
        val decline = b.press(b.offerIds().single { it.endsWith(".decline") }).tap

        b.open()
        b.screens.actions.openLinks {}
        b.seen()
        val s = b.api.snapshot
        assertNotNull(s.account?.links, "the bed: the links stand")
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "the bed: the Links page stands")
        compare.press(emptyMap())
        accept.press(emptyMap())
        decline.press(emptyMap())
        b.seen()
        b.screens.actions.compareNewKey(p) {}
        b.screens.actions.acceptIncomingVault(offer) {}
        b.screens.actions.declineIncomingVault(offer) {}
        assertEquals(emptyList(), b.api.compared, "the changed key's press under the links")
        assertEquals(emptyList(), b.api.answered, "the offered vault's presses under the links")
        b.crashes.none()
    }

    /** Attack: a row missing, in other words or in another look; an id that carries a request's id; the quiet line kept for it. */
    @Test
    fun aRecoveryRequestStandsAboveTheListWithItsAlertItsRequestsAndOneWasMe() {
        val b = Bed()
        val one = request("req-q9-one", true)
        val two = request("req-q9-two")
        val p = AccountPrompt.RecoveryRequest(listOf(one, two))
        b.offer(p)
        val ids = b.ids()
        val rec = b.recIds()
        assertEquals(listOf("alert", "line", "flag", "flag", "flag", "cancel", "line", "cancel", "wasMe"), b.recKinds(), "$ids")
        val start = ids.indexOf(TITLE)
        assertTrue(start >= 0, "the section's title: $ids")
        assertEquals(listOf(TITLE) + rec, ids.subList(start, start + 1 + rec.size), "the title, then the prompt")
        assertTrue(start < ids.indexOf(IphoneVaultRows.SEARCH), "above the search: $ids")

        val pn = b.screens.actions.recoveryPromptNumber(p)
        val n1 = b.screens.actions.recoveryPromptRowNumber(one)
        val n2 = b.screens.actions.recoveryPromptRowNumber(two)
        assertNotEquals(n1, n2, "a number per row")
        for (id in rec) assertTrue(id.startsWith("$REC_AT$pn."), id)
        assertEquals(listOf("$REC_AT$pn.$n1.line", "$REC_AT$pn.$n1.cancel", "$REC_AT$pn.$n2.line", "$REC_AT$pn.$n2.cancel"), listOf(rec[1], rec[5], rec[6], rec[7]))
        for (id in b.ids()) assertFalse("q9" in id || "req-" in id, id)

        val alert = b.line(rec[0])
        assertEquals(IphoneLineLook.ERROR, alert.look)
        assertEquals(keyText(CopyKey.RECOVERY_REQUEST_ALERT), alert.text.shown())
        // The very line Settings' card gives each request.
        val card = IphoneRecoveryRows.card(IphoneForm(b.m, null, {}, {}), RecoveryScreen(WhoCanRecover.ONLY_ME, null, null, listOf(one, two)), false, false, false, null, b.screens.actions)
        val cardLines = card.filter { kind(it.id, CARD_AT) == "request" }.map { assertIs<IphoneRow.Line>(it).text.shown() }
        assertEquals(2, cardLines.size, "the bed: the card's lines")
        assertEquals(cardLines, listOf(rec[1], rec[6]).map { b.line(it).text.shown() })
        val flags = listOf(rec[2], rec[3], rec[4]).map { b.line(it) }
        assertTrue(flags.all { it.look == IphoneLineLook.ERROR }, "the flags in the error look")
        val flagKeys = listOf(CopyKey.RECOVERY_REQUEST_ANSWERED, CopyKey.RECOVERY_REQUEST_HOLD_CUT_SHORT, CopyKey.RECOVERY_REQUEST_CANCEL_NOT_TAKEN)
        assertEquals(flagKeys.map { keyText(it) }, flags.map { it.text.shown() })
        for (id in listOf(rec[5], rec[7])) {
            val press = b.press(id)
            assertEquals(keyText(CopyKey.CANCEL), press.label.shown())
            assertTrue(press.enabled && !press.busy, "free: $id")
            assertEquals(emptyList(), press.sends)
        }
        val wasMe = b.press(rec[8])
        assertEquals(keyText(CopyKey.RECOVERY_REQUEST_WAS_ME), wasMe.label.shown())
        assertTrue(wasMe.enabled && !wasMe.busy, "free")

        assertFalse(IphoneVaultRows.ABOVE_MORE in ids, "no quiet line for this kind: $ids")
        b.offer(p, undrawn())
        assertFalse(IphoneVaultRows.ABOVE_MORE in b.ids(), "${b.ids()}")
        assertEquals(1, b.ids().count { it.startsWith(FINISH_AT) }, "another kind beside it")
        assertEquals(rec, b.recIds(), "drawn beside it")
        assertEquals(emptyList(), b.api.cancels, "nothing asked")
        assertEquals(emptyList(), b.api.wasMe, "nothing asked")
        b.crashes.none()
    }

    /** Attack: a Cancel that reaches another row: the order turned, a request gone and another come, the prompt renewed with the same rows. */
    @Test
    fun aCancelAsksForItsOwnRowOnceAndAKeptPressAsksNothingOnceItsRowOrPromptWent() {
        val b = Bed()
        val one = request("req-one")
        val two = request("req-two")
        val list = mutableListOf(one, two)
        val p = AccountPrompt.RecoveryRequest(list)
        b.offer(p)
        val keptOne = b.press(b.cancelOf(p, one)).tap
        val keptTwo = b.press(b.cancelOf(p, two)).tap
        val before = b.recIds()

        // The order turned in the same prompt object, with no picture handed between.
        list.reverse()
        b.seen()
        keptOne.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.cancels.size, "once")
        assertSame(one, b.api.cancels.single(), "its own row")
        val turned = b.recIds()
        assertEquals(before.toSet(), turned.toSet(), "the same ids")
        assertTrue(turned.indexOf(b.cancelOf(p, two)) < turned.indexOf(b.cancelOf(p, one)), "the new order: $turned")

        // A request gone and another come in the same object.
        val three = request("req-three")
        list.remove(two)
        list.add(three)
        b.seen()
        keptTwo.press(emptyMap())
        b.seen()
        var answer: PlainResult? = PlainResult.DONE
        b.screens.actions.cancelPromptedRecoveryRequest(p, two) { answer = it }
        assertNull(answer, "nothing asked: null")
        assertEquals(listOf(one), b.api.cancels, "the row went")

        // Renewed by the engine with the very same rows.
        val keptThree = b.press(b.cancelOf(p, three)).tap
        val renewed = AccountPrompt.RecoveryRequest(listOf(one, three))
        b.offer(renewed)
        keptOne.press(emptyMap())
        keptThree.press(emptyMap())
        b.seen()
        b.screens.actions.cancelPromptedRecoveryRequest(p, three) {}
        assertEquals(listOf(one), b.api.cancels, "renewed")
        val renewedIds = b.recIds()
        assertTrue(renewedIds.none { it in before || it in turned }, "new ids: $renewedIds")
        b.tap(b.cancelOf(renewed, three))
        assertEquals(2, b.api.cancels.size)
        assertSame(three, b.api.cancels[1], "the renewed prompt's own row")
        b.crashes.none()
    }

    /** Attack: This was me sent for another object, for a prompt never drawn, twice, or drawn where no request stands. */
    @Test
    fun thisWasMeAnswersThatVeryPromptAndAKeptPressAsksNothingAfterARenewal() {
        val b = Bed()
        val one = request("req-one")
        val p = AccountPrompt.RecoveryRequest(listOf(one))
        b.offer(p)
        val kept = b.press(b.wasMeOf(p)).tap
        b.tap(b.wasMeOf(p))
        assertEquals(1, b.api.wasMe.size, "once")
        assertSame(p, b.api.wasMe.single())

        val renewed = AccountPrompt.RecoveryRequest(listOf(one))
        b.offer(renewed)
        kept.press(emptyMap())
        b.seen()
        var answer: PlainResult? = PlainResult.DONE
        b.screens.actions.recoveryRequestWasMe(p) { answer = it }
        assertNull(answer, "nothing asked: null")
        assertEquals(listOf(p), b.api.wasMe, "renewed")

        val none = AccountPrompt.RecoveryRequest(emptyList(), unreadable = true)
        b.offer(none)
        assertTrue(b.recIds().none { it.endsWith(".wasMe") }, "${b.recIds()}")
        b.screens.actions.recoveryRequestWasMe(none) {}
        assertEquals(listOf(p), b.api.wasMe, "no request")
        assertEquals(emptyList(), b.api.cancels)
        b.crashes.none()
    }

    /** Attack: the unreadable line or the stopped line missing or in another look, Cancel gone on a stopped copy, a press to Settings drawn on a stopped copy. */
    @Test
    fun anUnreadableRequestAndAStoppedCopyAreSaidAndCancelStaysOnAStoppedCopy() {
        val b = Bed()
        b.offer(AccountPrompt.RecoveryRequest(emptyList(), unreadable = true))
        assertEquals(listOf("alert", "unreadable", "settings"), b.recKinds())
        val unreadable = b.line(b.recIds()[1])
        assertEquals(IphoneLineLook.ERROR, unreadable.look)
        assertEquals(keyText(CopyKey.RECOVERY_REQUEST_UNREADABLE), unreadable.text.shown())
        assertEquals(listOf("settings"), b.recPresses().map { kind(it.id) }, "only the way to Settings' recovery")

        val one = request("req-one")
        val stopped = AccountPrompt.RecoveryRequest(listOf(one), stoppedLine = CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, stopped = true)
        b.offer(stopped)
        assertEquals(listOf("alert", "stopped", "line", "cancel", "wasMe"), b.recKinds())
        assertEquals(keyText(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP), b.line(b.recIds()[1]).text.shown())
        assertTrue(b.press(b.cancelOf(stopped, one)).enabled, "Cancel still goes")
        b.tap(b.cancelOf(stopped, one))
        assertSame(one, b.api.cancels.single())

        val beside = AccountPrompt.RecoveryRequest(listOf(one), unreadable = true, stoppedLine = CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, stopped = true)
        b.offer(beside)
        assertEquals(listOf("alert", "stopped", "unreadable", "line", "cancel", "wasMe"), b.recKinds())
        val besideLine = b.line(b.recIds()[2])
        assertEquals(IphoneLineLook.ERROR, besideLine.look)
        assertEquals(keyText(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED_BESIDE), besideLine.text.shown())
        assertEquals(listOf("cancel", "wasMe"), b.recPresses().map { kind(it.id) }, "no press to Settings' recovery")
        b.crashes.none()
    }

    /** The id of the way to Settings' recovery under [p], as drawn now. */
    private fun Bed.recSettingsOf(p: AccountPrompt.RecoveryRequest): String =
        ids().single { it.startsWith("$REC_AT${screens.actions.recoveryPromptNumber(p)}.settings.") }

    private fun unreadableAlone(): AccountPrompt.RecoveryRequest = AccountPrompt.RecoveryRequest(emptyList(), unreadable = true)

    /** Attack: the way to Settings' recovery missing, in another weight or words, drawn twice, on a stopped copy, on a readable prompt, or with the card open. */
    @Test
    fun theWayToSettingsRecoveryStandsUnderTheUnreadableLineOnlyWhereOfferedAndTheCardIsClosed() {
        val b = Bed()
        val p = unreadableAlone()
        b.offer(p)
        assertEquals(listOf("alert", "unreadable", "settings"), b.recKinds())
        val press = b.press(b.recSettingsOf(p))
        assertEquals(IphonePressStyle.SECOND, press.style)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.RECOVERY_SETTINGS).shown(), press.label.shown())
        assertTrue(press.enabled, "free")
        assertEquals(1, b.recPresses().size, "one press")

        b.offer(AccountPrompt.RecoveryRequest(emptyList(), unreadable = true, stoppedLine = CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, stopped = true))
        assertEquals(listOf("alert", "stopped", "unreadable"), b.recKinds(), "a stopped copy")
        b.offer(AccountPrompt.RecoveryRequest(listOf(request("req-one"))))
        assertEquals(listOf("alert", "line", "cancel", "wasMe"), b.recKinds(), "readable")

        // Settings' card Recovery open: the person is there, and the section's other rows stay.
        b.screens.actions.openSettings()
        b.seen()
        b.screens.actions.openRecovery {}
        b.seen()
        assertTrue(b.m.recoveryCardOpen(), "the bed: the card open")
        val q = unreadableAlone()
        b.offer(q)
        assertEquals(listOf("alert", "unreadable"), b.recKinds(), "${b.ids()}")
        b.screens.actions.closeRecovery()
        b.seen()
        assertEquals(listOf("alert", "unreadable", "settings"), b.recKinds(), "the card closed")
        assertEquals(1, b.api.opens, "only the card's own open")
        b.crashes.none()
    }

    /** Attack: the card opened twice, or not at all; the person left where the card cannot be seen; a refusal said nowhere or twice. */
    @Test
    fun theWayToSettingsRecoveryOpensTheCardOnceOnTheSettingsPageAndARefusalIsSaidOnTheCard() {
        val b = Bed()
        val p = unreadableAlone()
        b.offer(p)
        assertFalse(b.m.settingsOnShow(), "the bed: the list")
        b.tap(b.recSettingsOf(p))
        assertEquals(1, b.api.opens, "asked once")
        assertTrue(b.m.settingsOnShow(), "on the Settings page")
        assertTrue(b.m.recoveryCardOpen(), "the card open")
        assertTrue(b.ids().any { it.startsWith(CARD_AT) }, "the card drawn")
        assertFalse("settings" in b.recKinds(), "the person is there")
        var answer: PlainResult? = PlainResult.DONE
        b.screens.actions.openRecoveryFromPrompt(p) { answer = it }
        b.seen()
        assertNull(answer, "nothing asked: null")
        assertEquals(1, b.api.opens, "never twice")

        // A refusal: said where the card's own press says it, on the page the person now stands on.
        b.screens.actions.closeRecovery()
        b.seen()
        b.screens.actions.closeSettings()
        b.seen()
        assertFalse(b.m.settingsOnShow(), "the bed: the list again")
        b.api.openRefusal = PlainResult.UNREACHABLE
        b.screens.actions.openRecoveryFromPrompt(p) { answer = it }
        b.seen()
        assertEquals(PlainResult.UNREACHABLE, answer)
        assertEquals(2, b.api.opens)
        assertTrue(b.m.settingsOnShow(), "the person stands where it is said")
        assertFalse(b.m.recoveryCardOpen())
        assertTrue("${CARD_AT}said" in b.ids(), "said on the card: ${b.ids()}")
        assertFalse("said" in b.recKinds(), "not said twice: ${b.recIds()}")

        // From the Settings page the press asks again.
        b.api.openRefusal = null
        b.tap(b.recSettingsOf(p))
        assertEquals(3, b.api.opens)
        assertTrue(b.m.recoveryCardOpen(), "open now")
        b.crashes.none()
    }

    /** Attack: an open while another ask of the section, of Settings' card Recovery runs; other answers taken while it runs; a mark left, also after a throw. */
    @Test
    fun theWayToSettingsRecoveryWaitsForEveryOtherAskAndHoldsTheSectionOffWhileItRuns() {
        val b = Bed()
        val key = AccountPrompt.KeyChanged("user-k", "Kim")
        val p = unreadableAlone()
        b.offer(key, p)
        val kept = b.press(b.recSettingsOf(p)).tap
        fun asksNone(why: String, opens: Int) {
            kept.press(emptyMap())
            b.seen()
            var answer: PlainResult? = PlainResult.DONE
            b.screens.actions.openRecoveryFromPrompt(p) { answer = it }
            b.seen()
            assertNull(answer, why)
            assertEquals(opens, b.api.opens, why)
        }

        // An answer of the section runs.
        val compare = CompletableDeferred<PlainResult>()
        b.api.compareGate = compare
        b.tap(b.compares().single())
        assertEquals(1, b.api.compared.size, "the bed: the compare runs")
        assertFalse(b.press(b.recSettingsOf(p)).enabled, "off while the section's answer runs")
        asksNone("the section's answer runs", 0)
        b.api.compareGate = null
        compare.complete(PlainResult.FAILED)
        b.seen()
        assertTrue(b.press(b.recSettingsOf(p)).enabled, "on once it ended")

        // An ask of Settings' card Recovery runs.
        b.screens.actions.openSettings()
        b.seen()
        val cardGate = CompletableDeferred<Unit>()
        b.api.openGate = cardGate
        b.screens.actions.openRecovery {}
        b.seen()
        assertEquals(1, b.api.opens, "the bed: the card's open runs")
        assertFalse(b.press(b.recSettingsOf(p)).enabled, "off while the card's ask runs")
        asksNone("the card's ask runs", 1)
        b.api.openGate = null
        cardGate.complete(Unit)
        b.seen()
        assertTrue(b.m.recoveryCardOpen(), "the bed: the card open")
        b.screens.actions.closeRecovery()
        b.seen()

        // The press's own open runs: the section's other answers and the card's asks are held off.
        val own = CompletableDeferred<Unit>()
        b.api.openGate = own
        b.tap(b.recSettingsOf(p))
        assertEquals(2, b.api.opens, "the bed: the press's open runs")
        assertFalse(b.press(b.compares().single()).enabled, "Compare codes off meanwhile")
        b.screens.actions.compareNewKey(key) {}
        b.seen()
        assertEquals(1, b.api.compared.size, "nothing compared meanwhile")
        var card: PlainResult? = PlainResult.DONE
        b.screens.actions.openRecovery { card = it }
        b.seen()
        assertNull(card, "the card asks nothing meanwhile")
        assertEquals(2, b.api.opens, "one at a time")
        b.api.openGate = null
        own.complete(Unit)
        b.seen()
        assertTrue(b.m.recoveryCardOpen(), "opened")
        assertFalse(b.m.promptAsking(), "no mark left")
        assertFalse(b.m.recoveryAwaited, "no mark left")
        assertTrue(b.press(b.compares().single()).enabled, "Compare codes on again")
        b.screens.actions.closeRecovery()
        b.seen()

        // A throw of the engine's call leaves no mark either.
        b.api.openThrows = true
        b.tap(b.recSettingsOf(p))
        assertEquals(3, b.api.opens, "the bed: asked")
        assertFalse(b.m.promptAsking(), "no mark left after a throw")
        assertFalse(b.m.recoveryAwaited, "no mark left after a throw")
        b.api.openThrows = false
        assertTrue(b.press(b.compares().single()).enabled, "free again after a throw")
        assertTrue(b.press(b.recSettingsOf(p)).enabled, "free again after a throw")
    }

    /** The Settings page closed over a recovery screen read earlier, which lists one request: the press stands on the list. */
    private fun Bed.standingWithSettingsClosed(): AccountPrompt.RecoveryRequest {
        assertNotNull(api.fake.script.someoneAsksOperator(AppPlatform.ANDROID), "the bed: a request")
        val p = unreadableAlone()
        offer(p)
        screens.actions.openSettings()
        seen()
        screens.actions.openRecovery {}
        seen()
        assertTrue(m.recoveryCardOpen(), "the bed: the card read once")
        screens.actions.closeSettings()
        seen()
        assertNotNull(api.snapshot.account?.recovery, "the bed: the screen still stands")
        assertFalse(m.settingsOnShow(), "the bed: the list")
        assertEquals(1, api.opens, "the bed: one read")
        return p
    }

    /** Attack: the press over an earlier read only opens Settings and the card keeps that read; two reads at one tap; a read or a Cancel while one runs. */
    @Test
    fun theWayToSettingsRecoveryReadsAgainWhereAnEarlierReadStillStands() {
        val b = Bed()
        val p = b.standingWithSettingsClosed()
        val press = b.press(b.recSettingsOf(p))
        assertTrue(press.enabled, "on over a standing screen")
        val gate = CompletableDeferred<Unit>()
        b.api.openGate = gate
        b.tap(press.id)
        assertEquals(2, b.api.opens, "read again, once")
        assertTrue(b.m.settingsOnShow(), "on the Settings page")

        // While that read runs: no press, no second read, no Cancel of the card.
        assertFalse("settings" in b.recKinds(), "no press while the card stands open")
        var again: PlainResult? = PlainResult.DONE
        b.screens.actions.openRecoveryFromPrompt(p) { again = it }
        b.seen()
        assertNull(again, "no second read meanwhile")
        val listed = assertNotNull(b.api.snapshot.account?.recovery).requests.single()
        val cancel = "${CARD_AT}cancel.${b.screens.actions.recoveryRequestNumber(listed)}"
        assertFalse(b.press(cancel).enabled, "the card's Cancel off meanwhile")
        var cancelled: PlainResult? = PlainResult.DONE
        b.screens.actions.cancelRecoveryRequest(b.screens.actions.recoveryRequestNumber(listed)) { cancelled = it }
        b.seen()
        assertNull(cancelled, "no Cancel meanwhile")
        assertTrue(b.api.cancels.isEmpty(), "nothing cancelled meanwhile")
        assertEquals(2, b.api.opens, "one read at a time")

        b.api.openGate = null
        gate.complete(Unit)
        b.seen()
        assertTrue(b.m.recoveryCardOpen(), "the card open")
        assertFalse(b.m.recoveryAwaited, "no mark left")
        assertFalse(b.m.promptAsking(), "no mark left")
        assertFalse("${CARD_AT}said" in b.ids(), "nothing said over a read that went through")
        assertEquals(listOf(cancel), b.ids().filter { it.startsWith("${CARD_AT}cancel.") }, "the card lists what the read gave")
        assertTrue(b.press(cancel).enabled, "the card's Cancel on again")
        assertEquals(2, b.api.opens)
        b.crashes.none()
    }

    /** Attack: a refused read again said nowhere, twice or off the card; the person left on the list; the earlier list shown with no line. */
    @Test
    fun aRefusedReadAgainOverAnEarlierReadIsSaidOnceOnTheCard() {
        val b = Bed()
        val p = b.standingWithSettingsClosed()
        b.api.openRefusal = PlainResult.UNREACHABLE
        var answer: PlainResult? = null
        b.screens.actions.openRecoveryFromPrompt(p) { answer = it }
        b.seen()
        assertEquals(PlainResult.UNREACHABLE, answer)
        assertEquals(2, b.api.opens, "read again, once")
        assertTrue(b.m.settingsOnShow(), "the person stands on Settings")
        assertTrue(b.m.recoveryCardOpen(), "the earlier list stands")
        assertEquals(1, b.ids().count { it == "${CARD_AT}said" }, "said once on the card: ${b.ids()}")
        assertFalse("said" in b.recKinds(), "not said in the section: ${b.recIds()}")
        assertFalse(b.m.recoveryAwaited, "no mark left")
        assertFalse(b.m.promptAsking(), "no mark left")

        // A read that goes through then: no line stands over it.
        b.api.openRefusal = null
        b.screens.actions.closeSettings()
        b.seen()
        b.tap(b.recSettingsOf(p))
        assertEquals(3, b.api.opens)
        assertTrue(b.m.recoveryCardOpen())
        assertFalse("${CARD_AT}said" in b.ids(), "nothing said over the read that went through: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: a throw of the read again leaving a mark or the person off Settings, or said or escaping otherwise than from the list. */
    @Test
    fun aThrowOfTheReadAgainOverAnEarlierReadEndsAsAThrowFromTheList() {
        // From the list with no screen standing: the measure.
        val a = Bed()
        val q = unreadableAlone()
        a.offer(q)
        a.api.openThrows = true
        a.tap(a.recSettingsOf(q))
        assertEquals(1, a.api.opens, "the bed: asked")
        assertTrue(a.m.settingsOnShow(), "the bed: Settings")
        val saidFromList = a.m.saidIn(a.api.snapshot, SaidSection.RECOVERY) != null
        val escapedFromList = a.crashes.seen.size

        val b = Bed()
        val p = b.standingWithSettingsClosed()
        b.api.openThrows = true
        b.tap(b.recSettingsOf(p))
        assertEquals(2, b.api.opens, "read again, once")
        assertTrue(b.m.settingsOnShow(), "Settings stands after a throw")
        assertFalse(b.m.recoveryAwaited, "no mark of the card")
        assertFalse(b.m.promptAsking(), "no mark of the section")
        assertEquals(saidFromList, b.m.saidIn(b.api.snapshot, SaidSection.RECOVERY) != null, "said as from the list")
        assertEquals(escapedFromList, b.crashes.seen.size, "escapes as from the list: ${b.crashes.seen}")
        b.api.openThrows = false
        b.screens.actions.closeSettings()
        b.seen()
        assertTrue(b.press(b.recSettingsOf(p)).enabled, "on again after a throw")
    }

    /** Attack: a kept press that opens the card after a lock, a new content, or for a prompt that no longer offers the way. */
    @Test
    fun aKeptWayToSettingsRecoveryAsksNothingAfterALockANewContentOrAPictureThatNoLongerOffersIt() {
        val b = Bed()
        val p = unreadableAlone()
        b.offer(p)
        var kept = b.press(b.recSettingsOf(p)).tap
        fun keptAsk(why: String) {
            kept.press(emptyMap())
            b.seen()
            assertEquals(0, b.api.opens, why)
            assertFalse(b.m.settingsOnShow(), "$why: the page as it was")
        }

        // A lock.
        b.relock()
        assertTrue(b.press(b.recSettingsOf(p)).enabled, "the bed: drawn again")
        keptAsk("after a lock")

        // A new content.
        kept = b.press(b.recSettingsOf(p)).tap
        b.api.handAnother()
        b.seen()
        assertTrue(b.press(b.recSettingsOf(p)).enabled, "the bed: drawn again")
        keptAsk("after a new content")

        // Pictures in which that prompt no longer offers the way: a stopped copy, a readable prompt, none.
        kept = b.press(b.recSettingsOf(p)).tap
        val stopped = AccountPrompt.RecoveryRequest(emptyList(), unreadable = true, stoppedLine = CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, stopped = true)
        val answers = ArrayList<PlainResult?>()
        for (picture in listOf(listOf<AccountPrompt>(stopped), listOf(AccountPrompt.RecoveryRequest(listOf(request("req-one")))), emptyList())) {
            b.offer(*picture.toTypedArray())
            keptAsk("a picture of ${picture.size}")
            b.screens.actions.openRecoveryFromPrompt(p) { answers += it }
            b.screens.actions.openRecoveryFromPrompt(stopped) { answers += it }
            b.seen()
        }
        assertEquals(List<PlainResult?>(6) { null }, answers, "nothing asked: null")
        assertEquals(0, b.api.opens)

        // A press drawn now asks, once.
        val now = unreadableAlone()
        b.offer(now)
        b.tap(b.recSettingsOf(now))
        assertEquals(1, b.api.opens)
        assertTrue(b.m.recoveryCardOpen())
        b.crashes.none()
    }

    /** Attack: the press drawn, or its act asking, under a page that hides the section. */
    @Test
    fun theWayToSettingsRecoveryIsNotOnAndAsksNothingUnderAPageThatHidesTheSection() {
        val b = Bed()
        val p = unreadableAlone()
        b.offer(p)
        val kept = b.press(b.recSettingsOf(p)).tap
        b.api.comparing = CompareScreen.Waiting("user-k", "Kim")
        b.seen()
        val s = b.api.snapshot
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "the bed: the section hidden")
        assertFalse(b.press(b.recSettingsOf(p)).enabled, "not on under the comparison")
        kept.press(emptyMap())
        b.seen()
        var answer: PlainResult? = PlainResult.DONE
        b.screens.actions.openRecoveryFromPrompt(p) { answer = it }
        b.seen()
        assertNull(answer, "nothing asked: null")
        assertEquals(0, b.api.opens)
        assertFalse(b.m.settingsOnShow(), "the page as it was")
        b.api.comparing = null
        b.seen()
        assertTrue(b.press(b.recSettingsOf(p)).enabled, "drawn again once the page went")
        b.crashes.none()
    }

    /** Attack: a press drawn on or a kept press that asks while busy, while another ask runs, or under a page that hides the section. */
    @Test
    fun theRecoveryPressesAreOffAndKeptPressesAskNothingWhileBusyWhileAnotherAskRunsAndUnderAHidingPage() {
        val b = Bed()
        val one = request("req-one")
        val p = AccountPrompt.RecoveryRequest(listOf(one))
        val key = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(key, p)
        assertEquals(2, b.recPresses().size, "the bed: two presses")
        assertTrue(b.recPresses().all { it.enabled }, "free")
        val cancel = b.press(b.cancelOf(p, one)).tap
        val wasMe = b.press(b.wasMeOf(p)).tap
        fun keptAsk() {
            cancel.press(emptyMap())
            wasMe.press(emptyMap())
            b.seen()
            b.screens.actions.cancelPromptedRecoveryRequest(p, one) {}
            b.screens.actions.recoveryRequestWasMe(p) {}
        }
        fun nothing(why: String) {
            assertEquals(emptyList(), b.api.cancels, why)
            assertEquals(emptyList(), b.api.wasMe, why)
        }

        // Busy.
        b.api.busy = true
        b.seen()
        assertTrue(b.recPresses().none { it.enabled }, "off while busy")
        keptAsk()
        nothing("busy")
        b.api.busy = false
        b.seen()

        // Another ask of the section.
        val gate = CompletableDeferred<PlainResult>()
        b.api.compareGate = gate
        b.tap(b.compares().single())
        assertEquals(1, b.api.compared.size, "the bed: asked")
        assertTrue(b.recPresses().none { it.enabled }, "off while the comparison is awaited")
        keptAsk()
        nothing("the section's ask")
        b.api.compareGate = null
        gate.complete(PlainResult.STALE)
        b.seen()
        assertTrue(b.recPresses().all { it.enabled }, "after the answer")

        // An ask of its own kind: one at a time.
        val cancelGate = CompletableDeferred<PlainResult>()
        b.api.cancelGate = cancelGate
        b.tap(b.cancelOf(p, one))
        assertEquals(listOf(one), b.api.cancels, "the bed: asked")
        assertTrue(b.recPresses().none { it.enabled }, "off while its cancel is awaited")
        keptAsk()
        assertEquals(listOf(one), b.api.cancels, "one at a time")
        assertEquals(emptyList(), b.api.wasMe, "one at a time")
        b.api.cancelGate = null
        cancelGate.complete(PlainResult.DONE)
        b.seen()
        b.api.cancels.clear()

        // A create of the Sharing page.
        b.open()
        val createGate = CompletableDeferred<VaultActionResult>()
        b.api.createGate = createGate
        b.press(CREATE).tap.press(mapOf(NAME to "Team"))
        b.seen()
        assertEquals(1, b.api.created, "the bed: the create asked")
        assertTrue(b.recPresses().none { it.enabled }, "off while the create is awaited")
        keptAsk()
        nothing("the create")
        createGate.complete(VaultActionResult.DONE)
        b.seen()
        b.screens.actions.closeSharing()
        b.seen()

        // An ask of Settings' card Recovery.
        b.screens.actions.openSettings()
        b.seen()
        assertTrue(b.m.settingsOnShow(), "the bed: Settings")
        val openGate = CompletableDeferred<Unit>()
        b.api.openGate = openGate
        b.screens.actions.openRecovery {}
        b.seen()
        assertTrue(b.m.recoveryAwaited, "the bed: the card's ask awaited")
        assertEquals(2, b.recPresses().size, "the bed: drawn on Settings")
        assertTrue(b.recPresses().none { it.enabled }, "off while the card's ask is awaited")
        keptAsk()
        nothing("the card's ask")
        b.api.openGate = null
        openGate.complete(Unit)
        b.seen()
        b.screens.actions.closeRecovery()
        b.seen()
        b.screens.actions.closeSettings()
        b.seen()
        assertTrue(b.recPresses().all { it.enabled }, "free again")

        // The comparison's page in front.
        b.api.comparing = CompareScreen.Waiting("user-k", "Kim")
        b.seen()
        assertTrue(b.recPresses().none { it.enabled }, "off under the comparison")
        keptAsk()
        nothing("the comparison")
        b.api.comparing = null
        b.seen()

        // The Links page in front.
        b.open()
        b.screens.actions.openLinks {}
        b.seen()
        val s = b.api.snapshot
        assertNotNull(s.account?.links, "the bed: the links stand")
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "the bed: the Links page stands")
        keptAsk()
        nothing("the links")
        b.crashes.none()
    }

    /** Attack: a refusal said nowhere, under another prompt, under a renewed object, after its object went, or after a lock. */
    @Test
    fun aRefusedCancelIsSaidUnderItsPromptObjectAndGoesWithIt() {
        val b = Bed()
        val one = request("req-one")
        val p = AccountPrompt.RecoveryRequest(listOf(one))
        val key = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(key, p)
        b.api.cancelAnswer = PlainResult.FAILED
        b.tap(b.cancelOf(p, one))
        assertEquals(listOf(one), b.api.cancels, "the bed: asked")
        assertEquals(listOf("alert", "said", "line", "cancel", "wasMe"), b.recKinds())
        val said = b.line(b.recIds()[1])
        assertEquals(IphoneLineLook.ERROR, said.look)
        val s = b.api.snapshot
        val words = b.m.wordsFor(PlainResult.FAILED) ?: Words.ofResult()
        assertEquals(assertNotNull(IphoneSentences.said(Said(b.m.placeOf(s), PlainResult.FAILED, words))).shown(), said.text.shown())
        assertNull(b.m.saidOn(s), "said once, under the prompt")
        assertEquals(emptyList(), b.saids(), "not under the changed key")
        assertTrue(b.press(b.cancelOf(p, one)).enabled, "can be pressed again")

        // Renewed with the same row: nothing under the new object, nor under the first when it stands again.
        b.offer(key, AccountPrompt.RecoveryRequest(listOf(one)))
        assertFalse("said" in b.recKinds(), "${b.recIds()}")
        b.offer(key, p)
        assertFalse("said" in b.recKinds(), "gone with its object: ${b.recIds()}")

        // An answer that arrives once its object went is kept nowhere.
        val gate = CompletableDeferred<PlainResult>()
        b.api.cancelGate = gate
        b.tap(b.cancelOf(p, one))
        assertEquals(2, b.api.cancels.size, "the bed: asked again")
        b.offer(key)
        b.api.cancelGate = null
        gate.complete(PlainResult.FAILED)
        b.seen()
        b.offer(key, p)
        assertFalse("said" in b.recKinds(), "kept nowhere: ${b.recIds()}")
        assertNull(b.m.recoveryPromptSaid(p))

        // A lock lets it go.
        b.tap(b.cancelOf(p, one))
        assertTrue("said" in b.recKinds(), "the bed: said")
        b.m.lock()
        b.seen()
        assertNull(b.m.recoveryPromptSaid(p), "gone with the lock")
        b.crashes.none()
    }

    /** Attack: two Cancels for one request on one page; two cancels of one request at once from the section and the card. */
    @Test
    fun withSettingsRecoveryCardOpenTheSectionLeavesTheCardsRequestsToItAndOneCancelRunsAtATime() {
        val b = Bed()
        val p = b.asked()
        val row = p.requests.single()
        assertEquals(listOf("alert", "line", "cancel", "wasMe"), b.recKinds(), "the card closed: whole")
        val kept = b.press(b.cancelOf(p, row)).tap
        val keptWasMe = b.press(b.wasMeOf(p)).tap
        fun cancels(): List<String> = b.all().filterIsInstance<IphoneRow.Press>().map { it.id }
            .filter { (it.startsWith(REC_AT) && it.endsWith(".cancel")) || it.startsWith("${CARD_AT}cancel.") }

        b.screens.actions.openRecovery {}
        b.seen()
        val listed = assertNotNull(b.api.snapshot.account?.recovery?.requests?.singleOrNull(), "the bed: the card lists the request")
        assertEquals(row.requestId, listed.requestId, "the bed: the same request")
        assertEquals(listOf("alert", "wasMe"), b.recKinds(), "${b.ids()}")
        val n = b.screens.actions.recoveryRequestNumber(listed)
        assertEquals(listOf("${CARD_AT}cancel.$n"), cancels(), "one Cancel on the page")
        kept.press(emptyMap())
        keptWasMe.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.cancels, "a kept press of the section")
        assertEquals(listOf(p), b.api.wasMe, "This was me stays the prompt's own with the card open")

        b.screens.actions.closeRecovery()
        b.seen()
        assertNull(b.api.snapshot.account?.recovery, "the bed: the card closed")
        assertEquals(listOf("alert", "line", "cancel", "wasMe"), b.recKinds(), "whole again")

        // A cancel of the section holds off the card's own Cancel.
        val gate = CompletableDeferred<PlainResult>()
        b.api.cancelGate = gate
        b.tap(b.cancelOf(p, row))
        assertSame(row, b.api.cancels.single(), "asked from the section")
        b.screens.actions.openRecovery {}
        b.seen()
        val again = assertNotNull(b.api.snapshot.account?.recovery?.requests?.singleOrNull(), "the bed: the card open again")
        val m = b.screens.actions.recoveryRequestNumber(again)
        assertFalse(b.press("${CARD_AT}cancel.$m").enabled, "the card's Cancel off while the section's runs")
        var answer: PlainResult? = PlainResult.DONE
        b.screens.actions.cancelRecoveryRequest(m) { answer = it }
        assertNull(answer, "nothing asked: null")
        assertEquals(1, b.api.cancels.size, "one at a time")
        b.api.cancelGate = null
        gate.complete(PlainResult.DONE)
        b.seen()
        assertTrue(b.press("${CARD_AT}cancel.$m").enabled, "on once it ended")
        b.tap("${CARD_AT}cancel.$m")
        assertEquals(2, b.api.cancels.size, "the card's own Cancel")
        assertEquals(row.requestId, b.api.cancels[1].requestId)
        b.crashes.none()
    }

    /** Attack: the stopped line or the unreadable line left out while Settings' card Recovery is open, in another look, or said twice. */
    @Test
    fun withSettingsRecoveryCardOpenTheSectionStillSaysTheStoppedAndTheUnreadableLines() {
        val b = Bed()
        val row = b.asked().requests.single()
        val p = AccountPrompt.RecoveryRequest(listOf(row), unreadable = true, stoppedLine = CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, stopped = true)
        b.offer(p)
        val whole = listOf("alert", "stopped", "unreadable", "line", "cancel", "wasMe")
        assertEquals(whole, b.recKinds(), "the card closed")
        val stoppedText = keyText(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP)
        val unreadableText = keyText(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED_BESIDE)

        b.screens.actions.openRecovery {}
        b.seen()
        assertTrue(b.m.recoveryCardOpen(), "the bed: the card open")
        assertEquals(row.requestId, assertNotNull(b.api.snapshot.account?.recovery?.requests?.singleOrNull(), "the bed: the card lists it").requestId)
        assertEquals(listOf("alert", "stopped", "unreadable", "wasMe"), b.recKinds(), "${b.ids()}")
        val rec = b.recIds()
        val stopped = b.line(rec[1])
        assertEquals(IphoneLineLook.PLAIN, stopped.look)
        assertEquals(stoppedText, stopped.text.shown())
        val unreadable = b.line(rec[2])
        assertEquals(IphoneLineLook.ERROR, unreadable.look)
        assertEquals(unreadableText, unreadable.text.shown())
        val lines = b.all().filterIsInstance<IphoneRow.Line>()
        assertEquals(listOf(rec[1]), lines.filter { it.text.shown() == stoppedText }.map { it.id }, "said once on the page")
        assertEquals(listOf(rec[2]), lines.filter { it.text.shown() == unreadableText }.map { it.id }, "said once on the page")

        b.screens.actions.closeRecovery()
        b.seen()
        assertNull(b.api.snapshot.account?.recovery, "the bed: the card closed")
        assertEquals(whole, b.recKinds(), "as before")
        assertEquals(emptyList(), b.api.cancels, "nothing asked")
        assertEquals(emptyList(), b.api.wasMe, "nothing asked")
        b.crashes.none()
    }

    /**
     * Attack: This was me missing or refused while the card is open, a row or a Cancel drawn for a request the card lists,
     * This was me sent for another object or twice, a kept press asking after a renewal or while the card's own ask runs.
     */
    @Test
    fun withSettingsRecoveryCardOpenThisWasMeStandsAndAnswersThatVeryPromptOnce() {
        val b = Bed()
        val p = b.asked()
        val row = p.requests.single()
        b.screens.actions.openRecovery {}
        b.seen()
        val listed = assertNotNull(b.api.snapshot.account?.recovery?.requests?.singleOrNull(), "the bed: the card lists the request")
        assertEquals(row.requestId, listed.requestId, "the bed: the same request")
        assertEquals(listOf("alert", "wasMe"), b.recKinds(), "${b.ids()}")
        assertEquals(listOf(b.wasMeOf(p)), b.recPresses().map { it.id }, "no Cancel of the section")
        val press = b.press(b.wasMeOf(p))
        assertEquals(keyText(CopyKey.RECOVERY_REQUEST_WAS_ME), press.label.shown())
        assertTrue(press.enabled && !press.busy, "free")
        val kept = press.tap
        b.tap(b.wasMeOf(p))
        assertEquals(1, b.api.wasMe.size, "once")
        assertSame(p, b.api.wasMe.single(), "that very object")

        // Renewed by the engine with the very same row: a kept press asks nothing, the renewed one's own press answers it.
        val renewed = AccountPrompt.RecoveryRequest(listOf(row))
        b.offer(renewed)
        assertTrue(b.m.recoveryCardOpen(), "the bed: the card still open")
        kept.press(emptyMap())
        b.seen()
        var answer: PlainResult? = PlainResult.DONE
        b.screens.actions.recoveryRequestWasMe(p) { answer = it }
        assertNull(answer, "nothing asked: null")
        assertEquals(listOf(p), b.api.wasMe, "renewed")
        b.tap(b.wasMeOf(renewed))
        assertEquals(2, b.api.wasMe.size)
        assertSame(renewed, b.api.wasMe[1], "the renewed prompt itself")

        // The card's own Cancel awaited: This was me is off and asks nothing.
        val n = b.screens.actions.recoveryRequestNumber(assertNotNull(b.api.snapshot.account?.recovery?.requests?.singleOrNull()))
        val gate = CompletableDeferred<PlainResult>()
        b.api.cancelGate = gate
        b.tap("${CARD_AT}cancel.$n")
        assertTrue(b.m.recoveryAwaited, "the bed: the card's ask awaited")
        assertFalse(b.press(b.wasMeOf(renewed)).enabled, "off while the card's ask runs")
        val keptRenewed = b.press(b.wasMeOf(renewed)).tap
        keptRenewed.press(emptyMap())
        b.seen()
        answer = PlainResult.DONE
        b.screens.actions.recoveryRequestWasMe(renewed) { answer = it }
        assertNull(answer, "nothing asked while the card's ask runs")
        assertEquals(2, b.api.wasMe.size, "nothing asked while the card's ask runs")
        b.api.cancelGate = null
        gate.complete(PlainResult.DONE)
        b.seen()
        assertTrue(b.press(b.wasMeOf(renewed)).enabled, "on once it ended")
        b.crashes.none()
    }

    /** Attack: a request drawn with two Cancels while a page opens over Settings with the card open, or with no Cancel at all. */
    @Test
    fun aPageOpeningOverSettingsWithTheRecoveryCardOpenDrawsEachRequestWithOneCancel() {
        val b = Bed()
        val p = b.asked()
        val row = p.requests.single()
        val kept = b.press(b.cancelOf(p, row)).tap
        fun cancels(): List<String> = b.all().filterIsInstance<IphoneRow.Press>().map { it.id }
            .filter { (it.startsWith(REC_AT) && it.endsWith(".cancel")) || it.startsWith("${CARD_AT}cancel.") }
        b.screens.actions.openRecovery {}
        b.seen()
        val listed = assertNotNull(b.api.snapshot.account?.recovery?.requests?.singleOrNull(), "the bed: the card lists the request")
        assertEquals(row.requestId, listed.requestId, "the bed: the same request")
        val card = "${CARD_AT}cancel.${b.screens.actions.recoveryRequestNumber(listed)}"
        assertEquals(listOf(card), cancels(), "the bed: the card's Cancel alone")

        // A Trash opening runs over Settings: the page still draws Settings with its card.
        val gate = CompletableDeferred<ActionResult>()
        b.api.trashGate = gate
        b.screens.actions.openTrash {}
        b.seen()
        assertEquals(1, b.api.trashOpens, "the bed: the Trash's opening asked")
        assertFalse(gate.isCompleted, "the bed: the Trash's opening runs")
        assertTrue("${CARD_AT}title" in b.ids(), "the bed: the page still draws the card: ${b.ids()}")
        assertEquals(listOf(card), cancels(), "one Cancel while the Trash opens: ${b.ids()}")
        kept.press(emptyMap())
        b.seen()
        var answer: PlainResult? = PlainResult.DONE
        b.screens.actions.cancelPromptedRecoveryRequest(p, row) { answer = it }
        assertNull(answer, "the card draws the request: null")
        assertEquals(emptyList(), b.api.cancels, "the section's Cancel asks nothing")
        b.api.trashGate = null
        gate.complete(ActionResult.NotDone(null))
        b.seen()
        assertNull(b.m.contentState.value?.trash, "the bed: no Trash opened")
        assertEquals(listOf(card), cancels(), "Settings again")

        // An item's page over Settings: the card is not drawn, so the section draws the request with its Cancel.
        val fakeContent = assertNotNull(b.api.fake.fakeContent, "the bed: the vault is open")
        fakeContent.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        b.screens.actions.openItem(fakeContent.state.items.single().itemId)
        b.seen()
        assertNotNull(b.m.itemOnShowDetail(), "the bed: the item's page")
        assertEquals(listOf(b.cancelOf(p, row)), cancels(), "one Cancel under the item's page: ${b.ids()}")
        b.tap(b.cancelOf(p, row))
        assertSame(row, b.api.cancels.single(), "asked from the section")
        b.screens.actions.closeItem()
        b.seen()
        assertEquals(listOf(card), cancels(), "the card's again")
        b.crashes.none()
    }

    // ---- a changed recovery key and Keep that ----

    /** One answer the fake took: the prompt object, keep, and the text it was sent with. */
    private class Asked<P>(val prompt: P, val keep: Boolean, val word: String)

    private fun Bed.rkAt(p: AccountPrompt.RecoveryKeyChanged): String = "$RK_AT${screens.actions.operatorPromptNumber(p)}"
    private fun Bed.koAt(p: AccountPrompt.KeepOperatorRecovery): String = "$KO_AT${screens.actions.operatorPromptNumber(p)}"
    private fun Bed.rkKinds(): List<String> = ids().filter { it.startsWith(RK_AT) }.map { kind(it, RK_AT) }
    private fun Bed.koKinds(): List<String> = ids().filter { it.startsWith(KO_AT) }.map { kind(it, KO_AT) }
    private fun Bed.operatorPresses(): List<IphoneRow.Press> =
        all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(RK_AT) || it.id.startsWith(KO_AT) }
    private fun Bed.asksNone(why: String) {
        assertEquals(0, api.keyAnswers.size + api.keyLaters.size + api.keepAnswers.size + api.notNows.size, why)
    }

    /** Every model act of the two kinds, for these objects, each with a text: none of them may ask while the case says so. */
    private fun Bed.everyAct(rk: AccountPrompt.RecoveryKeyChanged, ko: AccountPrompt.KeepOperatorRecovery): List<Any?> {
        val answers = ArrayList<Any?>()
        screens.actions.answerRecoveryKeyChanged(rk, false, WORD_A) { answers += it }
        screens.actions.answerRecoveryKeyChanged(rk, true, WORD_A) { answers += it }
        screens.actions.recoveryKeyChangedLater(rk) { answers += it }
        screens.actions.answerKeepOperatorRecovery(ko, true, WORD_B) { answers += it }
        screens.actions.answerKeepOperatorRecovery(ko, false, WORD_B) { answers += it }
        screens.actions.keepOperatorRecoveryNotNow(ko) { answers += it }
        seen()
        return answers
    }

    /** The vault's pages drawn on one form kept across reads, so that a field's reset number can be followed. */
    private class Held(val b: Bed) {
        val form = IphoneForm(b.m, null, {}, {})

        fun rows(): List<IphoneRow> {
            val s = b.api.snapshot
            val list = IphoneVaultRows.open(form, b.m, "case", { s }, b.screens.actions) { it }
            return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        }

        fun reset(id: String): Int = assertIs<IphoneRow.Input>(rows().single { it.id == id }, id).reset

        fun press(id: String, typed: Map<String, String>) {
            assertIs<IphoneRow.Press>(rows().single { it.id == id }, id).tap.press(typed)
            b.seen()
        }
    }

    /** Attack: a row missing, out of Android's order or weight, in other words; an id with the server's name; the quiet line counting these kinds. */
    @Test
    fun aChangedRecoveryKeyAndKeepThatStandWithTheirLinesFieldAndPressesInAndroidsOrder() {
        val b = Bed()
        val rk = AccountPrompt.RecoveryKeyChanged(hearth())
        val ko = AccountPrompt.KeepOperatorRecovery(hearth())
        b.offer(rk, ko)
        val ids = b.ids()
        assertTrue(TITLE in ids, "$ids")
        assertFalse(IphoneVaultRows.ABOVE_MORE in ids, "$ids")
        assertEquals(listOf("title", "body", "field", "turnOff", "keep", "later"), b.rkKinds(), "$ids")
        assertEquals(listOf("question", "notNow", "field", "keep", "turnOff"), b.koKinds(), "$ids")
        assertTrue(ids.indexOf(TITLE) < ids.indexOfFirst { it.startsWith(RK_AT) }, "under the section's title")
        assertTrue(ids.none { it.contains("Hearth") || it.contains("hearth") }, "no server in an id: $ids")
        val r = b.rkAt(rk)
        val k = b.koAt(ko)
        assertNotEquals(r.removePrefix(RK_AT), k.removePrefix(KO_AT), "a number per object")

        assertEquals(IphoneSentences.line(rk.title).shown(), assertIs<IphoneRow.Title>(b.row("$r.title")).text.shown())
        assertEquals(keyText(rk.body), b.line("$r.body").text.shown())
        assertEquals(IphoneSentences.line(ko.question).shown(), b.line("$k.question").text.shown())
        for (field in listOf("$r.field", "$k.field")) {
            val input = assertIs<IphoneRow.Input>(b.row(field), field)
            assertEquals(IphoneInputKind.MASTER_PASSWORD, input.kind, field)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD).shown(), input.label.shown(), field)
        }
        fun check(id: String, key: CopyKey, style: IphonePressStyle, sends: List<String>) {
            val p = b.press(id)
            assertEquals(keyText(key), p.label.shown(), id)
            assertEquals(style, p.style, id)
            assertEquals(sends, p.sends, id)
            assertEquals(emptyList(), p.mayBeEmpty, id)
            assertTrue(p.enabled, id)
        }
        check("$r.turnOff", CopyKey.RECOVERY_KEY_CHANGED_TURN_OFF, IphonePressStyle.MAIN, listOf("$r.field"))
        check("$r.keep", CopyKey.RECOVERY_KEY_CHANGED_KEEP, IphonePressStyle.SECOND, listOf("$r.field"))
        check("$r.later", CopyKey.RECOVERY_KEY_CHANGED_LATER, IphonePressStyle.QUIET, emptyList())
        check("$k.notNow", CopyKey.KEEP_OPERATOR_NOT_NOW, IphonePressStyle.MAIN, emptyList())
        check("$k.keep", CopyKey.KEEP_OPERATOR_KEEP, IphonePressStyle.SECOND, listOf("$k.field"))
        check("$k.turnOff", CopyKey.KEEP_OPERATOR_TURN_OFF, IphonePressStyle.QUIET, listOf("$k.field"))

        // The quiet line: not for these two kinds alone, still for another kind beside them.
        b.offer(rk)
        assertFalse(IphoneVaultRows.ABOVE_MORE in b.ids(), "${b.ids()}")
        b.offer(ko)
        assertFalse(IphoneVaultRows.ABOVE_MORE in b.ids(), "${b.ids()}")
        b.offer(rk, undrawn(), ko)
        assertFalse(IphoneVaultRows.ABOVE_MORE in b.ids(), "${b.ids()}")
        assertEquals(1, b.ids().count { it.startsWith(FINISH_AT) }, "${b.ids()}")
        assertEquals(6, b.rkKinds().size, "drawn beside it")
        assertEquals(5, b.koKinds().size, "drawn beside it")
        b.asksNone("drawing asks nothing")
        b.crashes.none()
    }

    /** Attack: the text sent with the wrong prompt or keep turned the wrong way; Later reading a field; an empty field sending. */
    @Test
    fun eachPressSendsItsOwnPromptWithItsOwnFieldAndKeepTurnedItsOwnWay() {
        val b = Bed()
        val rk = AccountPrompt.RecoveryKeyChanged(hearth())
        val ko = AccountPrompt.KeepOperatorRecovery(hearth())
        b.offer(rk, ko)
        val r = b.rkAt(rk)
        val k = b.koAt(ko)
        val typed = mapOf("$r.field" to WORD_A, "$k.field" to WORD_B)
        fun push(id: String, t: Map<String, String> = typed) {
            b.press(id).tap.press(t)
            b.seen()
        }

        push("$r.turnOff")
        push("$r.keep")
        assertEquals(2, b.api.keyAnswers.size)
        assertSame(rk, b.api.keyAnswers[0].prompt)
        assertFalse(b.api.keyAnswers[0].keep, "Turn off")
        assertEquals(WORD_A, b.api.keyAnswers[0].word)
        assertSame(rk, b.api.keyAnswers[1].prompt)
        assertTrue(b.api.keyAnswers[1].keep, "Keep")
        assertEquals(WORD_A, b.api.keyAnswers[1].word)
        push("$r.later", emptyMap())
        assertEquals(listOf(rk), b.api.keyLaters.toList())
        assertEquals(2, b.api.keyAnswers.size, "Later sends nothing")

        push("$k.keep")
        push("$k.turnOff")
        assertEquals(2, b.api.keepAnswers.size)
        assertSame(ko, b.api.keepAnswers[0].prompt)
        assertTrue(b.api.keepAnswers[0].keep, "Keep")
        assertEquals(WORD_B, b.api.keepAnswers[0].word)
        assertSame(ko, b.api.keepAnswers[1].prompt)
        assertFalse(b.api.keepAnswers[1].keep, "Turn off")
        assertEquals(WORD_B, b.api.keepAnswers[1].word)
        push("$k.notNow", emptyMap())
        assertEquals(listOf(ko), b.api.notNows.toList())
        assertEquals(2, b.api.keyAnswers.size, "nothing of the other kind")
        assertEquals(1, b.api.keyLaters.size, "nothing of the other kind")

        // An empty field, or only the other kind's field: nothing.
        for (id in listOf("$r.turnOff", "$r.keep")) {
            push(id, emptyMap())
            push(id, mapOf("$r.field" to ""))
            push(id, mapOf("$k.field" to WORD_B))
        }
        for (id in listOf("$k.keep", "$k.turnOff")) {
            push(id, emptyMap())
            push(id, mapOf("$k.field" to ""))
            push(id, mapOf("$r.field" to WORD_A))
        }
        assertEquals(2, b.api.keyAnswers.size, "an empty field sends nothing")
        assertEquals(2, b.api.keepAnswers.size, "an empty field sends nothing")
        val answers = ArrayList<Any?>()
        b.screens.actions.answerRecoveryKeyChanged(rk, false, "") { answers += it }
        b.screens.actions.answerKeepOperatorRecovery(ko, true, "") { answers += it }
        // A prompt object that does not stand, with a text: nothing.
        b.screens.actions.answerRecoveryKeyChanged(AccountPrompt.RecoveryKeyChanged(hearth()), false, WORD_A) { answers += it }
        b.screens.actions.answerKeepOperatorRecovery(AccountPrompt.KeepOperatorRecovery(hearth()), true, WORD_B) { answers += it }
        b.screens.actions.recoveryKeyChangedLater(AccountPrompt.RecoveryKeyChanged(hearth())) { answers += it }
        b.screens.actions.keepOperatorRecoveryNotNow(AccountPrompt.KeepOperatorRecovery(hearth())) { answers += it }
        b.seen()
        assertEquals(List(6) { null }, answers.toList(), "nothing asked: null")
        assertEquals(2, b.api.keyAnswers.size)
        assertEquals(2, b.api.keepAnswers.size)
        assertEquals(1, b.api.keyLaters.size)
        assertEquals(1, b.api.notNows.size)
        b.crashes.none()
    }

    /** Attack: a field or a press that sends drawn on a stopped copy; an answer sent on a stopped copy by a kept press or the model's act. */
    @Test
    fun onAStoppedCopyOnlyTheQuietAnswerAndTheStoppedLineStand() {
        val b = Bed()
        val live = AccountPrompt.RecoveryKeyChanged(hearth())
        val liveKo = AccountPrompt.KeepOperatorRecovery(hearth())
        b.offer(live, liveKo)
        val lr = b.rkAt(live)
        val lk = b.koAt(liveKo)
        val keptOff = b.press("$lr.turnOff").tap
        val keptKeep = b.press("$lk.keep").tap

        val rk = AccountPrompt.RecoveryKeyChanged(hearth(), CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN)
        val ko = AccountPrompt.KeepOperatorRecovery(hearth(), CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN)
        b.offer(rk, ko)
        assertEquals(listOf("title", "body", "stopped", "later"), b.rkKinds(), "${b.ids()}")
        assertEquals(listOf("question", "stopped", "notNow"), b.koKinds(), "${b.ids()}")
        val r = b.rkAt(rk)
        val k = b.koAt(ko)
        assertEquals(keyText(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN), b.line("$r.stopped").text.shown())
        assertEquals(keyText(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN), b.line("$k.stopped").text.shown())
        assertTrue(b.operatorPresses().all { it.enabled }, "the quiet answers stay on")
        assertTrue(b.all().none { it is IphoneRow.Input && (it.id.startsWith(RK_AT) || it.id.startsWith(KO_AT)) }, "no field")

        keptOff.press(mapOf("$lr.field" to WORD_A, "$r.field" to WORD_A))
        keptKeep.press(mapOf("$lk.field" to WORD_B, "$k.field" to WORD_B))
        b.seen()
        val answers = ArrayList<Any?>()
        b.screens.actions.answerRecoveryKeyChanged(rk, false, WORD_A) { answers += it }
        b.screens.actions.answerRecoveryKeyChanged(rk, true, WORD_A) { answers += it }
        b.screens.actions.answerKeepOperatorRecovery(ko, true, WORD_B) { answers += it }
        b.screens.actions.answerKeepOperatorRecovery(ko, false, WORD_B) { answers += it }
        b.seen()
        assertEquals(List(4) { null }, answers.toList())
        assertEquals(0, b.api.keyAnswers.size + b.api.keepAnswers.size, "nothing sent on a stopped copy")

        b.tap("$r.later")
        b.tap("$k.notNow")
        assertEquals(listOf(rk), b.api.keyLaters.toList())
        assertEquals(listOf(ko), b.api.notNows.toList())
        b.crashes.none()
    }

    /** Attack: a text outliving its call, a lock or its prompt object; read from the other kind's field; standing in an id or a line. */
    @Test
    fun theTypedTextIsEmptiedAtTheCallsEndAndNeverCountsUnderAnotherObjectOrAfterALock() {
        val b = Bed()
        val rk = AccountPrompt.RecoveryKeyChanged(hearth())
        val ko = AccountPrompt.KeepOperatorRecovery(hearth())
        b.offer(rk, ko)
        val h = Held(b)
        val r = b.rkAt(rk)
        val k = b.koAt(ko)
        val typed = mapOf("$r.field" to WORD_A, "$k.field" to WORD_B)

        // Emptied when the call ends, after a refusal and after a done, and only its own field.
        b.api.operatorAnswer = RecoveryChangeResult.WRONG_PASSWORD
        val r0 = h.reset("$r.field")
        val k0 = h.reset("$k.field")
        h.press("$r.turnOff", typed)
        assertEquals(1, b.api.keyAnswers.size, "the bed: asked")
        assertTrue(h.reset("$r.field") > r0, "emptied after a refusal")
        assertEquals(k0, h.reset("$k.field"), "the other kind's field is its own")
        b.api.operatorAnswer = RecoveryChangeResult.DONE
        val r1 = h.reset("$r.field")
        h.press("$r.keep", typed)
        assertTrue(h.reset("$r.field") > r1, "emptied after a done")
        val gate = CompletableDeferred<RecoveryChangeResult>()
        b.api.operatorGate = gate
        val k1 = h.reset("$k.field")
        h.press("$k.keep", typed)
        assertEquals(1, b.api.keepAnswers.size, "the bed: asked")
        assertEquals(k1, h.reset("$k.field"), "kept while the call runs")
        b.api.operatorGate = null
        gate.complete(RecoveryChangeResult.WRONG_PASSWORD)
        b.seen()
        assertTrue(h.reset("$k.field") > k1, "emptied once it ended")

        // In no id and no line.
        val rows = h.rows()
        assertTrue(rows.none { it.id.contains(WORD_A) || it.id.contains(WORD_B) }, "no id")
        assertTrue(rows.filterIsInstance<IphoneRow.Line>().none { it.text.shown().contains(WORD_A) || it.text.shown().contains(WORD_B) }, "no line")
        assertNull(b.m.saidOn(b.api.snapshot)?.let { IphoneSentences.said(it)?.shown() }?.takeIf { it.contains(WORD_A) || it.contains(WORD_B) })

        // A new object: new ids; a kept press and the old field's text count for nothing.
        val keptOff = b.press("$r.turnOff").tap
        val rk2 = AccountPrompt.RecoveryKeyChanged(hearth())
        b.offer(rk2, ko)
        val r2 = b.rkAt(rk2)
        assertNotEquals(r, r2)
        assertFalse("$r.field" in b.ids(), "${b.ids()}")
        keptOff.press(typed)
        b.press("$r2.turnOff").tap.press(typed)
        b.seen()
        assertEquals(2, b.api.keyAnswers.size, "a text typed under the earlier object counts for nothing")

        // A lock: a kept press asks nothing, and after the unlock the same objects stand under new ids.
        val keptKeep = b.press("$r2.keep").tap
        val keptKo = b.press("$k.keep").tap
        b.m.lock()
        b.seen()
        keptKeep.press(mapOf("$r2.field" to WORD_A))
        keptKo.press(mapOf("$k.field" to WORD_B))
        b.seen()
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        b.seen()
        assertNull(b.api.snapshot.locked, "the bed: open again")
        keptKeep.press(mapOf("$r2.field" to WORD_A))
        keptKo.press(mapOf("$k.field" to WORD_B))
        b.seen()
        assertEquals(2, b.api.keyAnswers.size, "nothing across the lock")
        assertEquals(1, b.api.keepAnswers.size, "nothing across the lock")
        val r3 = b.rkAt(rk2)
        val k3 = b.koAt(ko)
        assertNotEquals(r2, r3, "a new field after the lock")
        assertNotEquals(k, k3, "a new field after the lock")

        // The section stops standing: its fields are new when it stands again.
        b.api.comparing = CompareScreen.Waiting("user-k", "Kim")
        b.seen()
        assertTrue(b.operatorPresses().none { it.enabled }, "the comparison's page hides the section")
        b.api.comparing = null
        b.seen()
        assertNotEquals(r3, b.rkAt(rk2), "a new field once the section stands again")
        assertNotEquals(k3, b.koAt(ko), "a new field once the section stands again")
        b.crashes.none()
    }

    /** Attack: two answers at once; a kept press asking across busy, another ask or the card's ask; the card asking while one runs; a mark left. */
    @Test
    fun oneAskAtATimeBetweenTheseAnswersTheSectionTheSharingPageAndSettingsRecoveryCard() {
        val b = Bed()
        val rk = AccountPrompt.RecoveryKeyChanged(hearth())
        val ko = AccountPrompt.KeepOperatorRecovery(hearth())
        val key = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(key, rk, ko)
        val r = b.rkAt(rk)
        val k = b.koAt(ko)
        val typed = mapOf("$r.field" to WORD_A, "$k.field" to WORD_B)
        val kept = b.operatorPresses().map { it.tap }
        assertEquals(6, kept.size, "the bed: six presses")
        fun keptAsk(why: String) {
            for (t in kept) t.press(typed)
            b.seen()
            assertTrue(b.everyAct(rk, ko).all { it == null }, why)
        }

        // Busy.
        b.api.busy = true
        b.seen()
        assertTrue(b.operatorPresses().none { it.enabled }, "off while busy")
        keptAsk("busy")
        b.asksNone("busy")
        b.api.busy = false
        b.seen()

        // Another answer of the section.
        val compare = CompletableDeferred<PlainResult>()
        b.api.compareGate = compare
        b.tap(b.compares().single())
        assertTrue(b.operatorPresses().none { it.enabled }, "off while the comparison is awaited")
        keptAsk("the section's ask")
        b.asksNone("the section's ask")
        b.api.compareGate = null
        compare.complete(PlainResult.STALE)
        b.seen()
        assertTrue(b.operatorPresses().all { it.enabled }, "free again")

        // A create of the Sharing page.
        b.open()
        val create = CompletableDeferred<VaultActionResult>()
        b.api.createGate = create
        b.press(CREATE).tap.press(mapOf(NAME to "Team"))
        b.seen()
        assertTrue(b.operatorPresses().none { it.enabled }, "off while the create is awaited")
        keptAsk("the create")
        b.asksNone("the create")
        create.complete(VaultActionResult.DONE)
        b.seen()
        b.screens.actions.closeSharing()
        b.seen()

        // Settings' card Recovery asks first.
        b.screens.actions.openSettings()
        b.seen()
        val open = CompletableDeferred<Unit>()
        b.api.openGate = open
        b.screens.actions.openRecovery {}
        b.seen()
        assertTrue(b.m.recoveryAwaited, "the bed: the card's ask")
        assertTrue(b.operatorPresses().none { it.enabled }, "off while the card's ask is awaited")
        keptAsk("the card's ask")
        b.asksNone("the card's ask")
        b.api.openGate = null
        open.complete(Unit)
        b.seen()
        assertFalse(b.m.recoveryAwaited, "no mark left")
        assertNotNull(b.api.snapshot.account?.recovery, "the bed: the card open")
        assertTrue(b.operatorPresses().all { it.enabled }, "free again")

        // An answer of these kinds asks first: one of its kind at a time, and the card's asks held off.
        val gate = CompletableDeferred<RecoveryChangeResult>()
        b.api.operatorGate = gate
        b.press("$r.turnOff").tap.press(typed)
        b.seen()
        assertEquals(1, b.api.keyAnswers.size, "the bed: asked")
        assertTrue(b.operatorPresses().none { it.enabled }, "off while its own kind runs")
        assertTrue(b.m.recoveryAwaited, "the card's presses drawn off meanwhile")
        assertFalse(b.press("${CARD_AT}makeKit").enabled, "the card's press off")
        assertTrue(b.everyAct(rk, ko).all { it == null }, "one at a time")
        assertEquals(1, b.api.keyAnswers.size, "one at a time")
        assertEquals(0, b.api.keyLaters.size + b.api.keepAnswers.size + b.api.notNows.size, "one at a time")
        var card: RecoveryChangeResult? = RecoveryChangeResult.DONE
        b.screens.actions.makeRecoveryKit(WORD_B) { card = it }
        b.seen()
        assertNull(card, "the card asks nothing meanwhile")
        assertEquals(emptyList(), b.api.kits.toList(), "the card asks nothing meanwhile")
        b.api.operatorGate = null
        gate.complete(RecoveryChangeResult.DONE)
        b.seen()
        assertFalse(b.m.recoveryAwaited, "no mark left")
        assertFalse(b.m.promptAsking(), "no mark left")
        assertTrue(b.operatorPresses().all { it.enabled }, "free again")
        assertTrue(b.press("${CARD_AT}makeKit").enabled, "the card's press on again")
        b.screens.actions.makeRecoveryKit(WORD_B) {}
        b.seen()
        assertEquals(listOf(WORD_B), b.api.kits.toList(), "the card's own ask once it ended")

        // A Keep that answer holds the card off the same way.
        val gate2 = CompletableDeferred<RecoveryChangeResult>()
        b.api.operatorGate = gate2
        b.press("$k.keep").tap.press(typed)
        b.seen()
        assertEquals(1, b.api.keepAnswers.size, "the bed: asked")
        b.screens.actions.makeRecoveryKit(WORD_B) {}
        b.screens.actions.openRecovery {}
        b.seen()
        assertEquals(1, b.api.kits.size, "the card asks nothing meanwhile")
        b.api.operatorGate = null
        gate2.complete(RecoveryChangeResult.WRONG_PASSWORD)
        b.seen()
        assertFalse(b.m.recoveryAwaited, "no mark left")
        b.crashes.none()
    }

    /** Attack: a refusal said nowhere, under the other kind, in other words than the card's, under a renewed object, or after a lock. */
    @Test
    fun aRefusedAnswerIsSaidUnderItsPromptObjectInTheCardsWordsAndGoesWithIt() {
        val b = Bed()
        val rk = AccountPrompt.RecoveryKeyChanged(hearth())
        val ko = AccountPrompt.KeepOperatorRecovery(hearth())
        b.offer(rk, ko)
        val r = b.rkAt(rk)
        val k = b.koAt(ko)
        b.api.operatorAnswer = RecoveryChangeResult.WRONG_PASSWORD
        b.tapWith("$r.turnOff", mapOf("$r.field" to WORD_A))
        assertEquals(1, b.api.keyAnswers.size, "the bed: asked")
        assertEquals(listOf("title", "body", "said", "field", "turnOff", "keep", "later"), b.rkKinds(), "${b.ids()}")
        assertEquals(listOf("question", "notNow", "field", "keep", "turnOff"), b.koKinds(), "not under the other kind")
        val said = b.line("$r.said")
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertNull(b.m.saidOn(b.api.snapshot), "said once, under the prompt")

        // The same result on Settings' card Recovery is said in the same words.
        b.screens.actions.openSettings()
        b.seen()
        b.screens.actions.openRecovery {}
        b.seen()
        assertNotNull(b.api.snapshot.account?.recovery, "the bed: the card open")
        b.api.kitAnswer = RecoveryChangeResult.WRONG_PASSWORD
        b.tapWith("${CARD_AT}makeKit", mapOf("${CARD_AT}password" to WORD_B))
        assertEquals(listOf(WORD_B), b.api.kits.toList(), "the bed: the card asked")
        assertEquals(b.line("${CARD_AT}said").text.shown(), b.line("$r.said").text.shown(), "the card's words")
        b.screens.actions.closeRecovery()
        b.seen()
        b.screens.actions.closeSettings()
        b.seen()

        // Under Keep that, its own.
        b.tapWith("$k.turnOff", mapOf("$k.field" to WORD_B))
        assertEquals(1, b.api.keepAnswers.size, "the bed: asked")
        assertEquals(listOf("question", "said", "notNow", "field", "keep", "turnOff"), b.koKinds(), "${b.ids()}")

        // A renewed object says nothing, nor does the first once it stands again.
        b.offer(AccountPrompt.RecoveryKeyChanged(hearth()), ko)
        assertFalse("said" in b.rkKinds(), "${b.ids()}")
        b.offer(rk, ko)
        assertFalse("said" in b.rkKinds(), "gone with its object: ${b.ids()}")
        assertNull(b.m.operatorPromptSaid(rk))

        // A lock lets it go.
        assertNotNull(b.m.operatorPromptSaid(ko), "the bed: still said under Keep that")
        b.m.lock()
        b.seen()
        assertNull(b.m.operatorPromptSaid(ko), "gone with the lock")
        b.crashes.none()
    }

    /** Attack: rows or asks under a page that hides the section; the card open hiding them; one field read for the other. */
    @Test
    fun underAHidingPageNothingIsDrawnOrAskedAndBesideSettingsCardTheTwoFieldsHoldTwoTexts() {
        val b = Bed()
        val rk = AccountPrompt.RecoveryKeyChanged(hearth())
        val ko = AccountPrompt.KeepOperatorRecovery(hearth())
        val key = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(key, rk, ko)
        val r = b.rkAt(rk)
        val k = b.koAt(ko)
        val typed = mapOf("$r.field" to WORD_A, "$k.field" to WORD_B)
        val kept = b.operatorPresses().map { it.tap }

        // Compare codes in front.
        b.api.comparing = CompareScreen.Waiting("user-k", "Kim")
        b.seen()
        val compared = b.api.snapshot
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(compared), compared), "the bed: the comparison's page stands")
        assertTrue(b.operatorPresses().none { it.enabled }, "${b.ids()}")
        for (t in kept) t.press(typed)
        assertTrue(b.everyAct(rk, ko).all { it == null }, "under the comparison")
        b.asksNone("under the comparison")
        b.api.comparing = null
        b.seen()

        // The Links page in front.
        b.open()
        b.screens.actions.openLinks {}
        b.seen()
        val s = b.api.snapshot
        assertNotNull(s.account?.links, "the bed: the links stand")
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "the bed: the Links page stands")
        for (t in kept) t.press(typed)
        assertTrue(b.everyAct(rk, ko).all { it == null }, "under the links")
        b.asksNone("under the links")

        // Settings' card Recovery open: both prompts whole, and the card's field is its own.
        val c = Bed()
        c.offer(rk, ko)
        c.screens.actions.openSettings()
        c.seen()
        c.screens.actions.openRecovery {}
        c.seen()
        assertNotNull(c.api.snapshot.account?.recovery, "the bed: the card open")
        assertEquals(listOf("title", "body", "field", "turnOff", "keep", "later"), c.rkKinds(), "${c.ids()}")
        assertEquals(listOf("question", "notNow", "field", "keep", "turnOff"), c.koKinds(), "${c.ids()}")
        val cardField = "${CARD_AT}password"
        assertTrue(cardField in c.ids(), "the bed: the card's field")
        val cr = c.rkAt(rk)
        val ck = c.koAt(ko)
        val all = mapOf("$cr.field" to WORD_A, "$ck.field" to WORD_B, cardField to "c3d")
        c.tapWith("$cr.turnOff", all)
        assertEquals(WORD_A, c.api.keyAnswers.single().word, "its own field")
        c.tapWith("$ck.keep", all)
        assertEquals(WORD_B, c.api.keepAnswers.single().word, "its own field")
        c.tapWith("${CARD_AT}makeKit", all)
        assertEquals(listOf("c3d"), c.api.kits.toList(), "the card's own field")
        c.tapWith("$cr.keep", mapOf(cardField to "c3d"))
        assertEquals(1, c.api.keyAnswers.size, "the card's field never counts for the prompt")
        b.crashes.none()
        c.crashes.none()
    }

    private fun Bed.tapWith(id: String, typed: Map<String, String>) {
        press(id).tap.press(typed)
        seen()
    }

    // ---- the people this account connected with on another device ----

    private fun person(id: String, label: String): ContactRow = ContactRow(id, label, 1_800_000_000_000L, false, false, "", false)

    private fun three(): AccountPrompt.PeopleList =
        AccountPrompt.PeopleList(listOf(person("user-w", "Wren"), person("user-m", "Moss"), person("user-p", "Pike")), false)

    private fun Bed.plAt(p: AccountPrompt.PeopleList): String = "$PL_AT${screens.actions.peopleListNumber(p)}"
    private fun Bed.plKinds(): List<String> = ids().filter { it.startsWith(PL_AT) }.map { kind(it, PL_AT) }
    private fun Bed.plRows(p: AccountPrompt.PeopleList): List<IphoneRow> {
        val at = plAt(p) + "."
        return all().filter { it.id.startsWith(at) }
    }

    /** The ticks of [p] as a new form draws them: what the model keeps for that object. */
    private fun Bed.plOn(p: AccountPrompt.PeopleList): List<Boolean> = plRows(p).filterIsInstance<IphoneRow.Tick>().map { it.on }
    private fun Bed.plAsksNone(why: String) {
        assertEquals(0, api.used.size + api.peopleLaters.size, why)
    }

    /** Both model acts of the kind for [p]: none of them may ask while the case says so. */
    private fun Bed.peopleActs(p: AccountPrompt.PeopleList): List<Any?> {
        val answers = ArrayList<Any?>()
        screens.actions.usePeople(p) { answers += it }
        screens.actions.peopleLater(p) { answers += it }
        seen()
        return answers
    }

    /** A tick of the row [id] of this form, then the list read again, as the app reads it after a change. */
    private fun Held.tick(id: String, on: Boolean) {
        assertIs<IphoneRow.Tick>(rows().single { it.id == id }, id).tap.tick(on)
        b.seen()
        rows()
    }

    private fun Held.on(p: AccountPrompt.PeopleList): List<Boolean> {
        val at = b.plAt(p) + "."
        return rows().filterIsInstance<IphoneRow.Tick>().filter { it.id.startsWith(at) }.map { it.on }
    }

    private fun Held.use(p: AccountPrompt.PeopleList) = press("${b.plAt(p)}.use", emptyMap())

    /** Attack: a row missing, out of Android's order or weight, not ticked, in other words; an id with a person's id, a label or the account; the quiet line counting this kind. */
    @Test
    fun aPeopleListStandsWithItsTitleBodyOneTickedRowPerPersonAndItsTwoPressesInAndroidsOrder() {
        val b = Bed()
        val pl = three()
        b.offer(pl)
        val ids = b.ids()
        assertTrue(TITLE in ids, "$ids")
        assertFalse(IphoneVaultRows.ABOVE_MORE in ids, "$ids")
        assertEquals(listOf("title", "body", "tick", "tick", "tick", "use", "later"), b.plKinds(), "$ids")
        assertTrue(ids.indexOf(TITLE) < ids.indexOfFirst { it.startsWith(PL_AT) }, "under the section's title")
        val at = b.plAt(pl)
        assertEquals(keyText(CopyKey.PEOPLE_TITLE), b.line("$at.title").text.shown())
        assertEquals(IphoneLineLook.PLAIN, b.line("$at.title").look)
        assertEquals(keyText(CopyKey.PEOPLE_BODY), b.line("$at.body").text.shown())
        val ticks = b.plRows(pl).filterIsInstance<IphoneRow.Tick>()
        assertEquals(listOf("$at.0.tick", "$at.1.tick", "$at.2.tick"), ticks.map { it.id })
        assertEquals(pl.people.map { ItemText.label(it.label) }, ticks.map { it.label.shown() })
        assertTrue(ticks.all { it.on && it.enabled }, "every row ticked")
        val use = b.press("$at.use")
        assertEquals(keyText(CopyKey.PEOPLE_USE), use.label.shown())
        assertEquals(IphonePressStyle.SECOND, use.style)
        assertEquals(emptyList(), use.sends)
        assertTrue(use.enabled)
        val later = b.press("$at.later")
        assertEquals(keyText(CopyKey.PEOPLE_LATER), later.label.shown())
        assertEquals(IphonePressStyle.QUIET, later.style)
        assertTrue(later.enabled)
        val account = assertNotNull(b.api.snapshot.account).accountId
        val banned = (listOf(account, "user-") + pl.people.map { it.label }).filter { it.isNotEmpty() }
        assertTrue(ids.none { id -> banned.any { id.contains(it) } }, "$ids")

        // Another object of the kind: a number of its own, and its own body.
        val pl2 = AccountPrompt.PeopleList(listOf(person("user-k", "Kit")), true)
        b.offer(pl, pl2)
        assertNotEquals(b.plAt(pl), b.plAt(pl2))
        assertEquals(keyText(CopyKey.PEOPLE_BODY_OPERATOR), b.line("${b.plAt(pl2)}.body").text.shown())
        assertEquals(listOf("${b.plAt(pl2)}.0.tick"), b.plRows(pl2).filterIsInstance<IphoneRow.Tick>().map { it.id })

        // The quiet line: not for this kind alone, still for another kind beside it.
        b.offer(pl)
        assertFalse(IphoneVaultRows.ABOVE_MORE in b.ids(), "${b.ids()}")
        b.offer(pl, undrawn())
        assertFalse(IphoneVaultRows.ABOVE_MORE in b.ids(), "${b.ids()}")
        assertEquals(1, b.ids().count { it.startsWith(FINISH_AT) }, "${b.ids()}")
        assertEquals(7, b.plKinds().size, "drawn beside it")
        b.plAsksNone("drawing asks nothing")
        b.crashes.none()
    }

    /** Attack: an unticked person sent, a ticked one not sent, another order or object, twice; Use on, or asking, with no tick. */
    @Test
    fun useSendsThatVeryPromptWithExactlyTheTickedPeopleInTheListsOrder() {
        val b = Bed()
        val pl = three()
        b.offer(pl)
        val h = Held(b)
        h.use(pl)
        assertEquals(1, b.api.used.size, "once")
        assertSame(pl, b.api.used.last().first)
        assertEquals(listOf("user-w", "user-m", "user-p"), b.api.used.last().second, "all ticked")

        h.tick("${b.plAt(pl)}.1.tick", false)
        assertEquals(listOf(true, false, true), b.plOn(pl), "the untick stands")
        h.use(pl)
        assertEquals(2, b.api.used.size, "once")
        assertSame(pl, b.api.used.last().first)
        assertEquals(listOf("user-w", "user-p"), b.api.used.last().second, "one unticked in the middle")

        h.tick("${b.plAt(pl)}.0.tick", false)
        h.use(pl)
        assertEquals(3, b.api.used.size, "once")
        assertEquals(listOf("user-p"), b.api.used.last().second, "all but one unticked")

        h.tick("${b.plAt(pl)}.1.tick", true)
        h.use(pl)
        assertEquals(listOf("user-m", "user-p"), b.api.used.last().second, "ticked again")

        h.tick("${b.plAt(pl)}.1.tick", false)
        h.tick("${b.plAt(pl)}.2.tick", false)
        assertEquals(listOf(false, false, false), b.plOn(pl))
        val use = b.press("${b.plAt(pl)}.use")
        assertFalse(use.enabled, "off with no tick")
        assertTrue(b.press("${b.plAt(pl)}.later").enabled, "Later stays on")
        use.tap.press(emptyMap())
        b.seen()
        h.use(pl)
        val answers = ArrayList<PlainResult?>()
        b.screens.actions.usePeople(pl) { answers += it }
        b.seen()
        assertEquals(listOf<PlainResult?>(null), answers, "asks nothing")
        assertEquals(4, b.api.used.size, "nothing sent with no tick")
        assertEquals(0, b.api.peopleLaters.size)
        b.crashes.none()
    }

    /** Attack: Later sending ids or using people, another object, twice; Later off while nothing is ticked. */
    @Test
    fun laterPutsThatVeryPromptAwayOnceAndSendsNoIdsWhateverIsTicked() {
        val b = Bed()
        val pl = three()
        b.offer(pl)
        val h = Held(b)
        h.tick("${b.plAt(pl)}.1.tick", false)
        h.press("${b.plAt(pl)}.later", emptyMap())
        assertEquals(1, b.api.peopleLaters.size, "once")
        assertSame(pl, b.api.peopleLaters.single())
        assertEquals(0, b.api.used.size, "no ids")

        h.tick("${b.plAt(pl)}.0.tick", false)
        h.tick("${b.plAt(pl)}.2.tick", false)
        assertTrue(b.press("${b.plAt(pl)}.later").enabled, "on with no tick")
        h.press("${b.plAt(pl)}.later", emptyMap())
        assertEquals(2, b.api.peopleLaters.size, "once more")
        assertTrue(b.api.peopleLaters.all { it === pl })
        assertEquals(0, b.api.used.size, "no ids")
        b.crashes.none()
    }

    /** Attack: ticks taken over by a renewed object, lost on the same object across a picture, a lock or a page change; a kept press asking for the old object. */
    @Test
    fun theTicksBelongToThePromptObjectAndAnUntickedPersonIsNeverSent() {
        val b = Bed()
        val pl = three()
        b.offer(pl)
        val h = Held(b)
        h.tick("${b.plAt(pl)}.1.tick", false)
        val old = b.plAt(pl)
        val keptUse = b.press("$old.use").tap
        val keptTick = assertIs<IphoneRow.Tick>(h.rows().single { it.id == "$old.0.tick" }).tap

        // The same people in a new object: all ticked under new ids, nothing taken from the old one.
        val same = AccountPrompt.PeopleList(pl.people, false)
        b.offer(same)
        h.rows()
        assertNotEquals(old, b.plAt(same))
        assertEquals(listOf(true, true, true), b.plOn(same))
        assertEquals(listOf(true, true, true), h.on(same))
        keptUse.press(emptyMap())
        keptTick.tick(false)
        b.seen()
        b.plAsksNone("a kept press asks nothing for a renewed object")
        assertEquals(listOf(true, true, true), b.plOn(same))
        h.tick("${b.plAt(same)}.0.tick", false)

        // One person more, then another order: each a new object, all ticked.
        val more = AccountPrompt.PeopleList(pl.people + person("user-k", "Kit"), false)
        b.offer(more)
        assertEquals(listOf(true, true, true, true), b.plOn(more))
        assertEquals(listOf(true, true, true, true), h.on(more))
        val turned = AccountPrompt.PeopleList(pl.people.reversed(), false)
        b.offer(turned)
        assertEquals(listOf(true, true, true), b.plOn(turned))
        h.use(turned)
        assertSame(turned, b.api.used.single().first)
        assertEquals(listOf("user-p", "user-m", "user-w"), b.api.used.single().second)

        // One object kept: an untick stands across a new picture, a lock and page changes, and is never sent.
        val kept = three()
        b.offer(kept)
        h.tick("${b.plAt(kept)}.1.tick", false)
        b.offer(kept)
        assertEquals(listOf(true, false, true), b.plOn(kept), "a new picture of the same object")
        b.m.lock()
        b.seen()
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        b.seen()
        assertNull(b.api.snapshot.locked, "the bed: open again")
        assertEquals(listOf(true, false, true), b.plOn(kept), "after a lock")
        Held(b).use(kept)
        assertSame(kept, b.api.used.last().first)
        assertEquals(listOf("user-w", "user-p"), b.api.used.last().second, "after a lock")
        b.api.comparing = CompareScreen.Waiting("user-k", "Kim")
        b.seen()
        b.api.comparing = null
        b.seen()
        b.open()
        assertEquals(listOf(true, false, true), b.plOn(kept), "on the Sharing page")
        b.screens.actions.closeSharing()
        b.seen()
        Held(b).use(kept)
        assertEquals(listOf("user-w", "user-p"), b.api.used.last().second, "after a page change and back")
        assertEquals(3, b.api.used.size)
        b.crashes.none()
    }

    /** Attack: an answer while busy or while another ask runs; a tick changed while Use runs counting or standing after it; a mark left, also after a throw. */
    @Test
    fun oneAskAtATimeAndATickChangedWhileUseRunsNeitherCountsNorStands() {
        val b = Bed()
        val key = AccountPrompt.KeyChanged("user-k", "Kim")
        val pl = three()
        b.offer(key, pl)
        val h = Held(b)
        val at = b.plAt(pl)
        val keptPresses = listOf(b.press("$at.use").tap, b.press("$at.later").tap)
        fun allOff(why: String) {
            val rows = b.plRows(pl)
            assertEquals(5, rows.count { it is IphoneRow.Press || it is IphoneRow.Tick }, "the bed: drawn")
            assertTrue(rows.filterIsInstance<IphoneRow.Press>().none { it.enabled }, why)
            assertTrue(rows.filterIsInstance<IphoneRow.Tick>().none { it.enabled }, why)
            assertTrue(h.rows().filter { it.id.startsWith(b.plAt(pl) + ".") }.filterIsInstance<IphoneRow.Tick>().none { it.enabled }, why)
        }
        fun keptAsk(why: String) {
            for (t in keptPresses) t.press(emptyMap())
            b.seen()
            assertTrue(b.peopleActs(pl).all { it == null }, why)
            b.plAsksNone(why)
        }

        // Busy.
        b.api.busy = true
        b.seen()
        allOff("busy")
        keptAsk("busy")
        b.api.busy = false
        b.seen()

        // Another answer of the section.
        val compare = CompletableDeferred<PlainResult>()
        b.api.compareGate = compare
        b.tap(b.compares().single())
        allOff("the section's ask")
        keptAsk("the section's ask")
        b.api.compareGate = null
        compare.complete(PlainResult.STALE)
        b.seen()

        // A create of the Sharing page.
        b.open()
        val create = CompletableDeferred<VaultActionResult>()
        b.api.createGate = create
        b.press(CREATE).tap.press(mapOf(NAME to "Team"))
        b.seen()
        allOff("the create")
        keptAsk("the create")
        create.complete(VaultActionResult.DONE)
        b.seen()
        b.screens.actions.closeSharing()
        b.seen()

        // An ask of Settings' card Recovery.
        b.screens.actions.openSettings()
        b.seen()
        val open = CompletableDeferred<Unit>()
        b.api.openGate = open
        b.screens.actions.openRecovery {}
        b.seen()
        assertTrue(b.m.recoveryAwaited, "the bed: the card's ask")
        allOff("the card's ask")
        keptAsk("the card's ask")
        b.api.openGate = null
        open.complete(Unit)
        b.seen()
        b.screens.actions.closeRecovery()
        b.seen()
        b.screens.actions.closeSettings()
        b.seen()
        assertTrue(b.press("${b.plAt(pl)}.use").enabled, "free again")

        // Use runs: one at a time, and a tick changed meanwhile neither counts nor stands.
        val gate = CompletableDeferred<PlainResult>()
        b.api.useGate = gate
        val tickBefore = assertIs<IphoneRow.Tick>(h.rows().single { it.id == "${b.plAt(pl)}.0.tick" }).tap
        h.use(pl)
        assertEquals(1, b.api.used.size, "the bed: asked")
        tickBefore.tick(false)
        b.seen()
        h.rows()
        allOff("while Use runs")
        assertTrue(b.peopleActs(pl).all { it == null }, "one at a time")
        assertEquals(1, b.api.used.size, "one at a time")
        assertEquals(0, b.api.peopleLaters.size, "one at a time")
        b.api.useGate = null
        gate.complete(PlainResult.FAILED)
        b.seen()
        assertFalse(b.m.promptAsking(), "no mark left")
        assertEquals(listOf("user-w", "user-m", "user-p"), b.api.used.single().second, "what was sent")
        assertEquals(listOf(true, true, true), b.plOn(pl), "the tick made meanwhile does not stand")
        assertEquals(listOf(true, true, true), h.on(pl), "the tick made meanwhile does not stand")
        h.use(pl)
        assertEquals(listOf("user-w", "user-m", "user-p"), b.api.used.last().second, "the next Use")

        // A throw of the engine's call ends it too.
        b.api.useThrows = true
        h.use(pl)
        assertEquals(3, b.api.used.size, "the bed: asked")
        assertFalse(b.m.promptAsking(), "no mark left after a throw")
        b.api.useThrows = false
        assertTrue(b.press("${b.plAt(pl)}.use").enabled, "free again after a throw")
        h.press("${b.plAt(pl)}.later", emptyMap())
        assertEquals(1, b.api.peopleLaters.size, "free again after a throw")
    }

    /** Attack: a refusal said nowhere, above the page, in other words than the section's, under a renewed object; the ticks reset by it. */
    @Test
    fun aRefusedUseIsSaidUnderItsPromptObjectInTheSectionsWordsAndTheTicksStand() {
        val b = Bed()
        val key = AccountPrompt.KeyChanged("user-k", "Kim")
        val pl = three()
        b.offer(key, pl)
        val h = Held(b)
        b.api.useAnswer = PlainResult.FAILED
        h.tick("${b.plAt(pl)}.1.tick", false)
        h.use(pl)
        assertEquals(1, b.api.used.size, "the bed: asked")
        assertEquals(listOf("title", "body", "said", "tick", "tick", "tick", "use", "later"), b.plKinds(), "${b.ids()}")
        assertEquals(IphoneLineLook.ERROR, b.line("${b.plAt(pl)}.said").look)
        assertNull(b.m.saidOn(b.api.snapshot), "said once, under the prompt")
        assertEquals(listOf(true, false, true), b.plOn(pl), "the ticks stand")
        assertEquals(listOf(true, false, true), h.on(pl), "the ticks stand")

        // The section's words for the same result.
        b.api.compareAnswer = PlainResult.FAILED
        b.tap(b.compares().single())
        assertEquals(b.line(b.saids().single()).text.shown(), b.line("${b.plAt(pl)}.said").text.shown(), "the section's words")

        // Tried again with the same ticks: a new ask lets the refusal go.
        b.api.useAnswer = PlainResult.DONE
        h.use(pl)
        assertEquals(listOf("user-w", "user-p"), b.api.used.last().second)
        assertFalse("said" in b.plKinds(), "${b.ids()}")

        // Refused again, then renewed: nothing said under the new object, nor under the first once it stands again.
        b.api.useAnswer = PlainResult.FAILED
        h.use(pl)
        assertTrue("said" in b.plKinds(), "${b.ids()}")
        val renewed = AccountPrompt.PeopleList(pl.people, false)
        b.offer(key, renewed)
        assertFalse("said" in b.plKinds(), "${b.ids()}")
        b.offer(key, pl)
        assertFalse("said" in b.plKinds(), "gone with its object: ${b.ids()}")
        assertNull(b.m.peopleListSaid(pl))
        b.crashes.none()
    }

    /** Attack: rows of the list, a tick or an ask under a page that hides the section. */
    @Test
    fun underAPageThatHidesTheSectionNothingOfTheListIsDrawnTickedOrAsked() {
        val b = Bed()
        val pl = three()
        b.offer(pl)
        val h = Held(b)
        val at = b.plAt(pl)
        val kept = listOf(b.press("$at.use").tap, b.press("$at.later").tap)
        val keptTick = assertIs<IphoneRow.Tick>(h.rows().single { it.id == "$at.0.tick" }).tap
        fun nothing(why: String) {
            val s = b.api.snapshot
            assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "the bed: $why")
            val drawn = b.all().filter { it.id.startsWith(PL_AT) } + h.rows().filter { it.id.startsWith(PL_AT) }
            assertTrue(drawn.filterIsInstance<IphoneRow.Press>().none { it.enabled }, "$why: ${b.ids()}")
            assertTrue(drawn.filterIsInstance<IphoneRow.Tick>().none { it.enabled }, "$why: ${b.ids()}")
            for (t in kept) t.press(emptyMap())
            keptTick.tick(false)
            b.seen()
            assertTrue(b.peopleActs(pl).all { it == null }, why)
            b.plAsksNone(why)
        }

        b.api.comparing = CompareScreen.Waiting("user-k", "Kim")
        b.seen()
        nothing("under the comparison")
        b.api.comparing = null
        b.seen()

        b.open()
        h.rows()
        b.screens.actions.openPeople {}
        b.seen()
        nothing("under the People page")
        b.screens.actions.closePeople()
        b.seen()
        assertEquals(listOf(true, true, true), b.plOn(pl), "no tick taken under a hiding page")
        assertEquals(listOf(true, true, true), h.on(pl), "no tick taken under a hiding page")
        b.crashes.none()
    }

    // ---- a person another of the account's devices made, asked here as Use on this device ----

    private fun dee(): AccountPrompt.NewPerson = AccountPrompt.NewPerson("user-d", "Dee", "iPad")
    private fun rook(): AccountPrompt.NewPerson = AccountPrompt.NewPerson("user-r", "Rook", "Laptop")

    private fun Bed.npAt(p: AccountPrompt.NewPerson): String = "$NP_AT${screens.actions.personPromptNumber(p)}"
    private fun Bed.npKinds(): List<String> = ids().filter { it.startsWith(NP_AT) }.map { kind(it, NP_AT) }
    private fun Bed.npKindsOf(p: AccountPrompt.NewPerson): List<String> {
        val at = npAt(p) + "."
        return ids().filter { it.startsWith(at) }.map { it.removePrefix(at) }
    }
    private fun Bed.npPresses(): List<IphoneRow.Press> = all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(NP_AT) }
    private fun Bed.npAsksNone(why: String) {
        assertEquals(0, api.usedHere.size + api.notUsedHere.size, why)
    }

    /** Both model acts of the kind for [p]: none of them may ask while the case says so. */
    private fun Bed.personActs(p: AccountPrompt.NewPerson): List<Any?> {
        val answers = ArrayList<Any?>()
        screens.actions.useOnThisDevice(p) { answers += it }
        screens.actions.dontUseOnThisDevice(p) { answers += it }
        seen()
        return answers
    }

    private fun Bed.relock() {
        m.lock()
        seen()
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        seen()
        assertNull(api.snapshot.locked, "the bed: open again")
    }

    private fun personLine(key: CopyKey, vararg values: String): String =
        IphoneText.of(CopyLine(key, values.map { ItemText.label(it) })).shown()

    /** Attack: a row missing, out of Android's order or weight, in other words; an id with an account's id, a label or a device's name; the quiet line counting this kind. */
    @Test
    fun aPersonMadeOnAnotherDeviceStandsWithItsLineTheHintAndItsTwoPressesInAndroidsOrder() {
        val b = Bed()
        val d = dee()
        b.offer(d)
        val ids = b.ids()
        assertTrue(TITLE in ids, "$ids")
        assertFalse(IphoneVaultRows.ABOVE_MORE in ids, "$ids")
        assertTrue(ids.indexOf(TITLE) < ids.indexOfFirst { it.startsWith(NP_AT) }, "under the section's title")
        val at = b.npAt(d)
        assertEquals(listOf("$at.line", "$at.hint", "$at.use", "$at.dontUse"), ids.filter { it.startsWith(NP_AT) })
        val line = b.line("$at.line")
        assertEquals(personLine(CopyKey.PERSON_FROM_OTHER_DEVICE, "iPad", "Dee"), line.text.shown())
        assertEquals(IphoneLineLook.PLAIN, line.look)
        val hint = b.line("$at.hint")
        assertEquals(IphoneApproved.PERSON_FROM_OTHER_DEVICE_HINT, hint.text.shown())
        assertEquals(IphoneLineLook.QUIET, hint.look)
        val use = b.press("$at.use")
        assertEquals(IphoneApproved.PERSON_USE_ON_THIS_DEVICE, use.label.shown())
        assertEquals(IphonePressStyle.SECOND, use.style)
        assertEquals(emptyList(), use.sends)
        assertTrue(use.enabled && !use.busy, "free")
        val dont = b.press("$at.dontUse")
        assertEquals(IphoneApproved.PERSON_DONT_USE, dont.label.shown())
        assertEquals(IphonePressStyle.QUIET, dont.style)
        assertEquals(emptyList(), dont.sends)
        assertTrue(dont.enabled && !dont.busy, "free")

        // A device this app cannot name: the engine's other line, and a number of its own.
        val r = AccountPrompt.NewPerson("user-r", "Rook", "")
        b.offer(d, r)
        assertNotEquals(b.npAt(d), b.npAt(r))
        assertEquals(personLine(CopyKey.PERSON_FROM_ANOTHER_DEVICE, "Rook"), b.line("${b.npAt(r)}.line").text.shown())
        assertEquals(listOf("line", "hint", "use", "dontUse", "line", "hint", "use", "dontUse"), b.npKinds())
        val account = assertNotNull(b.api.snapshot.account).accountId
        val banned = listOf(account, "user-", "Dee", "Rook", "iPad").filter { it.isNotEmpty() }
        assertTrue(b.ids().none { id -> banned.any { id.contains(it) } }, "${b.ids()}")

        // The quiet line: not for this kind alone, still for another kind beside it.
        b.offer(d, undrawn())
        assertFalse(IphoneVaultRows.ABOVE_MORE in b.ids(), "${b.ids()}")
        assertEquals(1, b.ids().count { it.startsWith(FINISH_AT) }, "${b.ids()}")
        assertEquals(4, b.npKinds().size, "drawn beside it")
        b.offer(d)
        assertFalse(IphoneVaultRows.ABOVE_MORE in b.ids(), "${b.ids()}")
        b.npAsksNone("drawing asks nothing")
        b.crashes.none()
    }

    /** Attack: Use or Don't use asking another object, the other answer, nothing, or twice. */
    @Test
    fun useAsksThatVeryPromptOnceAndDontUseAnswersThatVeryPromptOnce() {
        val b = Bed()
        val d = dee()
        b.offer(d)
        b.tap("${b.npAt(d)}.use")
        assertEquals(1, b.api.usedHere.size, "once")
        assertSame(d, b.api.usedHere.single())
        assertEquals(0, b.api.notUsedHere.size, "not the other answer")
        b.tap("${b.npAt(d)}.dontUse")
        assertEquals(1, b.api.notUsedHere.size, "once")
        assertSame(d, b.api.notUsedHere.single())
        assertEquals(1, b.api.usedHere.size, "not the other answer")
        val answers = ArrayList<PlainResult?>()
        b.screens.actions.useOnThisDevice(d) { answers += it }
        b.screens.actions.dontUseOnThisDevice(d) { answers += it }
        b.seen()
        assertEquals(listOf<PlainResult?>(PlainResult.DONE, PlainResult.DONE), answers, "the engine's answers")
        assertEquals(2, b.api.usedHere.size, "once each")
        assertEquals(2, b.api.notUsedHere.size, "once each")
        assertTrue(b.api.usedHere.all { it === d } && b.api.notUsedHere.all { it === d })
        b.crashes.none()
    }

    /** Attack: a press or an act of one person reaching the other, by the place in the list, also with the picture turned and no new draw. */
    @Test
    fun twoPersonsAtOnceEachPressReachesItsOwnPromptObjectAlsoWhenThePictureTurns() {
        val b = Bed()
        val d = dee()
        val r = rook()
        b.offer(d, r)
        val dAt = b.npAt(d)
        val rAt = b.npAt(r)
        assertNotEquals(dAt, rAt)
        assertEquals(
            listOf("$dAt.line", "$dAt.hint", "$dAt.use", "$dAt.dontUse", "$rAt.line", "$rAt.hint", "$rAt.use", "$rAt.dontUse"),
            b.ids().filter { it.startsWith(NP_AT) },
        )
        b.tap("$rAt.use")
        assertSame(r, b.api.usedHere.single())
        b.tap("${b.npAt(d)}.dontUse")
        assertSame(d, b.api.notUsedHere.single())

        // The picture turned: each press still reaches its own person.
        b.offer(r, d)
        assertEquals(listOf("${b.npAt(r)}.line", "${b.npAt(d)}.line"), b.ids().filter { it.startsWith(NP_AT) && it.endsWith(".line") })
        b.tap("${b.npAt(d)}.use")
        assertSame(d, b.api.usedHere.last())
        b.tap("${b.npAt(r)}.dontUse")
        assertSame(r, b.api.notUsedHere.last())

        // Presses kept from one picture, then the picture turned with no new draw, then the model's own acts.
        b.offer(d, r)
        val keptUse = b.press("${b.npAt(d)}.use").tap
        val keptDont = b.press("${b.npAt(d)}.dontUse").tap
        val usedBefore = b.api.usedHere.size
        val notBefore = b.api.notUsedHere.size
        b.api.prompts = listOf(r, d)
        b.seen()
        keptUse.press(emptyMap())
        b.seen()
        keptDont.press(emptyMap())
        b.seen()
        assertTrue(b.api.usedHere.size <= usedBefore + 1 && b.api.notUsedHere.size <= notBefore + 1, "once at most")
        assertTrue((b.api.usedHere.drop(usedBefore) + b.api.notUsedHere.drop(notBefore)).all { it === d }, "never the other person")
        val answers = ArrayList<PlainResult?>()
        b.screens.actions.useOnThisDevice(d) { answers += it }
        b.screens.actions.dontUseOnThisDevice(d) { answers += it }
        b.seen()
        assertEquals(listOf<PlainResult?>(PlainResult.DONE, PlainResult.DONE), answers)
        assertSame(d, b.api.usedHere.last())
        assertSame(d, b.api.notUsedHere.last())
        assertTrue((b.api.usedHere.drop(usedBefore) + b.api.notUsedHere.drop(notBefore)).all { it === d }, "never the other person")
        b.crashes.none()
    }

    /** Attack: a kept press asking for a renewed object, for its old object after a renewal, after a lock or after a new content. */
    @Test
    fun aKeptPressAsksNothingAfterARenewalOfItsPromptALockOrANewContent() {
        val b = Bed()
        val first = dee()
        b.offer(first)
        val oldAt = b.npAt(first)
        var kept = listOf(b.press("$oldAt.use").tap, b.press("$oldAt.dontUse").tap)
        fun keptAsk(why: String) {
            for (t in kept) t.press(emptyMap())
            b.seen()
            b.npAsksNone(why)
        }

        // A renewal: a new object for the same person, under new ids.
        val renewed = dee()
        b.offer(renewed)
        val at = b.npAt(renewed)
        assertNotEquals(oldAt, at)
        assertEquals(listOf("$at.line", "$at.hint", "$at.use", "$at.dontUse"), b.ids().filter { it.startsWith(NP_AT) })
        keptAsk("after a renewal")
        val answers = ArrayList<PlainResult?>()
        b.screens.actions.useOnThisDevice(first) { answers += it }
        b.screens.actions.dontUseOnThisDevice(first) { answers += it }
        b.seen()
        assertEquals(listOf<PlainResult?>(null, null), answers, "the old object asks nothing")
        b.npAsksNone("the old object")

        // A lock.
        kept = listOf(b.press("${b.npAt(renewed)}.use").tap, b.press("${b.npAt(renewed)}.dontUse").tap)
        b.relock()
        assertTrue(b.press("${b.npAt(renewed)}.use").enabled, "the bed: drawn again")
        keptAsk("after a lock")

        // A new content.
        kept = listOf(b.press("${b.npAt(renewed)}.use").tap, b.press("${b.npAt(renewed)}.dontUse").tap)
        b.api.handAnother()
        b.seen()
        assertTrue(b.press("${b.npAt(renewed)}.use").enabled, "the bed: drawn again")
        keptAsk("after a new content")

        // A press drawn now asks, once.
        b.tap("${b.npAt(renewed)}.use")
        assertSame(renewed, b.api.usedHere.single())
        b.crashes.none()
    }

    /** Attack: an answer while busy or while another ask of the section, of the Sharing page or of Settings' card Recovery runs; two at once; a mark left, also after a throw. */
    @Test
    fun oneAskAtATimeBetweenThesePressesTheSectionTheSharingPageAndSettingsRecoveryCard() {
        val b = Bed()
        val key = AccountPrompt.KeyChanged("user-k", "Kim")
        val d = dee()
        val r = rook()
        b.offer(key, d, r)
        val kept = b.npPresses().map { it.tap }
        fun allOff(why: String) {
            val presses = b.npPresses()
            assertEquals(4, presses.size, "the bed: drawn")
            assertTrue(presses.none { it.enabled }, "$why: ${presses.map { it.id }}")
        }
        fun keptAsk(why: String) {
            for (t in kept) t.press(emptyMap())
            b.seen()
            assertTrue((b.personActs(d) + b.personActs(r)).all { it == null }, why)
        }

        // Busy.
        b.api.busy = true
        b.seen()
        allOff("busy")
        keptAsk("busy")
        b.npAsksNone("busy")
        b.api.busy = false
        b.seen()

        // Another answer of the section.
        val compare = CompletableDeferred<PlainResult>()
        b.api.compareGate = compare
        b.tap(b.compares().single())
        assertTrue(b.m.promptAsking(), "the bed: the section's ask")
        allOff("the section's ask")
        keptAsk("the section's ask")
        b.npAsksNone("the section's ask")
        b.api.compareGate = null
        compare.complete(PlainResult.STALE)
        b.seen()

        // A create of the Sharing page.
        b.open()
        val create = CompletableDeferred<VaultActionResult>()
        b.api.createGate = create
        b.press(CREATE).tap.press(mapOf(NAME to "Team"))
        b.seen()
        allOff("the create")
        keptAsk("the create")
        b.npAsksNone("the create")
        create.complete(VaultActionResult.DONE)
        b.seen()
        b.screens.actions.closeSharing()
        b.seen()

        // An ask of Settings' card Recovery.
        b.screens.actions.openSettings()
        b.seen()
        val open = CompletableDeferred<Unit>()
        b.api.openGate = open
        b.screens.actions.openRecovery {}
        b.seen()
        assertTrue(b.m.recoveryAwaited, "the bed: the card's ask")
        allOff("the card's ask")
        keptAsk("the card's ask")
        b.npAsksNone("the card's ask")
        b.api.openGate = null
        open.complete(Unit)
        b.seen()
        b.screens.actions.closeRecovery()
        b.seen()
        b.screens.actions.closeSettings()
        b.seen()
        assertTrue(b.npPresses().all { it.enabled }, "free again")

        // Use runs: one ask at a time, for every person.
        val gate = CompletableDeferred<PlainResult>()
        b.api.hereGate = gate
        b.tap("${b.npAt(d)}.use")
        assertEquals(1, b.api.usedHere.size, "the bed: asked")
        assertTrue(b.m.promptAsking(), "marked")
        allOff("while Use runs")
        assertTrue(b.sectionPresses().none { it.enabled }, "the section's other press too")
        keptAsk("while Use runs")
        assertEquals(1, b.api.usedHere.size, "one at a time")
        assertEquals(0, b.api.notUsedHere.size, "one at a time")
        b.api.hereGate = null
        gate.complete(PlainResult.DONE)
        b.seen()
        assertFalse(b.m.promptAsking(), "no mark left")
        assertTrue(b.npPresses().all { it.enabled }, "free again")

        // A throw of the engine's call ends it too.
        b.api.hereThrows = true
        b.tap("${b.npAt(r)}.use")
        assertEquals(2, b.api.usedHere.size, "the bed: asked")
        assertFalse(b.m.promptAsking(), "no mark left after a throw")
        b.api.hereThrows = false
        assertTrue(b.npPresses().all { it.enabled }, "free again after a throw")
        b.tap("${b.npAt(r)}.dontUse")
        assertSame(r, b.api.notUsedHere.single())
    }

    /** Attack: a refusal said nowhere, above the page, under the other person, in other words than the section's, under a renewed object, after a lock. */
    @Test
    fun aRefusedUseIsSaidUnderItsOwnPromptObjectInTheSectionsWordsAndGoesWithIt() {
        val b = Bed()
        val key = AccountPrompt.KeyChanged("user-k", "Kim")
        val d = dee()
        val r = rook()
        val bare = listOf("line", "hint", "use", "dontUse")
        val saying = listOf("line", "said", "hint", "use", "dontUse")
        b.offer(key, d, r)
        b.api.hereAnswer = PlainResult.FAILED
        b.tap("${b.npAt(r)}.use")
        assertSame(r, b.api.usedHere.single(), "the bed: asked")
        assertEquals(saying, b.npKindsOf(r), "${b.ids()}")
        assertEquals(bare, b.npKindsOf(d), "never under the other person")
        assertEquals(IphoneLineLook.ERROR, b.line("${b.npAt(r)}.said").look)
        assertNull(b.m.saidOn(b.api.snapshot), "said once, under the prompt")
        assertNull(b.m.personPromptSaid(d))

        // The section's words for the same result.
        b.api.compareAnswer = PlainResult.FAILED
        b.tap(b.compares().single())
        assertEquals(b.line(b.saids().single()).text.shown(), b.line("${b.npAt(r)}.said").text.shown(), "the section's words")

        // Kept by the object across a new picture that turns the order.
        b.offer(key, r, d)
        assertEquals(saying, b.npKindsOf(r))
        assertEquals(bare, b.npKindsOf(d))

        // A new ask lets it go; a refusal for the other person is said under that one only.
        b.api.hereAnswer = PlainResult.DONE
        b.tap("${b.npAt(r)}.use")
        assertFalse("said" in b.npKinds(), "${b.ids()}")
        b.api.hereAnswer = PlainResult.FAILED
        b.tap("${b.npAt(d)}.use")
        assertEquals(saying, b.npKindsOf(d))
        assertEquals(bare, b.npKindsOf(r))

        // Gone at a lock.
        b.relock()
        assertFalse("said" in b.npKinds(), "gone at a lock: ${b.ids()}")
        assertNull(b.m.personPromptSaid(d))

        // Gone with its object, also when that object stands again.
        b.tap("${b.npAt(d)}.use")
        assertEquals(saying, b.npKindsOf(d))
        val renewed = AccountPrompt.NewPerson("user-d", "Dee", "iPad")
        b.offer(key, renewed, r)
        assertFalse("said" in b.npKinds(), "${b.ids()}")
        b.offer(key, d, r)
        assertFalse("said" in b.npKinds(), "gone with its object: ${b.ids()}")
        assertNull(b.m.personPromptSaid(d))
        b.crashes.none()
    }

    /** Attack: a press of a person's prompt on, or an ask of it, under a page that hides the section. */
    @Test
    fun underAPageThatHidesTheSectionNoPressOfAPersonsPromptIsOnOrAsks() {
        val b = Bed()
        val d = dee()
        b.offer(d)
        val kept = b.npPresses().map { it.tap }
        assertEquals(2, kept.size, "the bed: drawn")
        fun nothing(why: String) {
            val s = b.api.snapshot
            assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "the bed: $why")
            assertTrue(b.npPresses().none { it.enabled }, "$why: ${b.ids()}")
            for (t in kept) t.press(emptyMap())
            b.seen()
            assertTrue(b.personActs(d).all { it == null }, why)
            b.npAsksNone(why)
        }

        b.api.comparing = CompareScreen.Waiting("user-k", "Kim")
        b.seen()
        nothing("under the comparison")
        b.api.comparing = null
        b.seen()

        b.open()
        b.screens.actions.openPeople {}
        b.seen()
        nothing("under the People page")
        b.screens.actions.closePeople()
        b.seen()
        assertTrue(b.npPresses().all { it.enabled }, "back on a page that builds the section")
        b.crashes.none()
    }

    private fun ada(): AccountPrompt.ConnectionNotMade = AccountPrompt.ConnectionNotMade("Ada", ConnectResult.UNREACHABLE, true)
    private fun bo(): AccountPrompt.ConnectionNotMade = AccountPrompt.ConnectionNotMade("Bo", ConnectResult.UNREACHABLE, true)

    private fun Bed.cnAt(p: AccountPrompt.ConnectionNotMade): String = "$CN_AT${screens.actions.connectionPromptNumber(p)}"
    private fun Bed.cnKinds(): List<String> = ids().filter { it.startsWith(CN_AT) }.map { kind(it, CN_AT) }
    private fun Bed.cnKindsOf(p: AccountPrompt.ConnectionNotMade): List<String> {
        val at = cnAt(p) + "."
        return ids().filter { it.startsWith(at) }.map { it.removePrefix(at) }
    }
    private fun Bed.cnPresses(): List<IphoneRow.Press> = all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(CN_AT) }
    private fun Bed.cnAsksNone(why: String) {
        assertEquals(0, api.retried.size + api.dropped.size, why)
    }

    /** Both model acts of the kind for [p]: none of them may ask while the case says so. */
    private fun Bed.connectionActs(p: AccountPrompt.ConnectionNotMade): List<Any?> {
        val answers = ArrayList<Any?>()
        screens.actions.retryConnection(p) { answers += it }
        screens.actions.dropConnection(p) { answers += it }
        seen()
        return answers
    }

    /** The line Android draws for [p]: its line by [AccountPrompt.ConnectionNotMade.canRetry], with the person. */
    private fun connectionLine(p: AccountPrompt.ConnectionNotMade): String = IphoneText.ph(
        if (p.canRetry) IphonePlaceholder.CONNECTION_NOT_MADE_RETRY else IphonePlaceholder.CONNECTION_NOT_MADE,
        ItemText.label(p.from),
    ).shown()

    /** Attack: a row missing, out of Android's order or weight, in other words; Try again without a retry; an id with the person's name; the quiet line counting this kind. */
    @Test
    fun aConnectionNotMadeStandsWithItsLineTryAgainAndItsDroppingPressInAndroidsOrder() {
        val b = Bed()
        val a = ada()
        b.offer(a)
        val ids = b.ids()
        assertTrue(TITLE in ids, "$ids")
        assertFalse(IphoneVaultRows.ABOVE_MORE in ids, "$ids")
        assertTrue(ids.indexOf(TITLE) < ids.indexOfFirst { it.startsWith(CN_AT) }, "under the section's title")
        val at = b.cnAt(a)
        assertEquals(listOf("$at.line", "$at.tryAgain", "$at.drop"), ids.filter { it.startsWith(CN_AT) })
        val line = b.line("$at.line")
        assertEquals(connectionLine(a), line.text.shown())
        assertEquals(IphoneLineLook.PLAIN, line.look)
        val retry = b.press("$at.tryAgain")
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.TRY_AGAIN).shown(), retry.label.shown())
        assertEquals(IphonePressStyle.SECOND, retry.style)
        assertEquals(emptyList(), retry.sends)
        assertTrue(retry.enabled && !retry.busy, "free")
        val drop = b.press("$at.drop")
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.DISMISS).shown(), drop.label.shown())
        assertEquals(IphonePressStyle.QUIET, drop.style)
        assertEquals(emptyList(), drop.sends)
        assertTrue(drop.enabled && !drop.busy, "free")

        // A link that is spent: the other line, and no Try again.
        val spent = AccountPrompt.ConnectionNotMade("Bo", ConnectResult.EXPIRED, false)
        b.offer(a, spent)
        assertNotEquals(b.cnAt(a), b.cnAt(spent))
        assertEquals(listOf("line", "drop"), b.cnKindsOf(spent))
        assertEquals(connectionLine(spent), b.line("${b.cnAt(spent)}.line").text.shown())
        assertNotEquals(connectionLine(a), connectionLine(AccountPrompt.ConnectionNotMade("Ada", ConnectResult.UNREACHABLE, false)), "the bed: two lines")
        assertEquals(listOf("line", "tryAgain", "drop", "line", "drop"), b.cnKinds())
        assertTrue(b.ids().none { id -> id.contains("Ada") || id.contains("Bo") }, "${b.ids()}")
        val answers = ArrayList<ConnectResult?>()
        b.screens.actions.retryConnection(spent) { answers += it }
        b.seen()
        assertEquals(listOf<ConnectResult?>(null), answers, "no retry where none can be made")
        assertEquals(0, b.api.retried.size)

        // The quiet line: not for this kind alone, still for another kind beside it.
        b.offer(a, undrawn())
        assertFalse(IphoneVaultRows.ABOVE_MORE in b.ids(), "${b.ids()}")
        assertEquals(1, b.ids().count { it.startsWith(FINISH_AT) }, "${b.ids()}")
        assertEquals(3, b.cnKinds().size, "drawn beside it")
        b.offer(a)
        assertFalse(IphoneVaultRows.ABOVE_MORE in b.ids(), "${b.ids()}")
        b.cnAsksNone("drawing asks nothing")
        b.crashes.none()
    }

    /** Attack: Try again or the dropping press asking another object, the other answer, nothing, or twice. */
    @Test
    fun tryAgainSendsThatVeryPromptOnceAndTheDroppingPressDropsThatVeryPromptOnce() {
        val b = Bed()
        val a = ada()
        b.offer(a)
        b.tap("${b.cnAt(a)}.tryAgain")
        assertSame(a, b.api.retried.single(), "once")
        assertEquals(0, b.api.dropped.size, "not the other answer")
        b.tap("${b.cnAt(a)}.drop")
        assertSame(a, b.api.dropped.single(), "once")
        assertEquals(1, b.api.retried.size, "not the other answer")
        val answers = ArrayList<Any?>()
        b.screens.actions.retryConnection(a) { answers += it }
        b.screens.actions.dropConnection(a) { answers += it }
        b.seen()
        assertEquals(listOf<Any?>(ConnectResult.DONE, PlainResult.DONE), answers, "the engine's answers")
        assertEquals(2, b.api.retried.size, "once each")
        assertEquals(2, b.api.dropped.size, "once each")
        assertTrue(b.api.retried.all { it === a } && b.api.dropped.all { it === a })
        assertNull(b.m.nameAsk.value, "no name asked while one is kept")
        b.crashes.none()
    }

    /** Attack: a retry sent before the name, for another prompt after it, after a cancelled question, or twice. */
    @Test
    fun withoutANameTryAgainAsksItFirstThenSendsThePromptWhoseRowsWerePressed() {
        val b = Bed()
        val a = ada()
        val o = bo()
        b.api.keptName = null
        b.offer(o, a)
        b.tap("${b.cnAt(a)}.tryAgain")
        assertEquals(0, b.api.retried.size, "nothing sent before the name")
        val ask = assertNotNull(b.m.nameAsk.value, "the name asked")
        assertSame(a, ask.act.prompt)
        b.screens.actions.giveOwnName(ask, "Ann")
        b.seen()
        assertEquals(listOf("Ann"), b.api.namesKept)
        assertSame(a, b.api.retried.single(), "the pressed prompt, once")
        assertNull(b.m.nameAsk.value)

        // A cancelled question sends nothing and leaves the prompt as it was.
        b.api.keptName = null
        val before = b.cnKindsOf(o)
        b.tap("${b.cnAt(o)}.tryAgain")
        val second = assertNotNull(b.m.nameAsk.value, "the name asked")
        assertSame(o, second.act.prompt)
        b.screens.actions.dropNameAsk(second)
        b.seen()
        assertNull(b.m.nameAsk.value)
        assertEquals(1, b.api.retried.size, "nothing sent")
        assertEquals(0, b.api.dropped.size, "nothing dropped")
        assertEquals(before, b.cnKindsOf(o))
        assertTrue(b.cnPresses().all { it.enabled }, "free again")

        // The engine that answers that it needs the name asks it for that very prompt.
        b.api.keptName = "Ann"
        b.api.retryAnswer = ConnectResult.NAME_NEEDED
        b.tap("${b.cnAt(o)}.tryAgain")
        assertSame(o, b.api.retried.last())
        val third = assertNotNull(b.m.nameAsk.value, "the name asked again")
        assertSame(o, third.act.prompt)
        assertNull(b.m.connectionPromptSaid(o), "the question says it, not a refusal")
        b.api.retryAnswer = ConnectResult.DONE
        b.screens.actions.giveOwnName(third, "Ann")
        b.seen()
        assertEquals(3, b.api.retried.size)
        assertSame(o, b.api.retried.last(), "that very prompt")
        b.crashes.none()
    }

    /** Attack: a kept press asking for a renewed object, after a lock or a new content; one prompt's press reaching the other, also with the picture turned and no new draw. */
    @Test
    fun aKeptPressAsksNothingAfterARenewalALockOrANewContentAndEachPressReachesItsOwnPrompt() {
        val b = Bed()
        val first = ada()
        b.offer(first)
        val oldAt = b.cnAt(first)
        var kept = b.cnPresses().map { it.tap }
        fun keptAsk(why: String) {
            for (t in kept) t.press(emptyMap())
            b.seen()
            b.cnAsksNone(why)
        }

        val renewed = ada()
        b.offer(renewed)
        assertNotEquals(oldAt, b.cnAt(renewed))
        keptAsk("after a renewal")
        assertTrue(b.connectionActs(first).all { it == null }, "the old object asks nothing")
        b.cnAsksNone("the old object")

        kept = b.cnPresses().map { it.tap }
        b.relock()
        assertTrue(b.cnPresses().all { it.enabled }, "the bed: drawn again")
        keptAsk("after a lock")

        kept = b.cnPresses().map { it.tap }
        b.api.handAnother()
        b.seen()
        assertTrue(b.cnPresses().all { it.enabled }, "the bed: drawn again")
        keptAsk("after a new content")

        // Two prompts: each press reaches its own, also with the picture turned and no new draw.
        val o = bo()
        b.offer(renewed, o)
        b.tap("${b.cnAt(o)}.tryAgain")
        assertSame(o, b.api.retried.single())
        b.offer(o, renewed)
        b.tap("${b.cnAt(renewed)}.drop")
        assertSame(renewed, b.api.dropped.single())
        b.offer(renewed, o)
        val keptRetry = b.press("${b.cnAt(renewed)}.tryAgain").tap
        val keptDrop = b.press("${b.cnAt(renewed)}.drop").tap
        val retriedBefore = b.api.retried.size
        val droppedBefore = b.api.dropped.size
        b.api.prompts = listOf(o, renewed)
        b.seen()
        keptRetry.press(emptyMap())
        b.seen()
        keptDrop.press(emptyMap())
        b.seen()
        val sent = b.api.retried.drop(retriedBefore) + b.api.dropped.drop(droppedBefore)
        assertTrue(sent.size <= 2 && sent.all { it === renewed }, "never the other prompt")
        val answers = ArrayList<Any?>()
        b.screens.actions.retryConnection(renewed) { answers += it }
        b.screens.actions.dropConnection(renewed) { answers += it }
        b.seen()
        assertEquals(listOf<Any?>(ConnectResult.DONE, PlainResult.DONE), answers)
        assertSame(renewed, b.api.retried.last())
        assertSame(renewed, b.api.dropped.last())
        b.crashes.none()
    }

    /** Attack: an answer while busy or while another ask of the section, of the Sharing page or of Settings' card Recovery runs; two at once; a mark left, also after a throw. */
    @Test
    fun oneAskAtATimeBetweenTheseTwoPressesTheSectionTheSharingPageAndSettingsRecoveryCard() {
        val b = Bed()
        val key = AccountPrompt.KeyChanged("user-k", "Kim")
        val a = ada()
        val o = bo()
        b.offer(key, a, o)
        val kept = b.cnPresses().map { it.tap }
        fun allOff(why: String) {
            val presses = b.cnPresses()
            assertEquals(4, presses.size, "the bed: drawn")
            assertTrue(presses.none { it.enabled }, "$why: ${presses.map { it.id }}")
        }
        fun keptAsk(why: String) {
            for (t in kept) t.press(emptyMap())
            b.seen()
            assertTrue((b.connectionActs(a) + b.connectionActs(o)).all { it == null }, why)
            b.cnAsksNone(why)
        }

        b.api.busy = true
        b.seen()
        allOff("busy")
        keptAsk("busy")
        b.api.busy = false
        b.seen()

        val compare = CompletableDeferred<PlainResult>()
        b.api.compareGate = compare
        b.tap(b.compares().single())
        assertTrue(b.m.promptAsking(), "the bed: the section's ask")
        allOff("the section's ask")
        keptAsk("the section's ask")
        b.api.compareGate = null
        compare.complete(PlainResult.STALE)
        b.seen()

        b.open()
        val create = CompletableDeferred<VaultActionResult>()
        b.api.createGate = create
        b.press(CREATE).tap.press(mapOf(NAME to "Team"))
        b.seen()
        allOff("the create")
        keptAsk("the create")
        create.complete(VaultActionResult.DONE)
        b.seen()
        b.screens.actions.closeSharing()
        b.seen()

        b.screens.actions.openSettings()
        b.seen()
        val open = CompletableDeferred<Unit>()
        b.api.openGate = open
        b.screens.actions.openRecovery {}
        b.seen()
        assertTrue(b.m.recoveryAwaited, "the bed: the card's ask")
        allOff("the card's ask")
        keptAsk("the card's ask")
        b.api.openGate = null
        open.complete(Unit)
        b.seen()
        b.screens.actions.closeRecovery()
        b.seen()
        b.screens.actions.closeSettings()
        b.seen()
        assertTrue(b.cnPresses().all { it.enabled }, "free again")

        // Try again runs: one ask at a time, for every prompt of the section.
        val gate = CompletableDeferred<ConnectResult>()
        b.api.retryGate = gate
        b.tap("${b.cnAt(a)}.tryAgain")
        assertEquals(1, b.api.retried.size, "the bed: asked")
        assertTrue(b.m.promptAsking(), "marked")
        allOff("while Try again runs")
        assertTrue(b.sectionPresses().none { it.enabled }, "the section's other press too")
        for (t in kept) t.press(emptyMap())
        b.seen()
        assertTrue((b.connectionActs(a) + b.connectionActs(o)).all { it == null }, "while Try again runs")
        assertEquals(1, b.api.retried.size, "one at a time")
        assertEquals(0, b.api.dropped.size, "one at a time")
        b.api.retryGate = null
        gate.complete(ConnectResult.DONE)
        b.seen()
        assertFalse(b.m.promptAsking(), "no mark left")
        assertTrue(b.cnPresses().all { it.enabled }, "free again")

        // A throw of the engine's call ends it too.
        b.api.retryThrows = true
        b.tap("${b.cnAt(o)}.tryAgain")
        assertEquals(2, b.api.retried.size, "the bed: asked")
        assertFalse(b.m.promptAsking(), "no mark left after a throw")
        b.api.retryThrows = false
        assertTrue(b.cnPresses().all { it.enabled }, "free again after a throw")
        b.tap("${b.cnAt(o)}.drop")
        assertSame(o, b.api.dropped.single())
    }

    /** Attack: an answer said nowhere, above the page, under the other prompt, in other words, under a renewed object, after a lock, or after its object went. */
    @Test
    fun anAnswerThatDidNotConnectIsSaidUnderItsOwnPromptObjectAndGoesWithIt() {
        val b = Bed()
        val a = ada()
        val o = bo()
        val bare = listOf("line", "tryAgain", "drop")
        val saying = listOf("line", "said", "tryAgain", "drop")
        b.offer(a, o)
        b.api.retryAnswer = ConnectResult.UNREACHABLE
        b.tap("${b.cnAt(o)}.tryAgain")
        assertSame(o, b.api.retried.single(), "the bed: asked")
        assertEquals(saying, b.cnKindsOf(o), "${b.ids()}")
        assertEquals(bare, b.cnKindsOf(a), "never under the other prompt")
        val said = b.line("${b.cnAt(o)}.said")
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertEquals(assertNotNull(IphoneText.forResult(ConnectResult.UNREACHABLE, 0)).shown(), said.text.shown(), "the words for that result")
        assertNull(b.m.saidOn(b.api.snapshot), "said once, under the prompt")
        assertNull(b.m.connectionPromptSaid(a))

        // Kept by the object across a new picture that turns the order.
        b.offer(o, a)
        assertEquals(saying, b.cnKindsOf(o))
        assertEquals(bare, b.cnKindsOf(a))

        // A new ask lets it go.
        b.api.retryAnswer = ConnectResult.DONE
        b.tap("${b.cnAt(o)}.tryAgain")
        assertFalse("said" in b.cnKinds(), "${b.ids()}")

        // Gone at a lock.
        b.api.retryAnswer = ConnectResult.UNREACHABLE
        b.tap("${b.cnAt(a)}.tryAgain")
        assertEquals(saying, b.cnKindsOf(a))
        b.relock()
        assertFalse("said" in b.cnKinds(), "gone at a lock: ${b.ids()}")
        assertNull(b.m.connectionPromptSaid(a))

        // Gone with its object, also when that object stands again.
        b.tap("${b.cnAt(a)}.tryAgain")
        assertEquals(saying, b.cnKindsOf(a))
        b.offer(ada(), o)
        assertFalse("said" in b.cnKinds(), "${b.ids()}")
        b.offer(a, o)
        assertFalse("said" in b.cnKinds(), "gone with its object: ${b.ids()}")

        // An answer that arrives after its object went is kept nowhere.
        val gate = CompletableDeferred<ConnectResult>()
        b.api.retryGate = gate
        b.tap("${b.cnAt(a)}.tryAgain")
        val renewed = ada()
        b.offer(renewed, o)
        gate.complete(ConnectResult.UNREACHABLE)
        b.seen()
        b.api.retryGate = null
        assertFalse("said" in b.cnKinds(), "${b.ids()}")
        assertNull(b.m.connectionPromptSaid(a))
        assertNull(b.m.connectionPromptSaid(renewed))
        b.crashes.none()
    }

    /** Attack: a press of the kind on, or an ask of it, under a page that hides the section. */
    @Test
    fun underAPageThatHidesTheSectionNoPressOfAConnectionNotMadeIsOnOrAsks() {
        val b = Bed()
        val a = ada()
        b.offer(a)
        val kept = b.cnPresses().map { it.tap }
        assertEquals(2, kept.size, "the bed: drawn")
        fun nothing(why: String) {
            val s = b.api.snapshot
            assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "the bed: $why")
            assertTrue(b.cnPresses().none { it.enabled }, "$why: ${b.ids()}")
            for (t in kept) t.press(emptyMap())
            b.seen()
            assertTrue(b.connectionActs(a).all { it == null }, why)
            b.cnAsksNone(why)
            assertNull(b.m.nameAsk.value, why)
        }

        b.api.comparing = CompareScreen.Waiting("user-k", "Kim")
        b.seen()
        nothing("under the comparison")
        b.api.comparing = null
        b.seen()

        b.open()
        b.screens.actions.openPeople {}
        b.seen()
        nothing("under the People page")
        b.screens.actions.closePeople()
        b.seen()
        assertTrue(b.cnPresses().all { it.enabled }, "back on a page that builds the section")
        b.crashes.none()
    }
}
