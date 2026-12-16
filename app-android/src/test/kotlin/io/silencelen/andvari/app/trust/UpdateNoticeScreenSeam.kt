package io.silencelen.andvari.app.trust

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import io.silencelen.andvari.app.update.AndroidUpdateState
import io.silencelen.andvari.app.update.AndroidUpdates
import io.silencelen.andvari.core.app.AppSnapshot

/**
 * THE SEAM of the new-version notice's screen tests: the only test file of this set whoever builds the screen may edit,
 * and only to align a name with the code the screen adds. Each entry says what it MEANS. An entry marked PLACEHOLDER
 * stands in for something today's code does not have: it compiles against today's code and does not do what it means,
 * so the tests that need it fail at their assertions. The screen's change replaces such a body with one call into the
 * product's own code of that meaning. A body holds no rule of its own; it may map the tests' types to the product's,
 * one to one.
 */
internal object UpdateNoticeScreenSeam {
    /** The notice's lines and Settings' update lines, by meaning. */
    enum class Line {
        /** The notice's sentence: {0} the offered version, {1} the address the press opens. */
        SENTENCE,

        /** The press that opens the download page in the browser. */
        OPEN_PAGE,

        /** The press that sets this one version aside. */
        SKIP,

        /** What a screen reader says for [SKIP]: {0} the offered version. */
        SKIP_SPOKEN,

        /** The quiet line under the presses when no browser took the address. */
        NO_BROWSER,

        /** Settings' quiet line when no list of updates verified. */
        NOT_VERIFIED,

        /** Settings' quiet line when no source answered. */
        COULD_NOT_CHECK,

        /** Settings' quiet line when the verified list is old. */
        LIST_OLD,
    }

    /** The app's key of each line, one to one. */
    private fun key(line: Line): Placeholder = when (line) {
        Line.SENTENCE -> Placeholder.UPDATE_AVAILABLE_FROM
        Line.OPEN_PAGE -> Placeholder.UPDATE_OPEN_DOWNLOAD_PAGE
        Line.SKIP -> Placeholder.UPDATE_SKIP_VERSION
        Line.SKIP_SPOKEN -> Placeholder.UPDATE_SKIP_VERSION_SPOKEN
        Line.NO_BROWSER -> Placeholder.UPDATE_NO_BROWSER
        Line.NOT_VERIFIED -> Placeholder.UPDATE_LIST_NOT_VERIFIED
        Line.COULD_NOT_CHECK -> Placeholder.UPDATE_COULD_NOT_CHECK
        Line.LIST_OLD -> Placeholder.UPDATE_LIST_OLD
    }

    /** [line]'s approved words as the app keeps them, its slots unfilled. */
    fun words(line: Line): String? = key(line).words

    /** [line] with [args] in its slots, exactly as the screen draws it. */
    fun said(line: Line, vararg args: String): String = UiText.ph(key(line), *args).shown()

    /**
     * The offer the vault's notice shows for [state]: [setAside] is the version the person set aside (null: none), and
     * [required] says that "this server needs a newer andvari" stands. Null when the notice shows nothing.
     */
    fun noticeShown(state: AndroidUpdateState, setAside: String?, required: Boolean): AndroidUpdateState.Available? =
        updateNoticeShown(state, setAside, required)

    /** Settings' one update line for [state], exactly as drawn; null when Settings says nothing of updates. */
    fun settingsLine(state: AndroidUpdateState): String? = updateSettingsLine(state)?.shown()

    /**
     * Whether "this server needs a newer andvari" stands for [s] as the screen reads it: core's update-required for the
     * server on show, or the store build's card that says so.
     */
    fun required(m: TrustModel, s: AppSnapshot): Boolean = updateRequiredHere(m, s)

    /** The set-aside the app keeps in its plain preferences over [context], mapped one to one. */
    fun keptSetAside(context: Context): SetAside = PrefsUpdateSetAside(context).let { kept ->
        object : SetAside {
            override val version: String? get() = kept.version

            override fun setAside(version: String) = kept.setAside(version)
        }
    }

    /**
     * [content] with [updates], [setAside] and [m] provided where the app's screens read the notice from, as the app's
     * activity provides them ([setAside] mapped one to one).
     */
    @Composable
    fun Provide(updates: AndroidUpdates, setAside: SetAside, m: TrustModel, content: @Composable () -> Unit) {
        val held = setAside
        val parts = remember(updates, held, m) {
            UpdateNoticeParts(
                updates,
                object : UpdateSetAside {
                    override val version: String? get() = held.version

                    override fun setAside(version: String) = held.setAside(version)
                },
                m,
            )
        }
        CompositionLocalProvider(LocalUpdateNotice provides parts, content = content)
    }

    /** The screen's own source file, under the app's trust folder. */
    const val SCREEN_FILE: String = "UpdateAvailableNotice.kt"
}
