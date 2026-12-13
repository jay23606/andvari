package io.silencelen.andvari.core.client.link

/** The words a person sees for how a contact stands on this device (approved wording, copied as written). */
object ContactWords {
    /** Beside the contact's name in the contacts list: the contact must be connected again. */
    const val LINK_AGAIN = "Needs a new connect link"

    /** On the contact's detail; {0} is the contact's name as shown. No dismiss control. */
    const val LINK_AGAIN_DETAIL = "andvari can't confirm {0}'s keys any more. Until you connect again with a new connect link, andvari shares nothing new with them and accepts nothing from them as theirs. Vaults you already share with them stay as they are."

    /**
     * [LINK_AGAIN_DETAIL] where no name may be shown: under a vault shared by a contact who must be connected again,
     * whose row never names them.
     */
    const val LINK_AGAIN_DETAIL_NO_NAME = "andvari can't confirm this person's keys any more. Until you connect again with a new connect link, andvari shares nothing new with them and accepts nothing from them as theirs. Vaults you already share with them stay as they are."

    /** Beside the contact's name in the contacts list: this build cannot check the contact yet. */
    const val NEEDS_NEWER = "Update andvari to check"

    /** On the contact's detail: this build cannot check the contact yet. */
    const val NEEDS_NEWER_DETAIL = "This contact uses something this version of andvari can't check yet. Update andvari."

    /** In a share or add-member picker: why a contact that must be connected again cannot be picked. */
    const val PICK_LINK_AGAIN = "Connect with this person again first: andvari can't confirm their keys any more."

    /** In a share or add-member picker: why a contact whose record names a key this build cannot check cannot be picked. */
    const val PICK_NEEDS_NEWER = "Update andvari first: this person uses something this version of andvari can't check yet."
}
