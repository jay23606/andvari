package io.silencelen.andvari.server

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Spec 04 §3, "No copy is retained": every path that destroys or replaces key material runs with secure delete on and is
 * followed by a write-ahead truncate, so the old bytes cannot be carved from the live database file or its write-ahead
 * file. A password change and a kit rotation wrap the same account key again, so an old wrap left in either file opens
 * the account to whoever holds the files and the old password or the old kit.
 *
 * Each test plants the old text through the real route and finds it in the files (control); drives the change through
 * the real route, signed as a client signs it; and reads the files only after that request has answered, making no
 * checkpoint of its own: the new text is found (control), and the old one is in neither file.
 */
class KeyChangeWalTest {

    @Test fun afterAPasswordChangeNeitherFileHoldsTheOldPasswordWrap() = keyChangeWalTest {
        val pat = member("pat@example.com")
        val old = wrap("the old password wrap")
        ok(changePassword(pat, old.text), "the first password change")
        assertEquals(listOf(old.name), found(old), "control: before the change the files hold the old wrap")
        val new = wrap("the new password wrap")
        ok(changePassword(pat, new.text), "the password change")
        assertEquals(listOf(new.name), found(new), "control: after the change the files hold the new wrap")
        assertEquals(emptyList(), found(old), "old texts left in the files after the password change: ${whereFound(old)}")
    }

    @Test fun afterAKitRecoveryNeitherFileHoldsTheOldPasswordWrapOrTheOldKitWrap() = keyChangeWalTest {
        val kim = member("kim@example.com")
        val oldWrap = wrap("the old password wrap")
        val oldKit = wrap("the old kit wrap")
        ok(changePassword(kim, oldWrap.text), "the password change")
        ok(rotateKit(kim, oldKit.text), "the kit rotation")
        assertEquals(listOf(oldWrap.name, oldKit.name), found(oldWrap, oldKit), "control: before the recovery the files hold both old wraps")
        val newWrap = wrap("the new password wrap")
        val newKit = wrap("the new kit wrap")
        ok(recoverWithKit(kim, newWrap.text, newKit.text), "the kit recovery's commit")
        assertEquals(listOf(newWrap.name, newKit.name), found(newWrap, newKit), "control: after the recovery the files hold both new wraps")
        assertEquals(emptyList(), found(oldWrap, oldKit), "old texts left in the files after the kit recovery: ${whereFound(oldWrap, oldKit)}")
    }

    @Test fun afterTheRecoveryCopyIsReplacedNeitherFileHoldsTheFirstCopy() = keyChangeWalTest {
        val eve = member("eve@example.com")
        val first = copy(eve, "the first recovery copy")
        ok(putCopy(eve, first.text), "operator recovery turned on")
        assertEquals(listOf(first.name), found(first), "control: before the change the files hold the first copy")
        val second = copy(eve, "the second recovery copy")
        ok(putCopy(eve, second.text), "the copy replaced")
        assertEquals(listOf(second.name), found(second), "control: after the change the files hold the second copy")
        assertEquals(emptyList(), found(first), "old texts left in the files after the copy was replaced: ${whereFound(first)}")
    }

    @Test fun afterAKitRotationNeitherFileHoldsTheOldKitWrap() = keyChangeWalTest {
        val rob = member("rob@example.com")
        val old = wrap("the old kit wrap")
        ok(rotateKit(rob, old.text), "the first kit rotation")
        assertEquals(listOf(old.name), found(old), "control: before the rotation the files hold the old kit wrap")
        val new = wrap("the new kit wrap")
        ok(rotateKit(rob, new.text), "the kit rotation")
        assertEquals(listOf(new.name), found(new), "control: after the rotation the files hold the new kit wrap")
        assertEquals(emptyList(), found(old), "old texts left in the files after the kit rotation: ${whereFound(old)}")
    }

    @Test fun afterAnAssistedRecoveryNeitherFileHoldsTheOldPasswordWrapOrTheSealedAnswer() = keyChangeWalTest {
        val ann = memberWithOperatorRecovery("ann@example.com")
        val oldWrap = wrap("the old password wrap")
        // Before the request: a password change voids every pending request.
        ok(changePassword(ann, oldWrap.text), "the password change")
        val request = openRequest(ann)
        val answer = answer(ann, "the sealed answer")
        val commit = TestKit.crypto.randomBytes(32)
        fulfil(request, answer.text, commit)
        assertEquals(listOf(oldWrap.name, answer.name), found(oldWrap, answer), "control: before the commit the files hold the old wrap and the answer")
        val newWrap = wrap("the new password wrap")
        val newKit = wrap("the new kit wrap")
        ok(commitRequest(request, commit, newWrap.text, newKit.text), "the assisted recovery's commit")
        assertEquals(listOf(newWrap.name, newKit.name), found(newWrap, newKit), "control: after the commit the files hold both new wraps")
        assertEquals(emptyList(), found(oldWrap, answer), "old texts left in the files after the assisted recovery: ${whereFound(oldWrap, answer)}")
    }

    @Test fun afterAVetoNeitherFileHoldsTheSealedAnswer() = keyChangeWalTest {
        val vic = memberWithOperatorRecovery("vic@example.com")
        val request = openRequest(vic)
        val answer = answer(vic, "the sealed answer")
        fulfil(request, answer.text, TestKit.crypto.randomBytes(32))
        val token = tokenOf(vic.me)
        val kept = KeyChangeWalText("the request's own key, which its row keeps", request.requestKey)
        assertEquals(listOf(answer.name, kept.name), found(answer, kept), "control: before the veto the files hold the answer and the request's key")
        ok(veto(vic, request, token), "the veto")
        assertEquals(listOf(kept.name), found(kept), "control: after the veto the files hold the request's key")
        assertEquals(emptyList(), found(answer), "old texts left in the files after the veto: ${whereFound(answer)}")
    }

    @Test fun afterAPasswordChangeVoidsAnAnsweredRequestNeitherFileHoldsTheSealedAnswer() = keyChangeWalTest {
        val una = memberWithOperatorRecovery("una@example.com")
        val request = openRequest(una)
        val answer = answer(una, "the sealed answer")
        fulfil(request, answer.text, TestKit.crypto.randomBytes(32))
        val token = tokenOf(una.me)
        val kept = KeyChangeWalText("the request's own key, which its row keeps", request.requestKey)
        assertEquals(listOf(answer.name, kept.name), found(answer, kept), "control: before the change the files hold the answer and the request's key")
        val new = wrap("the new password wrap")
        ok(changePassword(una, new.text, token), "the password change, which voids the answered request")
        assertEquals(listOf(new.name, kept.name), found(new, kept), "control: after the change the files hold the new wrap and the request's key")
        assertEquals(emptyList(), found(answer), "old texts left in the files after the password change voided the request: ${whereFound(answer)}")
    }
}
