package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding

/**
 * What the tests of a shared vault's owner, shown beside the vault wherever one is chosen, take from core. Only the
 * right-hand side of an entry may be replaced, by a single call or value that keeps what the entry says it MEANS;
 * nothing else in this file changes without a written review. An entry reads the object it is handed and nothing else:
 * it never cleans, looks up, guesses or repairs a name on the test's behalf. What core hands is its answer.
 *
 * Today every entry is a stand-in that compiles and makes the tests fail by assertion.
 */
internal object SharedVaultOwnerSeam {
    /**
     * The owner text core hands with [choice] (a vault a new item, a moved or copied item, or an import can be put in,
     * [VaultChoiceView]), exactly as every app draws it beside the vault's name: for a vault another person owns, this
     * device's own label for the owner the vault's verified log names (one safe line, as [io.silencelen.andvari.core.app.content.ItemText.label]
     * makes it), or [NOT_A_CONTACT] where that owner is not a current contact here; for the person's own vault (the
     * personal vault, or a shared vault this account owns), [YOURS]. Null where core hands nothing.
     * PLACEHOLDER: null (a choice carries no owner today).
     */
    @Suppress("UNUSED_PARAMETER")
    fun ownerShown(choice: VaultChoiceView): String? = choice.owner?.text

    /**
     * The owner text core hands with [vault], one line of the export screen's choice of the vaults a backup or a CSV
     * export holds ([ExportVaultView], in [ExportView.vaults]), exactly as every app draws it beside the vault's name: the
     * same text, made the same way, as [ownerShown] gives for a choice of that vault (this device's label for the owner the
     * verified log names, one safe line; [NOT_A_CONTACT]; or [YOURS] for the person's own vault). Null where core hands
     * nothing.
     * PLACEHOLDER: null (an export line carries no owner today).
     */
    @Suppress("UNUSED_PARAMETER")
    fun exportOwnerShown(vault: ExportVaultView): String? = vault.owner?.text

    /**
     * The fixed words core hands in place of an owner who is not a current contact on this device (no contact, a contact
     * whose key is not the owner's key in the log, one to be linked again or not yet confirmed here). Never a name.
     * PLACEHOLDER: a text no build hands.
     */
    val NOT_A_CONTACT: String = CopyKey.VAULT_OWNER_NOT_A_CONTACT.english

    /**
     * What core hands for the person's own vault: null where it hands nothing, else the fixed words that say it is
     * theirs. Never anyone's name. Today: null (nothing is handed for any vault).
     */
    val YOURS: String? = CopyKey.VAULT_OWNER_YOURS.english

    /**
     * Puts into [fake] a shared vault [vaultId] named [name] this account can write, whose owner, as the fake hands it to
     * every screen, is [owner]: another person who is a current contact here under [SeedOwner.Contact.label]; an owner
     * who is not a current contact, whom the server calls [SeedOwner.NotAContact.serverName]; or this account.
     * PLACEHOLDER: the fake's own call, which takes no owner.
     */
    fun seedShared(fake: FakeVaultContent, vaultId: String, name: String, owner: SeedOwner) =
        fake.addSharedVault(vaultId, name, if (owner is SeedOwner.Me) VaultAccess.ROLE_OWNER else VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED, when (owner) { is SeedOwner.Contact -> FakeVaultContent.Owner.Contact(owner.label); is SeedOwner.NotAContact -> FakeVaultContent.Owner.NotAContact(owner.serverName); SeedOwner.Me -> FakeVaultContent.Owner.Me })
}

/** Who owns a shared vault the fake is given ([SharedVaultOwnerSeam.seedShared]). */
internal sealed class SeedOwner {
    /** Another person, a current contact on this device, whom this device's record names [label]. */
    class Contact(val label: String) : SeedOwner()

    /** Another person who is not a current contact here; the server says they are called [serverName]. */
    class NotAContact(val serverName: String) : SeedOwner()

    /** This account. */
    object Me : SeedOwner()
}
