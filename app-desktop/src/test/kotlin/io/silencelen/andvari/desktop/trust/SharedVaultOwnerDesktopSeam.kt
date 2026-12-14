package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ExportVaultView
import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding

/**
 * What the desktop test of a shared vault's owner, drawn beside every vault the person chooses from, needs that the code
 * does not have yet. Each entry compiles today and makes the test fail by assertion.
 *
 * BUILDER: replace the right-hand sides only, by a single call or value, and keep what each comment says the entry
 * MEANS. An entry reads what it is handed and nothing else; it never cleans, looks up or repairs a name, and it never
 * copies product code.
 */
internal object SharedVaultOwnerDesktopSeam {
    /**
     * Puts into [fake] a shared vault [vaultId] named [name] this account can write, whose owner, as the fake hands it with
     * every vault choice, is [owner] (see [DesktopSeedOwner]). PLACEHOLDER: the fake's own call, which takes no owner.
     */
    fun seedShared(fake: FakeVaultContent, vaultId: String, name: String, owner: DesktopSeedOwner) =
        fake.addSharedVault(vaultId, name, if (owner is DesktopSeedOwner.Me) VaultAccess.ROLE_OWNER else VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED, when (owner) { is DesktopSeedOwner.Contact -> FakeVaultContent.Owner.Contact(owner.label); is DesktopSeedOwner.NotAContact -> FakeVaultContent.Owner.NotAContact(owner.serverName); DesktopSeedOwner.Me -> FakeVaultContent.Owner.Me })

    /**
     * Every text the screens draw for the one vault choice [c] (the new item's vault choice, the move and copy targets,
     * the import's vault choice), joined with " | ": made by CALLING the pure function the screens call for it.
     * Today the screens draw the choice's name and nothing else.
     */
    fun drawnChoice(c: VaultChoiceView): String = vaultChoiceLines(c).joinToString(" | ")

    /**
     * That call exactly as it is written in each of the three places that draw a vault choice: `VaultChoice` (the new
     * item's vault choice, its button and its menu) and `MoveOrCopy` in VaultItemsScreens.kt, `ImportView` in
     * VaultTransferScreens.kt. The test reads the source for it.
     * PLACEHOLDER: a text that is not in the source.
     */
    const val CHOICE_CALL: String = "vaultChoiceLines(choice)"

    /** The fixed words drawn in place of an owner who is not a current contact here (core's words). PLACEHOLDER. */
    val NOT_A_CONTACT: String = io.silencelen.andvari.core.app.CopyKey.VAULT_OWNER_NOT_A_CONTACT.english

    /** What is drawn for the person's own vault: null where nothing is, else core's fixed words for it. Today: null. */
    val YOURS: String? = io.silencelen.andvari.core.app.CopyKey.VAULT_OWNER_YOURS.english

    /**
     * Every text the export screen draws for the one vault line [v] of its choice of the vaults a backup or a CSV export
     * holds ([io.silencelen.andvari.core.app.ExportView.vaults]), joined with " | ": made by CALLING the pure function
     * the screen calls for it. Today the screen writes the line inline as the vault's name and its count, and nothing
     * else: this right-hand side is that text.
     */
    fun drawnExportVault(v: ExportVaultView): String = exportVaultLines(v).joinToString(" | ")

    /**
     * That call exactly as it is written where the export screen draws its vault lines: `ExportPanel` in
     * VaultTransferScreens.kt (the export page's vault lines). The test reads the source for it.
     * PLACEHOLDER: a text that is not in the source.
     */
    const val EXPORT_CALL: String = "exportVaultLines(vault)"
}

/** Who owns a shared vault the fake is given ([SharedVaultOwnerDesktopSeam.seedShared]). */
internal sealed class DesktopSeedOwner {
    /** Another person, a current contact on this device, whom this device's record names [label]. */
    class Contact(val label: String) : DesktopSeedOwner()

    /** Another person who is not a current contact here; the server says they are called [serverName]. */
    class NotAContact(val serverName: String) : DesktopSeedOwner()

    /** This account. */
    object Me : DesktopSeedOwner()
}
