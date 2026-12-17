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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.silencelen.andvari.R
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame

/**
 * The rig of the tests that vault health's offer of a new password saves it first, and that the item editor reports its
 * unsaved work. No placeholder here: the names the change supplies are in [EditorGenerateSeam].
 */
internal object EditorGenerateRig {
    /** The login's password before the offer. */
    const val OLD_PW = "old-pw-fake"

    /** The login's notes: a field the offer's save must keep. */
    const val NOTES = "door code 4417"

    /** The login's two web addresses: the second is one the editor does not show, and the save must keep it too. */
    val URIS = listOf("https://bank.example", "https://login.bank.example")

    /**
     * A vault holding one login, "Bank" (user name "ana", [OLD_PW], [NOTES], the two [URIS], marked a favourite),
     * over the fake content. [offerOpen]: vault health is open, the person answered that the site refused the login's
     * password, and the offer of a new password for it stands, as on the screen at the moment of the press.
     */
    class Bed(offerOpen: Boolean) {
        val fake = FakeVaultContent()
        val bank: String = fake.seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(type = "login", name = "Bank", notes = NOTES, favorite = true, login = LoginData(username = "ana", password = OLD_PW, uris = URIS)),
        )

        init {
            if (offerOpen) {
                fake.openHealth()
                fake.startCheckRun(false)
                assertEquals(bank, fake.state.health?.run?.itemId, "bed: the check run starts on the login")
                val r = runBlocking { fake.recordCheck(bank, "bad") }
                assertFalse(r is ActionResult.Failed, "bed: the answer that the site refused the password is recorded: $r")
                assertEquals(bank, fake.state.health?.offerBad?.itemId, "bed: vault health offers a new password for the login")
            }
        }
    }

    /** One save of a login the screen asked the content for: what it asked, its answer, and the content's notice kind right after. */
    class LoginSave(val itemId: String?, val input: LoginInput, val vaultId: String?) {
        var result: ActionResult? = null
        var noticeKind: ContentNoticeKind? = null
    }

    /**
     * [inner] as the screen sees it, watched: every password generated through it is kept in [generated], every login
     * save in [saves]; and [events] takes, in order, "generated", "save asked" and "save answered" (the tests add their
     * own entries to the same list). Everything else goes to [inner] unchanged.
     */
    class Watched(private val inner: VaultContent, val events: MutableList<String>) : VaultContent by inner {
        val generated = ArrayList<String>()
        val saves = ArrayList<LoginSave>()

        override fun generatePassword(settings: GeneratorSettings): String =
            inner.generatePassword(settings).also {
                generated += it
                events += "generated"
            }

        override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
            val s = LoginSave(itemId, input, vaultId)
            saves += s
            events += "save asked"
            val r = inner.saveLogin(itemId, input, vaultId)
            s.result = r
            s.noticeKind = inner.state.noticeKind
            events += "save answered"
            return r
        }
    }

    /** A list for the editor's reports that also puts each one, in order, among [events] ("reported true", "reported false"). */
    fun reportsInto(events: MutableList<String>): MutableList<Boolean> = object : ArrayList<Boolean>() {
        override fun add(element: Boolean): Boolean {
            events += "reported $element"
            return super.add(element)
        }
    }

    /** The fake app interface with [own] as its open vault's content. */
    class WithContent(private val inner: FakeAppApi, private val own: VaultContent) : AppApi by inner, AskAgainApi by inner {
        override val content: VaultContent? get() = inner.content?.let { own }
    }

    /** The phone's model over the open vault, its content [own]. */
    fun model(own: VaultContent): TrustModel {
        val api = WithContent(FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS), own)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
        assertSame(own, (m.content.value as? GuardedContent)?.inner, "rig: the screens work on the watched content")
        return m
    }

    /**
     * The words the Material library looks up are not compiled into this module's unit tests: an empty text here. Nor is
     * the drawn name of the vault's top bar: a blank picture of one pixel stands in for it, so the open vault can be drawn.
     */
    class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()

            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                if (id != R.drawable.andvari_wordmark) return super.getValue(id, outValue, resolveRefs)
                outValue.type = TypedValue.TYPE_STRING
                outValue.string = "res/drawable/andvari_wordmark.png"
            }

            override fun getDrawable(id: Int, theme: Resources.Theme?): Drawable =
                if (id == R.drawable.andvari_wordmark) BitmapDrawable(this, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) else super.getDrawable(id, theme)
        }

        override fun getResources(): Resources = words
    }

    /**
     * The vault's items section over [m], drawn in a phone's activity (Robolectric) and opened on [first] (null: as the
     * vault opens). Read as a screen reader reads it, and pressed and typed into as a person does: through each node's
     * own click and text actions. Every press and every typing runs the main thread's frames after it.
     */
    class OnScreen(m: TrustModel, first: FirstVaultView?) {
        private val activity: ComponentActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

        init {
            activity.setContent {
                CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity), LocalFirstVaultView provides first) {
                    AndvariTheme { Surface(Modifier.fillMaxSize()) { VaultItemsSection(m, header = {}) {} } }
                }
            }
            settle()
        }

        /** Runs the main thread's frames for about two seconds. */
        fun settle() = repeat(120) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

        private fun roots(v: View): List<RootForTest> = buildList {
            if (v is RootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }

        private fun nodes(): List<SemanticsNode> =
            roots(activity.window.decorView).flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }

        private fun textOf(n: SemanticsNode): String? =
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.replace(ZWSP, "").trim().takeIf { it.isNotEmpty() }

        /** The texts drawn now (each trimmed), in the tree's order. */
        fun lines(): List<String> = nodes().mapNotNull(::textOf)

        private fun node(text: String): SemanticsNode? = nodes().firstOrNull { textOf(it) == text.trim() }

        /** Presses what draws [text] (its nearest node that takes a click); false when nothing does. */
        fun press(text: String): Boolean {
            var n: SemanticsNode? = node(text) ?: return false
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { settle() }
                n = n.parent
            }
            return false
        }

        /** Types [value] into the field labelled [label], through the field's own text action; false when none is labelled so. */
        fun type(label: String, value: String): Boolean {
            var n: SemanticsNode? = node(label) ?: return false
            while (n != null) {
                val set = n.config.getOrNull(SemanticsActions.SetText)
                if (set != null) return (set.action?.invoke(AnnotatedString(value)) ?: false).also { settle() }
                n = n.parent
            }
            return false
        }
    }

    private val ZWSP: String = Char(0x200B).toString()
}
