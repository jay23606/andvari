package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Surface as SkiaSurface

/**
 * The editors of an existing login, card and note, drawn over the fake and pressed at their real controls: an edit
 * opens through the kept forms, so no secret is read into the editor. A secret set in the item is drawn as the fixed
 * eight dots and read out as unchanged; its Show asks first and fills it only after a yes; a save that leaves it
 * untouched keeps the stored value, a typed one replaces it; a change made elsewhere meanwhile is refused with its
 * line. Where no form can be opened the editor says so in place of its fields.
 */
class EditorKeptFieldsDrawnTest {
    /** A content whose editors' forms cannot be opened, as the engine answers when it cannot hand one out. */
    private class NoKeptForms(inner: VaultContent) : VaultContent by inner {
        override fun keptLoginForm(itemId: String): LoginInput? = null
        override fun keptCardForm(itemId: String): CardInput? = null
        override fun keptNoteForm(itemId: String): NoteInput? = null
    }

    /** The fake app interface with [NoKeptForms] for its content, one per content it opens. */
    private class NoKeptFormsApi(private val inner: FakeDesktopAppApi) : DesktopAppApi by inner, AskAgainApi by inner {
        private var from: VaultContent? = null
        private var made: VaultContent? = null
        override val content: VaultContent?
            get() = inner.content?.let { now ->
                if (now !== from) {
                    from = now
                    made = NoKeptForms(now)
                }
                made
            }
    }

    /** [content] drawn in a window of the desktop's width; every node's text, field text and spoken words readable. */
    @OptIn(InternalComposeUiApi::class)
    private class Scene(content: @Composable () -> Unit) {
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val surface = SkiaSurface.makeRasterN32Premul(900, 3000)
        private var t = 0L
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(900, 3000), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = object : PlatformContext by PlatformContext.Empty {
                    override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                        override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                            owners += semanticsOwner
                        }

                        override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                            owners -= semanticsOwner
                        }

                        override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                        override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
                    }
                }
            },
            {},
        )

        init {
            scene.setContent { MaterialTheme { Surface { Column { content() } } } }
        }

        fun nodes(): List<SemanticsNode> {
            Snapshot.sendApplyNotifications()
            repeat(3) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
            return owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
        }

        fun texts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

        fun edited(): List<String> = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.EditableText)?.text }

        fun spoken(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

        fun everything(): List<String> = texts() + edited() + spoken()

        private fun pressAt(node: SemanticsNode?): Boolean {
            var n = node
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { nodes() }
                n = n.parent
            }
            return false
        }

        fun press(text: String): Boolean = pressAt(nodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } })

        fun pressNamed(name: String): Boolean = pressAt(nodes().firstOrNull { name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })

        /** Types [value] into the field labelled [label] (its label's text, or the words it is read out by), as typing does. */
        fun type(label: String, value: String): Boolean {
            var n: SemanticsNode? = nodes().firstOrNull { n ->
                n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } || label in n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
            while (n != null) {
                val set = n.config.getOrNull(SemanticsActions.SetText)
                if (set != null) return (set.action?.invoke(AnnotatedString(value)) ?: false).also { nodes() }
                n = n.parent
            }
            return false
        }

        fun close() = scene.close()
    }

    private val rfcKey = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    private val storedPw = "pw-k1"
    private val storedNotes = "nb-k1"
    private val storedNumber = "4242424242424242"
    private val storedCode = "7373"

    private val passwordLabel = UiText.ph(Placeholder.ITEM_PASSWORD)
    private val notesLabel = UiText.ph(Placeholder.ITEM_NOTES).shown()
    private val totpLabel = UiText.ph(Placeholder.ITEM_TOTP).shown()
    private val codeLabel = UiText.ph(Placeholder.ITEM_CARD_CODE).shown()
    private val numberLabel = UiText.ph(Placeholder.ITEM_CARD_NUMBER).shown()
    private val nameLabel = UiText.ph(Placeholder.ITEM_NAME).shown()
    private val saveWord = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val editWord = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()

    /** The approved line a kept field is read out by, {0} its label as drawn. */
    private fun keptHeard(label: String) = "{0}, unchanged. Type a new one to replace it.".replace("{0}", label)
    private val couldNotOpen = "andvari couldn't open this item for editing. Nothing was changed. Go back and try again."

    private class World(val api: DesktopAppApi, val ask: AskAgainApi, val c: FakeVaultContent, val id: String, val name: String) {
        lateinit var scene: Scene
    }

    private fun world(doc: ItemDoc, noForms: Boolean = false): World {
        val fake = FakeScenes.desktopAt(FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(fake.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val id = c.seed(vault, doc)
        c.nowMs = 1_111_111_111_000
        return World(if (noForms) NoKeptFormsApi(fake) else fake, fake, c, id, doc.name)
    }

    private fun login() = ItemDoc(
        type = "login", name = "Kept login", notes = storedNotes,
        login = LoginData(username = "me", password = storedPw, uris = listOf("https://k.example"), totp = "otpauth://totp/x?secret=$rfcKey"),
    )

    private fun card() = ItemDoc(
        type = "card", name = "Kept card",
        card = CardData(cardholderName = "Ana", number = storedNumber, expMonth = "4", expYear = "2031", securityCode = storedCode),
    )

    private fun note() = ItemDoc(type = "note", name = "Kept note", notes = storedNotes)

    /** The vault's section as the window draws it, the item opened and its Edit pressed. */
    private fun World.editor(): World {
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        scene = Scene { VaultItemsSection(m) }
        assertTrue(scene.press(name), "the item is listed: ${scene.texts()}")
        assertTrue(scene.press(editWord), "its Edit is drawn: ${scene.texts()}")
        return this
    }

    private fun World.asking(): AskState.Asking = assertIs<AskState.Asking>(api.snapshot.ask, "the ask is on show")

    private fun World.yes() = ask.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())

    private fun World.stored(field: SecretField): String? = c.revealSecret(id, field)

    private fun World.noneSays(vararg secrets: String) {
        val all = scene.everything()
        // The scan sees what is drawn: the item's name is in its field.
        assertTrue(all.any { it == name }, "the editor is drawn: $all")
        for (s in secrets) assertTrue(all.none { s in it }, "no node holds $s: $all")
    }

    private fun <T> World.use(body: World.() -> T): T = try { body() } finally { scene.close() }

    @Test
    fun aLoginsKeptSecretsDrawEightDotsAreHeardAsUnchangedAndNoneIsRead() = world(login()).editor().use {
        noneSays(storedPw, storedNotes, rfcKey)
        for (label in listOf(passwordLabel.shown(), notesLabel, totpLabel)) {
            assertTrue(keptHeard(label) in scene.spoken(), "$label is heard as kept: ${scene.spoken()}")
        }
        assertEquals(3, scene.edited().count { it == MASK }, "three kept fields draw eight dots: ${scene.edited()}")
        assertTrue(scene.spoken().none { '\u2022' in it }, "no dot is heard")
        assertNull(api.snapshot.ask, "opening the editor asks nothing")
    }

    @Test
    fun aCardsKeptNumberAndCodeDrawEightDotsAndNoDigitIsRead() = world(card()).editor().use {
        noneSays(storedNumber, storedNumber.takeLast(8), storedCode)
        assertTrue(keptHeard(numberLabel) in scene.spoken(), "the number is heard as kept: ${scene.spoken()}")
        assertTrue(keptHeard(codeLabel) in scene.spoken(), "the code is heard as kept: ${scene.spoken()}")
        assertEquals(2, scene.edited().count { it == MASK }, "two kept fields draw eight dots: ${scene.edited()}")
    }

    @Test
    fun showAsksFirstAndFillsTheFieldOnlyAfterAYes() = world(login()).editor().use {
        assertTrue(scene.pressNamed(eyeButtonName(false, passwordLabel).shown()), "the kept password's Show is drawn")
        val asked = asking()
        assertEquals(SecretUse.SHOW, asked.use)
        assertEquals(id, asked.itemId)
        noneSays(storedPw)
        yes()
        assertNull(api.snapshot.ask, "the yes ends the ask")
        assertTrue(storedPw in scene.edited(), "the password fills its field after the yes: ${scene.edited()}")
        assertFalse(keptHeard(passwordLabel.shown()) in scene.spoken(), "the field is no longer kept")
        noneSays(storedNotes, rfcKey)
    }

    @Test
    fun aCancelledShowFillsNothing() = world(login()).editor().use {
        assertTrue(scene.pressNamed(eyeButtonName(false, UiText.ph(Placeholder.ITEM_NOTES)).shown()), "the kept notes' Show is drawn")
        asking()
        ask.cancelAsk()
        noneSays(storedNotes)
        assertTrue(keptHeard(notesLabel) in scene.spoken(), "still kept")
    }

    @Test
    fun aSaveThatTouchesNoSecretKeepsEachAsStored() = world(login()).editor().use {
        assertTrue(scene.type(nameLabel, "Kept login 2"), "the name field is drawn")
        assertTrue(scene.press(saveWord), "Save is drawn")
        assertEquals("Kept login 2", c.itemDetail(id)?.name)
        assertEquals(storedPw, stored(SecretField.PASSWORD), "the password as stored")
        assertEquals(storedNotes, stored(SecretField.NOTES), "the notes as stored")
        assertEquals("otpauth://totp/x?secret=$rfcKey", stored(SecretField.TOTP_SECRET), "the key as stored")
    }

    @Test
    fun aTypedPasswordReplacesItAndTheOthersStayAsStored() = world(login()).editor().use {
        assertTrue(scene.type(keptHeard(passwordLabel.shown()), "pw-n1"), "the kept password takes typing")
        assertFalse(keptHeard(passwordLabel.shown()) in scene.spoken(), "typing ends the kept state")
        assertTrue(scene.press(saveWord))
        assertEquals("pw-n1", stored(SecretField.PASSWORD))
        assertEquals(storedNotes, stored(SecretField.NOTES))
    }

    @Test
    fun clearingAKeptFieldIsAnEdit() = world(login()).editor().use {
        assertTrue(scene.type(keptHeard(notesLabel), "x"))
        assertTrue(scene.type(notesLabel, ""), "the notes field clears")
        assertTrue(scene.press(saveWord))
        assertTrue(stored(SecretField.NOTES).isNullOrEmpty(), "the notes are cleared: ${stored(SecretField.NOTES)}")
        assertEquals(storedPw, stored(SecretField.PASSWORD))
    }

    @Test
    fun aKeptFieldChangedElsewhereIsRefusedWithItsLine() = world(login()).editor().use {
        val elsewhere = LoginInput("Kept login", "me", "pw-x1", listOf("https://k.example"), storedNotes, "otpauth://totp/x?secret=$rfcKey", false)
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(id, elsewhere, null) })
        assertTrue(scene.type(nameLabel, "Kept login 3"))
        assertTrue(scene.press(saveWord))
        val line = ContentCopy.forRefusal("item_changed", 409, ContentCopy.During.SAVE)
        assertTrue(line in scene.texts(), "the refusal's line: ${scene.texts()}")
        assertEquals("pw-x1", stored(SecretField.PASSWORD), "nothing written over the change")
        assertEquals("Kept login", c.itemDetail(id)?.name)
    }

    @Test
    fun aNotesTitleEditSavesWithItsBodyKept() = world(note()).editor().use {
        noneSays(storedNotes)
        assertTrue(keptHeard(notesLabel) in scene.spoken(), "the body is heard as kept: ${scene.spoken()}")
        assertTrue(scene.type(nameLabel, "Kept note 2"))
        assertTrue(scene.press(saveWord))
        assertEquals("Kept note 2", c.itemDetail(id)?.name)
        assertEquals(storedNotes, stored(SecretField.NOTES), "the body as stored")
    }

    @Test
    fun whereNoFormOpensTheEditorSaysSoInPlaceOfItsFields() = world(login(), noForms = true).editor().use {
        assertTrue(couldNotOpen in scene.texts(), "the line: ${scene.texts()}")
        assertFalse(saveWord in scene.texts(), "no Save")
        assertFalse(nameLabel in scene.texts(), "no fields")
        assertTrue(scene.everything().none { storedPw in it || storedNotes in it }, "no secret")
    }
}
