package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
 * A login's editor, drawn over the fake as the vault's section draws it and pressed at its real controls: a form is
 * never held across a lock, and an Ok save closes it. A Show asked in the editor and cut by a lock fills nothing, and
 * no editor stands after the next unlock; a password shown in the editor after a yes is gone with the lock, and the
 * next Edit opens its form again, the password kept; an Ok save closes the editor, and the next Edit opens a new form
 * with what was saved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class EditorFormHeldDrawnTest {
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

    /** The content with each opening of a login's form counted. */
    private class CountedForms(private val inner: VaultContent, private val opened: MutableList<String>) : VaultContent by inner {
        override fun keptLoginForm(itemId: String): LoginInput? = inner.keptLoginForm(itemId).also { opened += itemId }
    }

    /** The fake app interface with [CountedForms] for its content, one per content it opens. */
    private class CountedFormsApi(private val inner: FakeAppApi) : AppApi by inner, AskAgainApi by inner {
        val opened = ArrayList<String>()
        private var from: VaultContent? = null
        private var made: VaultContent? = null
        override val content: VaultContent?
            get() = inner.content?.let { now ->
                if (now !== from) {
                    from = now
                    made = CountedForms(now, opened)
                }
                made
            }
    }

    private val storedPw = "pw-held-1"
    private val itemName = "Held login"
    private val passwordLabel = UiText.ph(Placeholder.ITEM_PASSWORD).shown()
    private val nameLabel = UiText.ph(Placeholder.ITEM_NAME).shown()
    private val saveWord = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val editWord = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()

    /** What a kept field draws: eight dots, the same for every value. */
    private val eight = Char(0x2022).toString().repeat(8)

    private class World(val fake: FakeAppApi, val api: CountedFormsApi, val m: TrustModel, val id: String) {
        lateinit var activity: ComponentActivity
    }

    /** Every window this test drew. */
    private val opened = mutableListOf<ActivityController<ComponentActivity>>()

    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** The vault open over the fake with the login in it, its detail drawn as the vault's section draws it. */
    private fun world(): World {
        val fake = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(fake.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val id = c.seedLogin(vault, itemName, "me", storedPw, "https://held.example")
        val api = CountedFormsApi(fake)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        val w = World(fake, api, m, id)
        val drawn = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        opened += drawn
        w.activity = drawn.get()
        w.activity.setContent {
            CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(w.activity)) {
                MaterialTheme {
                    CompositionLocalProvider(LocalFirstVaultView provides FirstVaultView(open = id)) {
                        VaultItemsSection(m, header = {}, go = {})
                    }
                }
            }
        }
        idle()
        return w
    }

    private fun rootOf(v: View): ViewRootForTest? {
        if (v is ViewRootForTest) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) rootOf(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun World.nodes(): List<SemanticsNode> {
        idle()
        val root = assertNotNull(rootOf(activity.window.decorView), "the page is drawn")
        return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
    }

    private fun World.texts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun World.edited(): List<String> = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.EditableText)?.text }

    private fun World.spoken(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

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

    private fun World.press(text: String): Boolean =
        pressAt(nodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } })

    private fun World.pressNamed(name: String): Boolean =
        pressAt(nodes().firstOrNull { name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })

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

    /** The editor is on show: its name field holds the login's name. */
    private fun World.editorOpen(): Boolean = edited().any { it.startsWith(itemName) }

    private fun World.edit() {
        assertTrue(press(editWord), "the detail's Edit is drawn: ${texts()}")
        assertTrue(editorOpen(), "the editor is drawn: ${edited()}")
    }

    private fun World.asking(): AskState.Asking = assertIs<AskState.Asking>(fake.snapshot.ask, "the ask is on show")

    /** The yes, typed as the master password: a phone that asks by fingerprint is turned to the password first. */
    private fun World.yes() {
        if (asking().method == AskMethod.BIOMETRIC) fake.useMasterPasswordForAsk()
        fake.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
        idle()
    }

    private fun World.lockNow() {
        fake.lock()
        m.onSnapshot(api.snapshot)
        idle()
        assertEquals(AppPhase.LOCKED, fake.snapshot.phase)
    }

    private fun World.unlockNow() {
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        idle()
        assertEquals(AppPhase.UNLOCKED, fake.snapshot.phase)
    }

    private fun World.noneSays(secret: String) {
        val all = everything()
        assertTrue(all.none { secret in it }, "no node holds $secret: $all")
    }

    @Test
    fun aShowAskedInTheEditorAndCutByALockFillsNothingAndNoEditorStandsAfterTheUnlock() {
        val w = world()
        w.edit()
        assertTrue(w.pressNamed("Show $passwordLabel"), "the kept password's Show is drawn: ${w.spoken()}")
        assertEquals(SecretUse.SHOW, w.asking().use)
        w.lockNow()
        assertNull(w.fake.snapshot.ask, "the lock ends the ask")
        w.noneSays(storedPw)
        w.unlockNow()
        assertNull(w.fake.snapshot.ask, "no ask stands after the unlock")
        assertFalse(w.editorOpen(), "no editor stands after the unlock: ${w.edited()}")
        w.noneSays(storedPw)
    }

    @Test
    fun aPasswordShownInTheEditorIsNotHeldAcrossALock() {
        val w = world()
        w.edit()
        assertTrue(w.pressNamed("Show $passwordLabel"), "the kept password's Show is drawn: ${w.spoken()}")
        w.yes()
        assertTrue(storedPw in w.edited(), "the password fills its field after the yes: ${w.edited()}")
        w.lockNow()
        w.noneSays(storedPw)
        w.unlockNow()
        assertFalse(w.editorOpen(), "no editor stands after the unlock: ${w.edited()}")
        val formsBefore = w.api.opened.size
        w.edit()
        assertTrue(w.api.opened.size > formsBefore, "the next Edit opens the form again: ${w.api.opened}")
        assertTrue(eight in w.edited(), "the password is kept again: ${w.edited()}")
        w.noneSays(storedPw)
        assertNull(w.fake.snapshot.ask, "opening the editor asks nothing")
    }

    @Test
    fun anOkSaveClosesTheFormAndTheNextEditOpensANewOne() {
        val w = world()
        w.edit()
        assertTrue(w.type(nameLabel, "$itemName 2"), "the name field is drawn")
        assertTrue(w.press(saveWord), "Save is drawn")
        assertEquals("$itemName 2", assertNotNull(w.api.content).itemDetail(w.id)?.name, "the save is Ok")
        assertFalse(w.editorOpen(), "the Ok save closes the editor: ${w.edited()}")
        val formsBefore = w.api.opened.size
        w.edit()
        assertTrue(w.api.opened.size > formsBefore, "the next Edit opens a new form: ${w.api.opened}")
        assertTrue("$itemName 2" in w.edited(), "the new form holds the saved name: ${w.edited()}")
        assertTrue(eight in w.edited(), "the password is kept in the new form: ${w.edited()}")
        w.noneSays(storedPw)
    }
}
