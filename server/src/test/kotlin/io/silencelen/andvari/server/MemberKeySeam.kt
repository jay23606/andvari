package io.silencelen.andvari.server

/**
 * The one place where the member key tests meet the server's own names. The tests in `MemberKey*Test.kt` and the
 * support in `MemberKeyWorld.kt` call only what is here and the existing test kit, so a server change that names its
 * refusal differently changes this file alone.
 *
 * Rules for this file: replace only the value of an entry, and keep what its comment says the entry MEANS. An entry
 * never filters, retries or repairs anything. Changing what an entry means needs a written security review.
 */
internal object MemberKeySeam {
    /**
     * PLACEHOLDER. The HTTP status `POST /vaults/{vaultId}/log` answers for an `add` whose `memberKey` is not the added
     * account's own stored identity key (spec 03 section 10.3, step 8). It must become the status the change answers.
     * Today there is no such refusal: the add is stored and the answer is 200.
     */
    const val refusedStatus: Int = 400

    /**
     * PLACEHOLDER. The error code of that refusal: a name of its own that says the key is not the member's, kept with
     * the other wire error names of the shared code. It must become that constant. It must not be a code the route
     * already gives for another cause (the tests check this), so that a client and an operator can tell why the add was
     * refused. Today there is no such refusal.
     */
    const val refusedCode: String = io.silencelen.andvari.core.model.wire.WireErrors.BAD_MEMBER_KEY

    /** The codes the route already gives for other causes; [refusedCode] must be none of them. Not a placeholder. */
    val otherCauses: Set<String> = setOf(
        "bad_request", "bad_frame", "non_canonical", "bad_statement", "wrong_vault", "bad_signer", "bad_signature",
        "no_grant", "not_vault_owner", "not_shared_vault", "log_head_moved", "precondition", "at_ahead",
        "member_limit", "not_connected", "bad_grant",
    )
}
