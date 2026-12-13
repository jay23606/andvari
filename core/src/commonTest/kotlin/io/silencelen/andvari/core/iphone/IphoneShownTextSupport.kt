package io.silencelen.andvari.core.iphone

/**
 * An object's default text: a qualified class name's last part, "@", then the object's random number in 1 to 8
 * lowercase hex digits. Only that number is matched, so an e-mail address or any other "@" in a text is left alone.
 */
private val RANDOM_NUMBER = Regex("""(\.[A-Z][A-Za-z0-9_$]*)@[0-9a-f]{1,8}(?![0-9A-Za-z])""")

/**
 * [value]'s text as a check for held values reads it. A value with no text of its own shows its class name and a
 * random number that changes every run; that number may hold any digits, so a check for a digit-only value would
 * trip at random. The number is dropped; everything else of the text stays as it was.
 */
internal fun shownText(value: Any?): String = value.toString().replace(RANDOM_NUMBER, "\$1@")

/** The text of every flow the iPhone's screens watch on [model], each read by [shownText]. */
internal fun watchedTexts(model: IphoneTrustModel): List<String> = watchedOf(model).map { shownText(it.second.value) }
