package io.silencelen.andvari.core.iphone

/**
 * THE SEAM OF THE SOURCE GUARDS of this set ([IphoneAutofillSitesGuardTest]): the names the guards look for in the
 * iPhone's AutoFill extension and in the shared code's iPhone entry. The only guard file that whoever makes the change
 * may edit, and only to align a name with the code the change adds. No rule of the guard, no sample text and no
 * expected count changes without a written review.
 *
 * Entries marked PLACEHOLDER name something today's code does not have, so the guards that look for it are red today.
 */
internal object IphoneAutofillSitesSwiftSeam {
    /** The extension's view controller, from the repository's root. */
    const val CONTROLLER = "app-ios/AndvariAutoFill/CredentialProviderViewController.swift"

    /** The app's writer of the system's suggestion store, from the repository's root. */
    const val IDENTITY_STORE = "app-ios/Andvari/Support/CredentialIdentities.swift"

    /** The shared code's entry the extension calls, from the repository's root. */
    const val IOS_ENTRY = "core/src/iosMain/kotlin/io/silencelen/andvari/core/ios/IosExtensionFill.kt"

    /**
     * PLACEHOLDER. MEANING: the name of the ONE Swift function of the controller that reads the system's service
     * identifiers: it reads each one's `.type` (naming `.app`) with its `.identifier`, and turns them into the shared
     * code's typed sites. No other code of the controller reads an `.identifier`.
     */
    const val SITES_FUNCTION = "fillSites"

    /**
     * MEANING: the headers (regular expressions over `func ...` up to its body) of every function that takes a request's
     * service identifiers: each one's body calls [SITES_FUNCTION]. Today's names; changed only if a function is renamed.
     */
    val REQUEST_HEADERS: List<String> = listOf(
        """func\s+prepareCredentialList\s*\(""",
        """func\s+prepareOneTimeCodeCredentialList\s*\(""",
        """func\s+prepareInterfaceToProvideCredential\s*\(""",
        """func\s+queueOrWhy\s*\(""",
    )

    /**
     * MEANING: the functions of [IOS_ENTRY] the extension calls to match or to save. None of them takes a site as a
     * bare string. Today's names; changed only if a function is renamed, never to leave one out.
     */
    val IOS_SITE_FUNCTIONS: List<String> = listOf("logins", "matches", "queueSave", "queueSaveOrWhy")

    /** MEANING: the header of the list's row tap (every section and every search result comes through it). */
    const val ROW_TAP_HEADER = """func\s+tableView\s*\([^{]*didSelectRowAt"""

    /** PLACEHOLDER. MEANING: the call by which the row tap asks the shared code what a pick leads to. */
    const val PICK_CALL = "vault.pick("

    /** PLACEHOLDER. MEANING: the gated release call(s) of the shared code: each carries [CONFIRM_LABEL]. */
    val RELEASE_CALLS: List<String> = listOf("vault.release(")

    /** MEANING: today's release calls; any that is still called carries [CONFIRM_LABEL] too. */
    val UNGATED_RELEASE_CALLS: List<String> = listOf("vault.credential(", "vault.oneTimeCode(")

    /** PLACEHOLDER. MEANING: the argument label of a release call that says whether the person said yes. */
    const val CONFIRM_LABEL = "confirmed"

    /** PLACEHOLDER. MEANING: the function that shows the confirm (its two controls, the one that does not fill a cancel). */
    const val CONFIRM_PRESENTER = "askBeforeOtherSite"

    /** PLACEHOLDER. MEANING: the function the confirm's yes runs: the only place a release says yes. */
    const val CONFIRM_ACCEPT = "releaseAfterYes"

    /** MEANING: the controller's variable that holds the request's sites, which the list marks "For this site" by. */
    const val LIST_SITES_VAR = "hosts"

    /** PLACEHOLDER. MEANING: the shared code's check of a chosen suggestion (see the core seam's quickTypeFillable). */
    const val QUICKTYPE_CALL = "vault.quickTypeFillable("
}
