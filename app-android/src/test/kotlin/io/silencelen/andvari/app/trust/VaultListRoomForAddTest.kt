package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.content.FakeVaultContent
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The vault list leaves room under its last row for the floating Add button: 88 dp at its bottom (the button's 56 dp
 * with 16 dp above and below it), so once the list is scrolled to its end the last row's lines are not covered. Its
 * other sides keep 16 dp. Measured on the drawn list: the list's own layout says the room above its first row and under
 * its last, and a full-width row in the list's first item says the room at a row's start and end.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class VaultListRoomForAddTest {
    /**
     * This module's unit tests carry no compiled resources, so the words the Material library looks up for the text
     * field's semantics are not found under Robolectric: here such a lookup answers an empty text.
     */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()
        }

        override fun getResources(): Resources = words
    }

    /** The drawn list: its state, the width it was given, and where a full-width row in its first item starts and ends. */
    private class Shown(val list: LazyListState, val width: Int, val rowStart: Int, val rowWidth: Int, val density: Float) {
        fun px(dp: Int): Int = (dp * density).roundToInt()
    }

    /** The vault list over [items] logins, in [ROOM] dp of height, with one full-width row above its search field. */
    private fun shown(items: Int = 30): Shown {
        val c = FakeVaultContent()
        repeat(items) { c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank ${it + 1}", "u${it + 1}", "pw", "https://b${it + 1}.example") }
        val list = LazyListState()
        var width = -1
        var rowStart = -1
        var rowWidth = -1
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            val state by c.states.collectAsState()
            CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity)) {
                MaterialTheme {
                    Box(Modifier.fillMaxWidth().height(ROOM.dp).onGloballyPositioned { width = it.size.width }) {
                        VaultList(
                            c, state, ListControls(), {},
                            header = {
                                Box(
                                    Modifier.fillMaxWidth().height(1.dp).onGloballyPositioned {
                                        rowStart = it.positionInRoot().x.roundToInt()
                                        rowWidth = it.size.width
                                    },
                                )
                            },
                            footer = {},
                            listState = list,
                            onOpen = {},
                        )
                    }
                }
            }
        }
        settle()
        assertTrue(width > 0 && rowWidth > 0, "the list and its first row were laid out")
        return Shown(list, width, rowStart, rowWidth, activity.resources.displayMetrics.density)
    }

    /** Runs the main thread's frames for about two seconds: long enough for the list to be laid out. */
    private fun settle() = repeat(120) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    @Test
    fun underItsLastRowTheListLeavesRoomForTheAddButton() {
        val s = shown()
        assertEquals(
            s.px(88), s.list.layoutInfo.afterContentPadding,
            "the room under the last row: the Add button's 56 dp with 16 dp above and below it",
        )
    }

    @Test
    fun theListsOtherSidesKeepSixteen() {
        val s = shown()
        assertEquals(s.px(16), s.list.layoutInfo.beforeContentPadding, "the room above the first row")
        assertEquals(s.px(16), s.rowStart, "the room at a row's start")
        assertEquals(s.px(16), s.width - s.rowStart - s.rowWidth, "the room at a row's end")
    }

    private companion object {
        /** About what a phone leaves for the list, in dp. */
        const val ROOM = 320
    }
}
