package io.silencelen.andvari.core.client.state

/**
 * Recovery values this build cannot read, each the whole `recovery` value as raw compact JSON, ASCII only. A newer
 * build's posture, a record missing a field or carrying a malformed one, a value that is not an object at all.
 */
internal object O1UnreadableRecoveryShapes {
    const val U = "11111111-1111-4111-8111-111111111111"
    val HEX = "ab".repeat(32)

    /** Every shape: name to raw value. */
    val ALL: List<Pair<String, String>> = listOf(
        "a posture of a newer build" to "{\"posture\":\"org\",\"fp\":\"$HEX\",\"at\":5}",
        "operator without fp" to "{\"posture\":\"operator\",\"at\":5}",
        "operator with an fp of 63 hex" to "{\"posture\":\"operator\",\"fp\":\"${"a".repeat(63)}\",\"at\":5}",
        "operator with an fp that is not hex" to "{\"posture\":\"operator\",\"fp\":\"xyz\",\"at\":5}",
        "private without at" to "{\"posture\":\"private\",\"fp\":\"none\"}",
        "private with at as text" to "{\"posture\":\"private\",\"fp\":\"none\",\"at\":\"5\"}",
        "a text" to "\"org\"",
        "an array" to "[1,2]",
        "a number" to "7",
        "a newer posture with extra fields" to "{\"posture\":\"org\",\"fp\":\"none\",\"at\":5,\"org\":{\"id\":\"x\",\"n\":1.50},\"note\":true}",
    )

    /** The object shapes that carry an int `at`, with that `at`. */
    fun withAt(at: Long): List<Pair<String, String>> = listOf(
        "a posture of a newer build" to "{\"posture\":\"org\",\"fp\":\"$HEX\",\"at\":$at}",
        "operator without fp" to "{\"posture\":\"operator\",\"at\":$at}",
        "operator with an fp that is not hex" to "{\"posture\":\"operator\",\"fp\":\"xyz\",\"at\":$at}",
        "a newer posture with extra fields" to "{\"posture\":\"org\",\"fp\":\"none\",\"at\":$at,\"org\":{\"id\":\"x\",\"n\":1.50},\"note\":true}",
    )

    const val EMPTY_MAPS = "\"contacts\":{},\"contactTombstones\":{},\"vaults\":{},\"accepted\":{}"

    /**
     * A v2 document of [U] as text: the four maps of [maps] (all four, as the writer always writes them), then the
     * recovery value [raw] as given (none when null), then [tail] (further top-level keys, each starting with a comma).
     */
    fun text(raw: String?, seq: Long = 1, maps: String = EMPTY_MAPS, tail: String = ""): String =
        "{\"v\":2,\"userId\":\"$U\",\"seq\":$seq,$maps" + (raw?.let { ",\"recovery\":$it" } ?: "") + tail + "}"

    /** How many times a `"recovery":` key appears in [text]. No shape above holds that substring inside itself. */
    fun recoveryKeys(text: String): Int = Regex("\"recovery\":").findAll(text).count()

    /** The sealed length of a document whose compact text is [text] (ASCII), as `AccountMerge.sealedChars` counts it. */
    fun sealedCharsOf(text: String): Int = ((text.length + AccountMerge.ENVELOPE_OVERHEAD) * 4 + 2) / 3
}
