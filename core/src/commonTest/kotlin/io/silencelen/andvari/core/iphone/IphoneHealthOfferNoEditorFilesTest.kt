package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.HealthOfferView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The offer's save of a new password is no editor's Save: it takes no file an editor of that login added or took off,
 * and keeps nothing to finish after a lock. The iPhone never has that editor open while the offer is taken (the offer
 * asks nothing while any editor stands, and no editor opens while its save runs), so the editor's files are set up here
 * through the content's own calls, as an editor sets them up.
 */
class IphoneHealthOfferNoEditorFilesTest {
    /**
     * The fake, handing a content of this bed's own over the fake's open vault, one that keeps what it keeps to finish
     * later across a lock as the engine's does, with a health view this bed sets.
     */
    private class Keeping(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var view: HealthView = view()
        val answers = ArrayList<ActionResult>()

        /** Where set, the save's answer waits for it. */
        var hold: CompletableDeferred<Unit>? = null

        /** The content of this unlock; a new one, over the same pretend server and the same kept records, after a lock. */
        var now: FakeVaultContent = FakeVaultContent(createCryptoProvider(), InMemorySaveQueue())
            private set
        private var shut = false
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            var open = false

            override val state: ContentState get() = inner.state.with(if (open) view else null)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.with(if (open) view else null)) }
                return object : Subscription {
                    override fun close() {
                        listeners.remove(key)
                        under.close()
                    }
                }
            }

            fun hand() {
                for (l in listeners.values.toList()) l(state)
            }

            override fun openHealth() {
                open = true
                hand()
            }

            override fun closeHealth() {
                open = false
                hand()
            }

            override fun refreshHealth() = Unit

            override fun answerBadOffer(opening: Boolean) = Unit

            override fun generatePassword(settings: GeneratorSettings): String = MADE

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                val r = inner.saveLogin(itemId, input, vaultId)
                answers += r
                hold?.await()
                return r
            }
        }

        /** As the engine's lock: an open editor with work not saved is noted, then the content closes. */
        override fun lock() {
            if (fake.content != null && !shut) {
                now.editorAtLock()
                now.close()
                shut = true
            }
            fake.lock()
        }

        override val snapshot: AppSnapshot get() = fake.snapshot

        val flow = MutableStateFlow(fake.snapshot)
        override val snapshots: StateFlow<AppSnapshot> get() = flow

        override val content: VaultContent?
            get() {
                if (fake.content == null) return null
                if (shut) {
                    now = now.reopened()
                    shut = false
                }
                val h = handed
                return if (h != null && h.inner === now) h else Content(now).also { handed = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Keeping(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions
        val login: String
        val seeded: String

        init {
            login = api.now.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = NAME, login = LoginData(USER, STORED, listOf(SITE))))
            seeded = api.now.seedAttachment(login, SEEDED, byteArrayOf(1, 2, 3, 4))
            api.fake.askOff()
            seen()
        }

        fun seen() {
            api.flow.value = api.snapshot
            m.onSnapshot(api.snapshot)
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

        /** The content the model hands now. */
        fun shown(): VaultContent = assertNotNull(m.content.value, "the bed: the vault is open")

        /**
         * The files of an editor of the login, through the content's own calls: its draft opened, a file added, and
         * where [remove] holds, the seeded file taken off; the editor then holds work not saved.
         */
        fun editorFiles(remove: Boolean) {
            val c = shown()
            c.openAttachmentDraft(login)
            assertEquals(ActionResult.Ok, runBlocking { c.addAttachment(ADDED, byteArrayOf(5, 6, 7)) }, "the bed: the file is added")
            if (remove) c.removeAttachment(seeded)
            c.editorUnsaved(true)
            val d = assertNotNull(c.state.attachmentDraft, "the bed: the editor's draft")
            assertEquals(listOf(ADDED), d.added.map { it.name }, "the bed: its added file")
            assertEquals(!remove, d.kept.any { it.id == seeded }, "the bed: the seeded file as the draft holds it")
        }

        /** Password health, its offer of a new password for the login, and that offer's press. */
        fun offer() {
            actions.openHealth()
            seen()
            api.view = api.view.copy(offerBad = HealthOfferView(login, NAME))
            seen()
            assertIs<IphoneRow.Press>(all().single { it.id == "$NEW.$login" }).tap.press(emptyMap())
            seen()
        }

        fun stored(): String = api.now.revealSecret(login, SecretField.PASSWORD).orEmpty()
        fun files(): List<String> = assertNotNull(api.now.itemDetail(login), "the login").attachments.map { it.name }

        fun lock() {
            actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }
    }

    private companion object {
        const val NEW = "vault.health.offer.bad.new"
        const val NAME = "o5-bank"
        const val USER = "o5-user"
        const val STORED = "o5-old1"
        const val MADE = "o5-New2"
        const val SITE = "https://o5.example"
        const val SEEDED = "o5-kept.txt"
        const val ADDED = "o5-added.txt"

        fun view() = HealthView(HealthTilesView(1, 0, 0, null, null, 0, 0, 0), emptyList(), emptyList(), emptyList(), emptyList(), false, false, null, false, null, null, null, null)

        fun ContentState.with(h: HealthView?): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = h, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }

    /**
     * Attack: the offer's save takes the file an editor added to that login and keeps itself to finish later; it fails,
     * a lock comes before its answer, and the unlock's first sync finishes it: the login then holds a password the site
     * never got, with no word that the offer failed.
     */
    @Test
    fun aFailedOfferSaveBesideAnEditorsAddedFileLeavesNothingToFinishAfterALock() {
        val b = Bed()
        b.editorFiles(remove = false)
        val hold = CompletableDeferred<Unit>()
        b.api.hold = hold
        b.api.now.failNextWith(ItemFailure.Unreachable(NoAnswerKind.TRANSPORT))
        b.offer()
        assertIs<ActionResult.Failed>(b.api.answers.singleOrNull(), "the bed: the offer's save was asked once, and failed")
        // The lock comes while the save's answer is on its way: no editor opens for it.
        b.lock()
        hold.complete(Unit)
        b.seen()
        b.unlock()
        assertEquals(ActionResult.Ok, runBlocking { b.shown().syncQuietly() }, "the bed: the unlock's first sync")
        assertEquals(STORED, b.stored(), "the login does not hold the made password")
        assertEquals(listOf(SEEDED), b.files(), "nor the editor's added file")
        assertEquals(0, b.shown().keptSavesWaiting(), "nothing of the offer is kept to finish")
        assertTrue(b.shown().state.noticeKind != ContentNoticeKind.KEPT_SAVE, "no kept save finished: ${b.shown().state.notice}")
        b.crashes.none()
    }

    /**
     * Attack: the offer's save stores the file an editor added to that login, drops the file the editor took off, or
     * takes the editor's draft away with it.
     */
    @Test
    fun aSavedOfferStoresThePasswordAloneAndLeavesTheEditorsFilesToItsOwnSave() {
        val b = Bed()
        b.editorFiles(remove = true)
        val sent = b.api.now.uploadedFiles
        b.offer()
        assertEquals(ActionResult.Ok, b.api.answers.singleOrNull(), "the bed: the offer's save was asked once, and went")
        assertEquals(MADE, b.stored(), "the made password is stored")
        assertEquals(listOf(SEEDED), b.files(), "the added file is not stored, and the file the editor took off is still on the item")
        assertEquals(sent, b.api.now.uploadedFiles, "no file went up")
        val d = assertNotNull(b.shown().state.attachmentDraft, "the editor's draft is still open")
        assertEquals(listOf(ADDED), d.added.map { it.name }, "it still holds its added file")
        assertTrue(d.kept.none { it.id == b.seeded }, "and still takes the seeded file off")
        b.crashes.none()
    }
}
