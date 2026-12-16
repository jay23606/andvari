package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.CredentialIdentity
import io.silencelen.andvari.core.app.ExtensionAvailability
import io.silencelen.andvari.core.app.ExtensionFill
import io.silencelen.andvari.core.app.ExtensionUnlock
import io.silencelen.andvari.core.app.FillUnlockRecord
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.KeptWayOut
import io.silencelen.andvari.core.app.KitWipedNotice
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.PendingSaveView
import io.silencelen.andvari.core.app.content.ContentFillSnapshot
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.FillSnapshotItem
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.FillUnlockRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.onboard.VaultKeySeal
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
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
 * Five things the lock screen, the system's list of logins, card filling and the waiting saves of the iPhone do that
 * no other test holds: two lock rows drawn from the lock screen's flags, which end line the lock screen shows, which
 * logins the system is handed, each field of a card the extension releases, and the presses of a waiting save over a
 * vault that cannot take it.
 */
class IphoneRowsUnseenCasesTest {
    private val crypto = createCryptoProvider()

    // ---- the lock screen ----

    /** The model and the lock rows over a locked account, with a snapshot the case builds by hand. */
    private class UnseenLockBed {
        val crashes = Crashes()
        val api = fake(FakeScene.LOCKED)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val form = IphoneForm(m, null, {}, {})
        private var set: AppSnapshot? = null

        fun shown(): LockedScreen = assertNotNull(api.snapshot.locked, "the bed: the lock screen is on show")

        /** A lock screen of the account on show, its prompt carrying [mark], with these flags. */
        fun screen(
            mark: String = "",
            signedOutByServer: Boolean = false,
            previous: Boolean = false,
            notConfirmed: Boolean = false,
            keys: CopyLine? = null,
        ): LockedScreen {
            val p = shown().prompt
            return LockedScreen(
                MasterPasswordPrompt(p.email, p.instance, mark),
                quickUnlock = false,
                signedOutByServer = signedOutByServer,
                previousPasswordOpensCopy = previous,
                sessionNotConfirmed = notConfirmed,
                keysAtServerLine = keys,
            )
        }

        fun lockWith(locked: LockedScreen, notice: KitWipedNotice? = null) {
            val s = api.snapshot
            set = AppSnapshot(AppPhase.LOCKED, null, locked, null, s.instance, s.oldData, false, kitWiped = notice)
        }

        fun snapshot(): AppSnapshot = set ?: api.snapshot

        fun rows(): List<IphoneRow> {
            val list = IphoneLockRows.locked(form, m, "case", { snapshot() }, screens.actions)
            return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        }

        fun ids(): List<String> = rows().map { it.id }.filter { !it.startsWith("frame.") }

        inline fun <reified T : IphoneRow> row(id: String): T = assertIs<T>(rows().single { it.id == id }, id)

        fun wiped(wayOut: KeptWayOut?, named: String?): KitWipedNotice =
            KitWipedNotice("ann@example.test", CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, null, wayOut, false, named)
    }

    /** Attack: a line of keys kept at the server, or of a previous password that still opens the copy, drawn twice, plain, or not at all. */
    @Test
    fun theKeysAtServerLineAndThePreviousPasswordLineStandOnceEach() {
        val b = UnseenLockBed()
        val keys = CopyLine.of(CopyKey.UNLOCK_KEYS_AT_SERVER)

        b.lockWith(b.screen(keys = keys))
        val only = b.row<IphoneRow.Line>("lock.keysAtServer")
        assertEquals(IphoneLineLook.PLAIN, only.look, "the keys line is plain")
        assertEquals(keys.english, only.text.shown(), "it says the line it was handed")
        assertEquals(1, b.ids().count { it == "lock.keysAtServer" }, "once")
        assertTrue("lock.previous" !in b.ids(), "no previous line while the flag is off")
        assertTrue("lock.end" !in b.ids(), "no end line while the session stands")

        b.lockWith(b.screen(previous = true))
        val previous = b.row<IphoneRow.Line>("lock.previous")
        assertEquals(IphoneLineLook.ERROR, previous.look, "the previous line is in the error look")
        val ph = assertIs<IphoneText.Ph>(previous.text, "the previous line is the placeholder's")
        assertSame(IphonePlaceholder.LOCK_PREVIOUS_PASSWORD_OPENS, ph.placeholder)
        assertEquals(1, b.ids().count { it == "lock.previous" }, "once")
        assertTrue("lock.keysAtServer" !in b.ids(), "no keys line while none is handed")

        b.lockWith(b.screen(signedOutByServer = true, previous = true, keys = keys))
        val ids = b.ids()
        for (id in listOf("lock.end", "lock.keysAtServer", "lock.previous", "lock.gap")) assertEquals(1, ids.count { it == id }, "$id once")
        val order = ids.filter { it in setOf("lock.title", "lock.end", "lock.keysAtServer", "lock.previous", "lock.gap", "lock.password") }
        assertEquals(listOf("lock.end", "lock.title", "lock.keysAtServer", "lock.previous", "lock.gap", "lock.password"), order, "the order, the end line a notice above the title: $ids")
        b.crashes.none()
    }

    /** Attack: the plain end line drawn where a way out that signs the kept account out stands, or the beside line where none does. */
    @Test
    fun theEndLineIsTheBesideLineOnlyWhereTheSignOutWayOutStands() {
        val b = UnseenLockBed()
        val mark = "unseen-mark"
        val keys = CopyLine.of(CopyKey.UNLOCK_KEYS_AT_SERVER)
        val cases = listOf(
            Triple(b.screen(mark, signedOutByServer = true, notConfirmed = true), CopyKey.SESSION_NOT_CONFIRMED, CopyKey.SESSION_NOT_CONFIRMED_SIGN_OUT_FIRST),
            Triple(b.screen(mark, signedOutByServer = true, keys = keys), CopyKey.SIGNED_OUT_KEYS_AT_SERVER, CopyKey.SIGNED_OUT_KEYS_AT_SERVER_SIGN_OUT_FIRST),
        )
        for ((screen, plain, beside) in cases) {
            assertEquals(plain, screen.endLine, "the bed: the plain end line")
            assertEquals(beside, screen.endLineBesideSignOut, "the bed: the beside line")
            val plainText = IphoneText.of(plain).shown()
            val besideText = IphoneText.of(beside).shown()
            assertNotEquals(plainText, besideText, "the bed: two different lines")

            b.lockWith(screen, b.wiped(KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, mark))
            assertTrue(IphoneEntryRows.signOutWayOutStands(b.snapshot()), "the bed: the way out stands")
            val standing = b.row<IphoneRow.Line>("lock.end")
            assertEquals(besideText, standing.text.shown(), "the beside line where the way out stands")
            assertEquals(IphoneLineLook.ERROR, standing.look)

            for ((what, notice) in listOf(
                "no notice" to null,
                "another way out" to b.wiped(KeptWayOut.REMOVE_THIS_COPY, mark),
                "another kept account" to b.wiped(KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, mark + "-other"),
                "no kept account named" to b.wiped(KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, null),
            )) {
                b.lockWith(screen, notice)
                assertEquals(plainText, b.row<IphoneRow.Line>("lock.end").text.shown(), "the plain end line with $what")
            }
        }
        b.crashes.none()
    }

    // ---- the system's list of logins ----

    private class UnseenLoginsBed(crypto: io.silencelen.andvari.core.crypto.CryptoProvider) {
        val e = RestoredStopRig.env(crypto)
        val crashes = Crashes()
        val m: IphoneTrustModel

        init {
            runBlocking {
                e.signUp()
                e.app.lock()
                e.unlock()
            }
            m = model(e.app, crashes, clock = { 0L })
            m.onSnapshot(e.app.snapshot)
        }

        fun save(vaultId: String?, login: LoginInput) = runBlocking {
            val c = assertNotNull(e.app.content, "the bed: a vault is open")
            assertEquals(ActionResult.Ok, c.saveLogin(null, login, vaultId), "the bed: saved")
        }

        fun saveCard(card: CardInput) = runBlocking {
            val c = assertNotNull(e.app.content, "the bed: a vault is open")
            assertEquals(ActionResult.Ok, c.saveCard(null, card, null), "the bed: the card is saved")
        }

        fun sent() = runBlocking {
            val c = assertNotNull(e.app.content, "the bed: a vault is open")
            assertEquals(ActionResult.Ok, c.syncQuietly(), "the bed: sent")
            m.onSnapshot(e.app.snapshot)
        }

        fun idOf(name: String): String = assertNotNull(e.app.content).state.items.single { it.name == name }.itemId

        fun handed(): List<CredentialIdentity> = assertIs<IphoneSystemLogins.Hold>(m.systemLogins()).list
    }

    private fun unseenLogin(name: String, username: String, vararg addresses: String) =
        LoginInput(name, username, "Unseen-word-$name", addresses.toList(), "", "", false)

    private fun unseenCard() = CardInput("Visa", "Ana", "4242424242424242", "07", "31", "123", "94107", "", false)

    /** Attack: a login the system cannot use handed over, or a login it can use dropped, or an emptied list answered as no list. */
    @Test
    fun theListHandedToTheSystemLeavesOutWhatItCannotUse() {
        val b = UnseenLoginsBed(crypto)
        b.save(null, unseenLogin("Bank", "ann", "https://bank.test"))
        b.save(null, unseenLogin("NoUser", "", "https://nouser.test"))
        b.save(null, unseenLogin("AppOnly", "dee", "androidapp://com.shop.app"))
        b.saveCard(unseenCard())
        b.sent()

        val handed = b.handed()
        val ids = handed.map { it.itemId }.toSet()
        assertTrue(b.idOf("Bank") in ids, "the control: a plain login is handed: $handed")
        assertTrue(b.idOf("NoUser") !in ids, "a login with no username is left out")
        assertTrue(b.idOf("Visa") !in ids, "a card is left out")
        assertTrue(b.idOf("AppOnly") !in ids, "a login whose only address is an app's is left out")
        assertEquals(setOf("bank.test"), handed.map { it.host }.toSet(), "only the one web host")
        b.crashes.none()
    }

    /** Attack: a vault holding only logins the system cannot use answered as a vault that is gone, or locked. */
    @Test
    fun aVaultHoldingOnlyWhatTheSystemCannotUseHandsAnEmptyList() {
        val b = UnseenLoginsBed(crypto)
        b.save(null, unseenLogin("NoUser", "", "https://nouser.test"))
        b.save(null, unseenLogin("AppOnly", "dee", "androidapp://com.shop.app"))
        b.saveCard(unseenCard())
        b.sent()
        assertEquals(3, assertNotNull(b.e.app.content).state.items.size, "the bed: three items are saved")
        val answer = b.m.systemLogins()
        assertEquals(IphoneSystemLogins.Hold(emptyList()), answer, "held, and empty: $answer")
        b.crashes.none()
    }

    // ---- card filling ----

    private inner class UnseenCardBed(val cards: List<Pair<String, CardData>>) {
        val origin = "https://vault.example.com"
        val userId = "0b0b0b0b-0000-4000-8000-000000000001"
        val loginId = "11111111-1111-4111-8111-111111111111"
        val vaultId = "33333333-3333-4333-8333-333333333333"
        val wrap = TestKeyWrap()
        val clocks = TestClocks()
        val record = FillUnlockRig.WatchedStore()
        val fill = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
        val uvk = ByteArray(32) { (it * 7 + 3).toByte() }
        val slot = "andvari.ovh.test.qk"
        val ids = cards.indices.associate { cards[it].first to "22222222-2222-4222-8222-22222222222$it" }

        init {
            val aad = "andvari/ovh|quick-unlock|$origin|$userId".encodeToByteArray()
            val prepared = assertIs<KeyWrapPrepare.Prepared>(runBlocking { wrap.prepare(slot, aad) })
            val sealed = assertNotNull(prepared.sealer.seal(uvk))
            wrap.prompts = 0
            val items = ArrayList<FillSnapshotItem>()
            items += FillSnapshotItem(loginId, vaultId, 1, 1, ItemDoc("login", "Bank", login = LoginData("ana", "pw-bank", listOf("https://bank.test"), "")))
            for ((name, card) in cards) items += FillSnapshotItem(ids.getValue(name), vaultId, 1, 1, ItemDoc("card", name, card = card))
            fill.write(
                VaultKeySeal.seal(crypto, uvk, userId, ContentFillSnapshot.PURPOSE, ContentFillSnapshot(origin = origin, userId = userId, items = items, writtenAtMs = 1).encode()),
            )
            val r = FillUnlockRecord(
                FillUnlockRecord.VERSION, FillUnlockRecord.KIND, origin, userId, "ann@example.test", slot, Bytes.toB64(sealed),
                clocks.wall, clocks.mono, clocks.wall - clocks.mono, clocks.boot, clocks.wall, true, clocks.wall,
            )
            record.write(r.encode())
        }

        suspend fun open(): ExtensionFill {
            val ext = ExtensionFill(crypto, record, fill, queue, wrap, clocks)
            assertIs<ExtensionAvailability.Ready>(ext.availability(), "the bed: ready")
            assertEquals(ExtensionUnlock.Unlocked, ext.unlock(), "the bed: unlocked")
            return ext
        }
    }

    /** Attack: a field of a card released under another name, an empty or unknown name or a login's id releasing something, a half expiry taken whole. */
    @Test
    fun eachFieldOfACardIsReleasedUnderItsOwnNameAndNothingElseIs() = runBlocking<Unit> {
        val full = CardData(cardholderName = "Ana", number = "4242424242424242", expMonth = "07", expYear = "31", securityCode = "123", postalCode = "94107")
        val monthOnly = CardData(expMonth = "07")
        val bed = UnseenCardBed(listOf("visa" to full, "Amex" to monthOnly))
        val ext = bed.open()
        val visa = bed.ids.getValue("visa")
        val amex = bed.ids.getValue("Amex")
        assertEquals("07", ext.cardField(visa, "expMonth"))
        assertEquals("31", ext.cardField(visa, "expYear"))
        assertEquals("123", ext.cardField(visa, "cvv"))
        assertEquals("Ana", ext.cardField(visa, "name"))
        assertEquals("94107", ext.cardField(visa, "postal"))
        assertNull(ext.cardField(visa, ""), "an empty field name gives nothing")
        assertNull(ext.cardField(visa, "bogus"), "an unknown field name gives nothing")
        assertNull(ext.cardField(bed.loginId, "number"), "a login's id gives nothing")
        assertNull(ext.cardField(bed.loginId, "name"), "a login's id gives nothing, whatever the field")
        assertNull(ext.cardField(amex, "expYear"), "a field the card does not hold gives nothing")
        assertEquals("07", ext.cardField(amex, "expMonth"))

        val listed = ext.cards().associateBy { it.name }
        assertEquals(setOf("visa", "Amex"), listed.keys)
        val half = listed.getValue("Amex")
        assertFalse(half.hasExpiry, "a card with only a month has no expiry")
        assertFalse(half.hasNumber)
        assertFalse(half.hasCvv)
        assertFalse(half.hasName)
        val whole = listed.getValue("visa")
        assertTrue(whole.hasExpiry && whole.hasNumber && whole.hasCvv && whole.hasName, "the control: a whole card says it has all four")
        ext.close()
    }

    /** Attack: cards listed in the order they were saved, or with capitals first. */
    @Test
    fun twoCardsComeSortedByNameWithoutRegardToCase() = runBlocking<Unit> {
        val one = CardData(number = "4242424242424242")
        val bed = UnseenCardBed(listOf("visa" to one, "Zeta" to one, "Amex" to one))
        val ext = bed.open()
        assertEquals(listOf("Amex", "visa", "Zeta"), ext.cards().map { it.name })
        ext.close()
    }

    // ---- the waiting saves ----

    /** The fake, handing its open content with the waiting logins this bed chooses. */
    private class UnseenSaving(val fake: FakeAppApi) : AppApi by fake {
        var pending: List<PendingSaveView> = emptyList()
        var stopped = false
        var syncStopped = false
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state.unseenWith(pending, stopped, syncStopped)

            override fun observe(listener: (ContentState) -> Unit) = inner.observe { listener(it.unseenWith(pending, stopped, syncStopped)) }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class UnseenPendingBed {
        val crashes = Crashes()
        val api = UnseenSaving(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            api.fake.fakeContent!!.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
            api.pending = listOf(PendingSaveView(UNSEEN_ONE, UNSEEN_HOST, UNSEEN_USER, null, false, null, "k9-detail"))
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

        fun mark(): String = all().map { it.id }.first { it.startsWith("$UNSEEN_PENDING.") && it.endsWith(".0.name") }.removePrefix("$UNSEEN_PENDING.").substringBefore('.')

        fun press(part: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == "$UNSEEN_PENDING.${mark()}.0.$part" }, part)

        fun line(part: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == "$UNSEEN_PENDING.${mark()}.0.$part" }, part)
    }

    /** Attack: a save left pressable over a vault that cannot take it, or its show and discard shut with it. */
    @Test
    fun aWaitingSaveOverAVaultThatCannotTakeItHasOnlyItsSaveShut() {
        val b = UnseenPendingBed()
        assertTrue(b.press("save").enabled, "the bed: a vault that takes it has the save press on")

        for (stop in 0 until 2) {
            b.api.stopped = stop == 0
            b.api.syncStopped = stop == 1
            b.seen()
            assertFalse(b.press("save").enabled, "save is off at $stop")
            assertTrue(b.press("discard").enabled, "discard is on at $stop")
            assertTrue(b.press("show").enabled, "show is on at $stop")
        }
        b.crashes.none()
    }

    /** Attack: an empty username drawn as a separator with nothing after it. */
    @Test
    fun aWaitingSaveWithNoUsernameShowsTheSiteAlone() {
        val b = UnseenPendingBed()
        assertEquals("$UNSEEN_HOST  ·  $UNSEEN_USER", b.line("name").text.shown(), "the bed: with a username it shows both")
        b.api.pending = listOf(PendingSaveView(UNSEEN_ONE, UNSEEN_HOST, "", null, false, null, "k9-detail"))
        b.seen()
        assertEquals(UNSEEN_HOST, b.line("name").text.shown(), "the site alone")
        b.crashes.none()
    }

    private companion object {
        const val UNSEEN_PENDING = "vault.saves.pending"
        const val UNSEEN_ONE = "k9-id-one"
        const val UNSEEN_HOST = "k9-host-one.example"
        const val UNSEEN_USER = "k9-user"

        fun ContentState.unseenWith(p: List<PendingSaveView>, stopped: Boolean, syncStopped: Boolean) = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices,
            sync = if (syncStopped) io.silencelen.andvari.core.app.content.VaultSyncState.STOPPED else sync,
            queued = queued, serverStopped = serverStopped || stopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = p, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }
}
