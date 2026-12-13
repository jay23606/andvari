package io.silencelen.andvari.cli

/**
 * What the command-line incoming-vault test needs that the tool does not have yet.
 *
 * BUILDER: [MARK] is the text `vault incoming V` prints on the line that names the vault and its sender, and only there,
 * where this device's record of the sender is not compared. Keep it the constant the command itself prints (the tool's
 * own name for it, referenced here, or its exact words), never a fragment every such line holds. Replace the right-hand
 * side only. Today the tool prints no such text, so it is null and the test that needs it is red by assertion.
 */
internal object IncomingUncomparedCliSeam {
    val MARK: String? = NOT_COMPARED_MARK
}
