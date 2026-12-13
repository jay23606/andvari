package io.silencelen.andvari.core.ios

/**
 * Which Keychain access group the iPhone app may take as its own for the session-grade store ([KeychainOwnGroup]
 * learns it at run time). The rule alone, with no Keychain call, so it is tested on every platform.
 *
 * The app's own group is `<team prefix>.com.andvaripass.app`. It is never written in here: only what it must not be is.
 * Refused: no group, an empty one, the App Group both extensions share, any other group an extension holds (every App
 * Group named in the extensions' entitlements files, in either configuration, and each extension's own
 * `<team prefix>.<extension id>` group), and any App Group at all (Apple names every one `group....`).
 */
internal object KeychainOwnGroupRule {
    /** Why a group was refused. These names are logged; the group itself never is. */
    enum class Refusal { NO_ANSWER, NO_GROUP, EMPTY, SHARED_GROUP, EXTENSION_GROUP }

    /** Every App Group an extension holds, in either configuration (a JVM test reads them from the entitlements files). */
    val EXTENSION_APP_GROUPS: Set<String> = setOf(IosHostChoices.APP_GROUP, "group.com.silencelen.andvari")

    /** The extensions' app ids (a JVM test reads them from the project file). An extension's own group ends in one. */
    val EXTENSION_APP_IDS: Set<String> = setOf("com.andvaripass.app.safari", "com.andvaripass.app.autofill")

    /** Null when [group] may be the app's own; else why not. */
    fun refusal(group: String?): Refusal? = when {
        group == null -> Refusal.NO_GROUP
        group.isBlank() -> Refusal.EMPTY
        group == IosHostChoices.APP_GROUP -> Refusal.SHARED_GROUP
        group in EXTENSION_APP_GROUPS -> Refusal.EXTENSION_GROUP
        EXTENSION_APP_IDS.any { group == it || group.endsWith(".$it") } -> Refusal.EXTENSION_GROUP
        group.startsWith("group.") -> Refusal.SHARED_GROUP
        else -> null
    }
}
