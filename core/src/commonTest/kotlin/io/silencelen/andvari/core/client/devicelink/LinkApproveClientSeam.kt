package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.client.account.Reauth

/**
 * THE ONE PLACE where these tests of the existing device's approval on a password proof name the call the change adds.
 *
 * The right-hand side compiles on today's code and is a PLACEHOLDER. Whoever builds the change replaces it with the
 * real call and changes nothing else: no assertion, no input. What it must MEAN is written above it; a real API that
 * cannot keep that meaning goes back for a written security review, not into an edited test.
 */
object LinkApproveClientSeam {
    /**
     * The existing device [e] approves [step] with the master password [password], the way the app's approval does:
     * the password is proved through [reauth] (the session's re-authentication: the same gate and derivation as every
     * other † action), and the approval (row 65) goes out on the signed proof of spec 03 §2.1 made by
     * `ProvedCalls.reauth`: a row-94 nonce for `reauth|POST|/api/v1/device-links/<linkId>/approve`, then the approval
     * with the proof over its exact body. The answer is the link's next step as [WireDeviceLinks.approve] answers it.
     *
     * PLACEHOLDER: `e.approve(step)` (today's approval, which sends no proof). For example, if the change adds
     * `approve(step, key)`: `reauth.proven(password) { k -> if (k is ReauthKey.Key) e.approve(step, k) else step }`.
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun approve(e: WireDeviceLinks, step: ExistingStep.Approvable, reauth: Reauth, password: CharArray): ExistingStep =
        reauth.proven(password) { k -> if (k is io.silencelen.andvari.core.client.account.ReauthKey.Key) e.approve(step, k) else step }
}
