// THE SEAM OF THE EXTENSION TESTS of this set (secretfields-no-spelling.drawn.test.ts): the only extension test file
// that whoever makes the change may edit, and only to align a name (a label, a press, a mark) with the code the change
// adds. The tests were written ahead of the change, from a written review; no assertion, fixture value or rig step
// outside this file changes without that review's written yes.
//
// Each entry says what it must MEAN. The right-hand side is today's code. An entry marked PLACEHOLDER would stand in for
// something today's code does not have; this seam has none. Every name in it is today's, and the tests are red today
// because today's secret field does not carry what the tests look for, not because a name is missing. An entry holds no
// rule of its own. An entry that cannot keep its meaning with the real code is a question for the written review, not
// an edit.
import * as T from "../copy.ts";

/**
 * MEANING: the names by which the popup names an item's secret fields, one per kind of secret it shows or takes: a
 * login's password, a one-time code's secret (the setup key the add-a-code field takes), a card's number, a card's
 * security code, and an item's notes. A field the popup draws is a secret field when its name (its aria-label, else
 * the label of the detail row it is drawn in) begins with one of these, letter case aside.
 *
 * TODAY: the popup's own lines for them (notes has no line of its own today). MUST BECOME: unchanged, or the new line of
 * a kind the change renames; every kind stays.
 */
export const SECRET_NAMES: readonly string[] = [T.PASSWORD_LABEL, T.TOTP_SECRET_LABEL, T.CARD_DETAIL_NUMBER, T.CARD_DETAIL_CVV, "Notes"];

/**
 * MEANING: the marks by which a field the popup draws is a secret field whatever its name: its type, and the values of
 * its autocomplete that name a secret.
 *
 * TODAY: the password type; today's secret autocomplete values. MUST BECOME: unchanged, or with a mark the change gives
 * secret fields added; none taken away.
 */
export const SECRET_TYPES: readonly string[] = ["password"];
export const SECRET_AUTOCOMPLETE: readonly string[] = ["new-password", "current-password", "one-time-code", "cc-number", "cc-csc"];

/**
 * MEANING: the spoken name of the press in a login's detail that opens the field to add a one-time code (shown for a
 * login with no code, in a vault the person may write to).
 *
 * TODAY: its title and aria-label, ADD_TOTP_LABEL. MUST BECOME: unchanged, or its new line.
 */
export const ADD_CODE_PRESS: string = T.ADD_TOTP_LABEL;

/**
 * MEANING: the name of the field that press opens, into which the person pastes the code's otpauth:// link or setup key.
 *
 * TODAY: its aria-label, TOTP_SECRET_LABEL. MUST BECOME: unchanged, or its new line.
 */
export const ADD_CODE_FIELD: string = T.TOTP_SECRET_LABEL;
