package io.silencelen.andvari.core.iphone

/**
 * The one place the segmented-choice tests read a pick's segmented choice: the id of the segmented choice [p] is one
 * segment of, or none where it is drawn as a row of its own.
 */
internal fun segmentsOf(p: IphoneRow.Pick): String? = p.segments
