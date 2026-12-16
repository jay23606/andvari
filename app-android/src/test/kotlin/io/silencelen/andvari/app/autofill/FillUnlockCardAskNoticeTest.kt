package io.silencelen.andvari.app.autofill

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.trust.BuildConstants
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.app.trust.askNoticeLine
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The fill's unlock card says why the vault locked when the ask locked it after its fifth wrong answer, in the same
 * words as the lock screen, and says nothing of it otherwise.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class FillUnlockCardAskNoticeTest {
    /** The module's unit tests carry no compiled resources: a lookup the text field makes answers an empty text here. */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()
        }

        override fun getResources(): Resources = words
    }

    private fun rootOf(v: View): ViewRootForTest? {
        if (v is ViewRootForTest) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) rootOf(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun drawnTexts(askNotice: String?): List<String> = drawn {
        UnlockCard(
            email = "ana@example.com", busy = false, error = null, offerBiometricHint = false, notice = null,
            onUnlock = {}, onCancel = {}, askNotice = askNotice,
        )
    }

    private fun drawn(card: @Composable () -> Unit): List<String> =
        drawnNodes(card).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun drawnNodes(card: @Composable () -> Unit): List<SemanticsNode> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity)) {
                MaterialTheme { card() }
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
        val root = assertNotNull(rootOf(activity.window.decorView), "the card is drawn")
        return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
    }

    /** The top of the drawn line that reads [text], in the window. */
    private fun List<SemanticsNode>.topOf(text: String): Float =
        assertNotNull(firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }, "the line is drawn")
            .boundsInRoot.top

    /** Where the notice stands: above the field and what is said under it, and under the session's own notice when both apply. */
    @Test
    fun theLineStandsUnderTheSessionNoticeAndAboveTheFieldAndWhatIsSaid() {
        val line = assertNotNull(askNoticeLine(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)).shown()
        val session = "n-1"
        val said = "e-1"
        val nodes = drawnNodes {
            UnlockCard(
                email = "ana@example.com", busy = false, error = said, offerBiometricHint = false, notice = session,
                onUnlock = {}, onCancel = {}, askNotice = line,
            )
        }
        val field = assertNotNull(nodes.firstOrNull { it.config.getOrNull(SemanticsProperties.EditableText) != null }, "the field is drawn")
        assertTrue(nodes.topOf(session) < nodes.topOf(line), "the session's notice comes first")
        assertTrue(nodes.topOf(line) < field.boundsInRoot.top, "the line stands above the field")
        assertTrue(nodes.topOf(line) < nodes.topOf(said), "the line stands above what is said under the field")
    }

    @Test
    fun theLineShowsWhenTheNoticeIsSetAndIsAbsentWhenItIsNot() {
        val line = assertNotNull(askNoticeLine(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)).shown()
        assertTrue(line in drawnTexts(line), "the card says why the vault locked")
        val plain = drawnTexts(askNoticeLine(null)?.shown())
        assertTrue("Unlock andvari" in plain, "the card is drawn")
        assertFalse(line in plain, "an ordinary lock says nothing of it")
    }

    /** The card as the activity draws it, from the app interface's notice: set after the fifth wrong answer, absent after a plain lock. */
    @Test
    fun theActivitysCardTakesTheNoticeFromTheAppInterface() {
        val asked = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val m = TrustModel(asked, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(asked.snapshot)
        asked.useSecret("item-1", SecretUse.SHOW) {}
        repeat(5) {
            m.answerAsk("pw-bad".toCharArray())
            m.onSnapshot(asked.snapshot)
        }
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, asked.snapshot.askNotice)
        val line = assertNotNull(askNoticeLine(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)).shown()
        val lockedAfterAsk = assertNotNull(asked.snapshot.locked)
        assertTrue(line in drawn { FillUnlockCard(asked, lockedAfterAsk, false, null, {}, {}) }, "the activity's card says why the vault locked")

        val plain = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        plain.lock()
        assertNull(plain.snapshot.askNotice)
        val ordinary = drawn { FillUnlockCard(plain, assertNotNull(plain.snapshot.locked), false, null, {}, {}) }
        assertTrue("Unlock andvari" in ordinary, "the card is drawn")
        assertFalse(line in ordinary, "an ordinary lock says nothing of it")

        val activity = File("src/main/kotlin/io/silencelen/andvari/app/autofill/AutofillUnlockActivity.kt").readText()
            .substringAfter("private fun begin(").substringBefore("\n    }\n")
        assertTrue("FillUnlockCard(\n                    api = model.api," in activity, "the activity draws this card from its app interface")
    }
}
