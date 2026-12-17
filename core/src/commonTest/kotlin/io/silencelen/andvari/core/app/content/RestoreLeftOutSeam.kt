package io.silencelen.andvari.core.app.content

/** The one place the restore tests read how many files a restore left out, and of which kind of restore. */
internal object RestoreLeftOutSeam {
    /** How many files the last restore left out; 0 when none. */
    fun count(s: ContentState): Int = s.restoreFilesLeftOut

    /** "trash" or "version" with a count above 0; null otherwise. */
    fun kind(s: ContentState): String? = when (s.restoreFilesLeftOutKind) {
        RestoreKind.TRASH -> "trash"
        RestoreKind.VERSION -> "version"
        null -> null
    }
}
