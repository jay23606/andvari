package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Looper
import android.util.TypedValue
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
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
 * The editors of an existing login, card and note, drawn over the fake and pressed at their real controls: an edit
 * opens through the kept forms, so no secret is read into the editor. A secret set in the item is drawn as the fixed
 * eight dots and read out as unchanged; its Show asks first and fills it only after a yes; a save that leaves it
 * untouched keeps the stored value, a typed one replaces it; a change made elsewhere meanwhile is refused with its
 * line. Where no form can be opened the editor says so in place of its fields. The one-time code row says that its
 * key makes no code only after a yes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class EditorKeptFieldsDrawnTest {
    /**
     * The module's unit tests carry no compiled resources: a lookup a control makes answers an empty text here, and a
     * drawing (the top bar's name) a one-dot picture.
     */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()
            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                try { super.getValue(id, outValue, resolveRefs) } catch (_: NotFoundException) {
                    outValue.type = TypedValue.TYPE_STRING
                    outValue.string = "res/drawable/stand_in.png"
                }
            }
            override fun getDrawable(id: Int, theme: Theme?): Drawable =
                try { super.getDrawable(id, theme) } catch (_: NotFoundException) { BitmapDrawable(this, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) }
        }

        override fun getResources(): Resources = words
    }

    /** A content whose editors' forms cannot be opened, as the engine answers when it cannot hand one out. */
    private class NoKeptForms(inner: VaultContent) : VaultContent by inner {
        override fun keptLoginForm(itemId: String): LoginInput? = null
        override fun keptCardForm(itemId: String): CardInput? = null
        override fun keptNoteForm(itemId: String): NoteInput? = null
    }

    /** The fake app interface with [NoKeptForms] for its content, one per content it opens. */
    private class NoKeptFormsApi(private val inner: FakeAppApi) : AppApi by inner, AskAgainApi by inner {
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

    private val rfcKey = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    private val storedPw = "pw-k1"
    private val storedNotes = "nb-k1"
    private val storedNumber = "4242424242424242"
    private val storedCode = "7373"
    private val eight = MASK

    private val passwordLabel = UiText.ph(Placeholder.ITEM_PASSWORD).shown()
    private val notesLabel = UiText.ph(Placeholder.ITEM_NOTES).shown()
    private val totpLabel = UiText.ph(Placeholder.ITEM_TOTP).shown()
    private val codeLabel = UiText.ph(Placeholder.ITEM_CARD_CODE).shown()
    private val numberLabel = UiText.ph(Placeholder.ITEM_CARD_NUMBER).shown()
    private val nameLabel = UiText.ph(Placeholder.ITEM_NAME).shown()
    private val saveWord = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val showName = UiText.ph(Placeholder.ITEM_REVEAL).shown()
    private val copyWord = UiText.ph(Placeholder.ITEM_COPY).shown()

    /** The approved line a kept field is read out by, {0} its label as drawn. */
    private fun keptHeard(label: String) = "{0}, unchanged. Type a new one to replace it.".replace("{0}", label)
    private val couldNotOpen = "andvari couldn't open this item for editing. Nothing was changed. Go back and try again."
    private val makesNoCode = "andvari can't make a code from this item's setup key. Edit the item and enter the key again."

    private class World(val api: AppApi, val ask: AskAgainApi, val c: FakeVaultContent, val id: String) {
        lateinit var activity: ComponentActivity

        /** The theme's colours as the screen draws them, read once it is composed. */
        var tones: ColorScheme? = null
    }

    /** Every window this test drew. */
    private val opened = mutableListOf<ActivityController<ComponentActivity>>()

    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun world(doc: ItemDoc, noForms: Boolean = false): World {
        val fake = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(fake.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val id = c.seed(vault, doc)
        c.nowMs = 1_111_111_111_000
        return World(if (noForms) NoKeptFormsApi(fake) else fake, fake, c, id)
    }

    private fun login(notes: String? = storedNotes) = ItemDoc(
        type = "login", name = "Kept login", notes = notes,
        login = LoginData(username = "me", password = storedPw, uris = listOf("https://k.example"), totp = "otpauth://totp/x?secret=$rfcKey"),
    )

    private fun card() = ItemDoc(
        type = "card", name = "Kept card",
        card = CardData(cardholderName = "Ana", number = storedNumber, expMonth = "4", expYear = "2031", securityCode = storedCode),
    )

    private fun note() = ItemDoc(type = "note", name = "Kept note", notes = storedNotes)

    private fun World.draw(content: @Composable () -> Unit): World {
        val drawn = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        opened += drawn
        activity = drawn.get()
        activity.setContent { CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity)) {
            MaterialTheme {
                tones = MaterialTheme.colorScheme
                content()
            }
        } }
        idle()
        return this
    }

    /** The editor of the item, as the vault's section draws it once its Edit was pressed. */
    private fun World.editor(kind: String): World {
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        return draw {
            CompositionLocalProvider(LocalFirstVaultView provides FirstVaultView(open = id, editKind = kind, editItem = id)) {
                VaultItemsSection(m, header = {}, go = {})
            }
        }
    }

    private fun World.codeRow(): World = draw { OneTimeCodeRow(c, id, 30, ask) { _, _ -> } }

    private fun rootOf(v: View): ViewRootForTest? {
        if (v is ViewRootForTest) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) rootOf(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun World.nodes(): List<SemanticsNode> {
        idle()
        val root = assertNotNull(rootOf(activity.window.decorView), "the screen is drawn")
        return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
    }

    private fun World.texts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun World.edited(): List<String> = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.EditableText)?.text }

    private fun World.spoken(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    /** Everything any node carries: its text, its field's text and what a screen reader hears. */
    private fun World.everything(): List<String> = texts() + edited() + spoken()

    private fun World.pressAt(node: SemanticsNode?): Boolean {
        var n = node
        while (n != null) {
            val click = n.config.getOrNull(SemanticsActions.OnClick)
            if (click != null) return (click.action?.invoke() ?: false).also { idle() }
            n = n.parent
        }
        return false
    }

    private fun World.pressNamed(name: String): Boolean =
        pressAt(nodes().firstOrNull { name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })

    private fun World.press(text: String): Boolean =
        pressAt(nodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } })

    /** Types [value] into the field labelled [label] (its label's text, or the words it is read out by), as typing does. */
    private fun World.type(label: String, value: String): Boolean {
        var n: SemanticsNode? = nodes().firstOrNull { n ->
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } || label in n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        }
        while (n != null) {
            val set = n.config.getOrNull(SemanticsActions.SetText)
            if (set != null) return (set.action?.invoke(AnnotatedString(value)) ?: false).also { idle() }
            n = n.parent
        }
        return false
    }

    /** The node that draws [text]. */
    private fun World.drawing(text: String): SemanticsNode =
        assertNotNull(nodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }, "$text is drawn: ${texts()}")

    /** The colour the text [text] is drawn in, as its layout holds it. */
    private fun World.colourOf(text: String): androidx.compose.ui.graphics.Color {
        val laid = ArrayList<TextLayoutResult>()
        assertNotNull(drawing(text).config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action, "$text is laid out").invoke(laid)
        return laid.first().layoutInput.style.color
    }

    private fun World.asking(): AskState.Asking = assertIs<AskState.Asking>(api.snapshot.ask, "the ask is on show")

    /** The yes, typed as the master password: a phone that asks by fingerprint is turned to the password first. */
    private fun World.yes() {
        if (asking().method == AskMethod.BIOMETRIC) ask.useMasterPasswordForAsk()
        ask.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
        idle()
    }

    private fun World.stored(field: SecretField): String? = c.revealSecret(id, field)

    private fun World.noneSays(vararg secrets: String) {
        val all = everything()
        // The scan sees what is drawn: the item's name is in its field.
        assertTrue(all.any { it.startsWith("Kept ") }, "the editor is drawn: $all")
        for (s in secrets) assertTrue(all.none { s in it }, "no node holds $s: $all")
    }

    @Test
    fun aLoginsKeptSecretsDrawEightDotsAreHeardAsUnchangedAndNoneIsRead() {
        val w = world(login()).editor("login")
        w.noneSays(storedPw, storedNotes, rfcKey)
        for (label in listOf(passwordLabel, notesLabel, totpLabel)) {
            assertTrue(keptHeard(label) in w.spoken(), "$label is heard as kept: ${w.spoken()}")
        }
        assertEquals(3, w.edited().count { it == eight }, "three kept fields draw eight dots: ${w.edited()}")
        assertTrue(w.spoken().none { '\u2022' in it }, "no dot is heard")
        assertNull(w.api.snapshot.ask, "opening the editor asks nothing")
    }

    @Test
    fun aCardsKeptNumberAndCodeDrawEightDotsAndNoDigitIsRead() {
        val w = world(card()).editor("card")
        w.noneSays(storedNumber, storedNumber.takeLast(8), storedCode)
        assertTrue(keptHeard(numberLabel) in w.spoken(), "the number is heard as kept: ${w.spoken()}")
        assertTrue(keptHeard(codeLabel) in w.spoken(), "the code is heard as kept: ${w.spoken()}")
        assertEquals(2, w.edited().count { it == eight }, "two kept fields draw eight dots: ${w.edited()}")
    }

    @Test
    fun showAsksFirstAndFillsTheFieldOnlyAfterAYes() {
        val w = world(login()).editor("login")
        assertTrue(w.pressNamed("Show $passwordLabel"), "the kept password's Show is drawn")
        val asked = w.asking()
        assertEquals(SecretUse.SHOW, asked.use)
        assertEquals(w.id, asked.itemId)
        w.noneSays(storedPw)
        w.yes()
        assertNull(w.api.snapshot.ask, "the yes ends the ask")
        assertTrue(storedPw in w.edited(), "the password fills its field after the yes: ${w.edited()}")
        assertFalse(keptHeard(passwordLabel) in w.spoken(), "the field is no longer kept")
        w.noneSays(storedNotes, rfcKey)
    }

    @Test
    fun aCancelledShowFillsNothing() {
        val w = world(login()).editor("login")
        assertTrue(w.pressNamed("Show $notesLabel"), "the kept notes' Show is drawn")
        w.asking()
        w.ask.cancelAsk()
        idle()
        w.noneSays(storedNotes)
        assertTrue(keptHeard(notesLabel) in w.spoken(), "still kept")
    }

    @Test
    fun aSaveThatTouchesNoSecretKeepsEachAsStored() {
        val w = world(login()).editor("login")
        assertTrue(w.type(nameLabel, "Kept login 2"), "the name field is drawn")
        assertTrue(w.press(saveWord), "Save is drawn")
        assertEquals("Kept login 2", w.c.itemDetail(w.id)?.name)
        assertEquals(storedPw, w.stored(SecretField.PASSWORD), "the password as stored")
        assertEquals(storedNotes, w.stored(SecretField.NOTES), "the notes as stored")
        assertEquals("otpauth://totp/x?secret=$rfcKey", w.stored(SecretField.TOTP_SECRET), "the key as stored")
    }

    @Test
    fun aTypedPasswordReplacesItAndTheOthersStayAsStored() {
        val w = world(login()).editor("login")
        assertTrue(w.type(keptHeard(passwordLabel), "pw-n1"), "the kept password takes typing")
        assertFalse(keptHeard(passwordLabel) in w.spoken(), "typing ends the kept state")
        assertTrue(w.press(saveWord))
        assertEquals("pw-n1", w.stored(SecretField.PASSWORD))
        assertEquals(storedNotes, w.stored(SecretField.NOTES))
    }

    @Test
    fun clearingAKeptFieldIsAnEdit() {
        val w = world(login()).editor("login")
        assertTrue(w.type(keptHeard(notesLabel), "x"))
        assertTrue(w.type(notesLabel, ""), "the notes field clears")
        assertTrue(w.press(saveWord))
        assertTrue(w.stored(SecretField.NOTES).isNullOrEmpty(), "the notes are cleared: ${w.stored(SecretField.NOTES)}")
        assertEquals(storedPw, w.stored(SecretField.PASSWORD))
    }

    @Test
    fun aKeptFieldChangedElsewhereIsRefusedWithItsLine() {
        val w = world(login()).editor("login")
        val elsewhere = LoginInput("Kept login", "me", "pw-x1", listOf("https://k.example"), storedNotes, "otpauth://totp/x?secret=$rfcKey", false)
        assertEquals(ActionResult.Ok, runBlocking { w.c.saveLogin(w.id, elsewhere, null) })
        assertTrue(w.type(nameLabel, "Kept login 3"))
        assertTrue(w.press(saveWord))
        val line = ContentCopy.forRefusal("item_changed", 409, ContentCopy.During.SAVE)
        assertTrue(line in w.texts(), "the refusal's line: ${w.texts()}")
        assertEquals("pw-x1", w.stored(SecretField.PASSWORD), "nothing written over the change")
        assertEquals("Kept login", w.c.itemDetail(w.id)?.name)
    }

    @Test
    fun aNotesTitleEditSavesWithItsBodyKept() {
        val w = world(note()).editor("note")
        w.noneSays(storedNotes)
        assertTrue(keptHeard(notesLabel) in w.spoken(), "the body is heard as kept: ${w.spoken()}")
        assertTrue(w.type(nameLabel, "Kept note 2"))
        assertTrue(w.press(saveWord))
        assertEquals("Kept note 2", w.c.itemDetail(w.id)?.name)
        assertEquals(storedNotes, w.stored(SecretField.NOTES), "the body as stored")
    }

    @Test
    fun whereNoFormOpensTheEditorSaysSoInPlaceOfItsFields() {
        val w = world(login(), noForms = true).editor("login")
        assertTrue(couldNotOpen in w.texts(), "the line: ${w.texts()}")
        assertFalse(saveWord in w.texts(), "no Save")
        assertFalse(nameLabel in w.texts(), "no fields")
        assertTrue(w.everything().none { storedPw in it || storedNotes in it }, "no secret")
    }

    @Test
    fun theCouldNotOpenLineIsInTheErrorColourWithCloseUnderIt() {
        val w = world(login(), noForms = true).editor("login")
        assertEquals(assertNotNull(w.tones).error, w.colourOf(couldNotOpen), "the line in the theme's error colour")
        val close = UiText.ph(Placeholder.CLOSE).shown()
        assertTrue(w.drawing(close).boundsInRoot.top >= w.drawing(couldNotOpen).boundsInRoot.bottom, "Close under the line")
    }

    @Test
    fun theCodeRowSaysItsKeyMakesNoCodeOnlyAfterAYes() {
        val w = world(login().copy(login = LoginData(password = storedPw, totp = "otpauth://totp/x?secret="))).codeRow()
        assertNull(w.c.oneTimeCode(w.id), "the stored key makes no code")
        assertFalse(makesNoCode in w.texts(), "nothing said before the ask")
        assertTrue(w.pressNamed(showName))
        w.asking()
        assertFalse(makesNoCode in w.texts(), "nothing said while asking")
        w.yes()
        assertTrue(makesNoCode in w.texts(), "the line after the yes: ${w.texts()}")
        assertFalse(copyWord in w.texts(), "no Copy after the yes: ${w.texts()}")
        assertFalse(w.press(copyWord))
    }

    @Test
    fun aWorkingKeyDrawsNoRepairLineAfterAYes() {
        val w = world(login()).codeRow()
        assertTrue(w.pressNamed(showName))
        w.asking()
        w.yes()
        assertTrue("050 471" in w.texts(), "the code after the yes: ${w.texts()}")
        assertFalse(makesNoCode in w.texts(), "a working key draws no repair line: ${w.texts()}")
    }

    @Test
    fun aCancelledCodeAskSaysNothingOfTheKey() {
        val w = world(login().copy(login = LoginData(password = storedPw, totp = "otpauth://totp/x?secret="))).codeRow()
        assertTrue(w.pressNamed(showName))
        w.asking()
        w.ask.cancelAsk()
        idle()
        assertFalse(makesNoCode in w.texts(), "a cancel is not an answer")
    }
}
