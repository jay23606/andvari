import type { ItemDoc } from "../api/types";
import { fill, SHOW_FIELD_NAMED } from "./copy";

/**
 * THE SEAM OF THE WEB TESTS of this set: the only web test file that whoever makes the change may edit, and only to
 * align a name (a label, a mark on the page, a function) with the code the change adds. The tests were written ahead of
 * the change, from a written review; no assertion, fixture value or rig step outside this file changes without that
 * review's written yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. An entry marked PLACEHOLDER would stand in for
 * something today's code does not have; this seam has none. Every name in it is today's, and the tests are red today
 * because today's secret fields do not carry what the tests look for, not because a name is missing. A body holds no
 * rule of its own (no filter, no test of a field's value): the rule is the product's. An entry that cannot keep its
 * meaning with the real code is a question for the written review, not an edit.
 */

/**
 * MEANING: the names by which the item editor and the item's detail (where Show reveals a value) name their secret
 * fields, one per kind of secret: a login's password, a login's one-time code setup key (its secret), a card's number,
 * a card's security code, and an item's notes. A drawn input or text area is a secret field when its name begins with
 * one of these, letter case aside; its name is its aria-label, else the text of the label that points at it, else the
 * text of the label of the field it is drawn in.
 *
 * TODAY: the beginnings of the labels the editor and the detail draw (the setup key's goes on with
 * "(otpauth:// link or text)"). MUST BECOME: unchanged, or the new name of a kind the change renames; every kind stays.
 */
export const SECRET_NAMES = {
  password: "Password",
  setupKey: "One-time code setup key",
  cardNumber: "Card number",
  securityCode: "Security code",
  notes: "Notes",
} as const;
export type SecretKind = keyof typeof SECRET_NAMES;

/**
 * MEANING: the marks by which a drawn input or text area is a secret field whatever its name (CSS selectors it
 * matches): a field of the password type, a field the product keeps out of print as a secret, and a field whose
 * autocomplete names a secret.
 *
 * TODAY: today's marks. MUST BECOME: unchanged, or with a mark the change gives secret fields added; none taken away.
 */
export const SECRET_MARKS: readonly string[] = [
  '[type="password"]',
  "[data-print-secret]",
  '[autocomplete~="new-password"]',
  '[autocomplete~="current-password"]',
  '[autocomplete~="one-time-code"]',
  '[autocomplete~="cc-number"]',
  '[autocomplete~="cc-csc"]',
];

/**
 * MEANING: the item a new login's, card's or note's editor opens with, as the vault screen's add menu makes it.
 *
 * TODAY: a copy of the three items the vault screen's `startNew` makes (it is not exported). MUST BECOME: the same three,
 * or a call to the product's own maker if the change exports one.
 */
export function newItemDoc(kind: "login" | "card" | "note"): ItemDoc {
  return kind === "login"
    ? { type: "login", name: "", login: { username: "", password: "", uris: [""] } }
    : kind === "card"
      ? { type: "card", name: "", card: {} }
      : { type: "note", name: "", notes: "" };
}

/**
 * MEANING: the Show press of the drawn secret field [field]: the press that puts its value in the field in plain text.
 * Null where the field has none (a new item's setup key, card number and notes are drawn as typed, with no Show), or
 * while it shows its value.
 *
 * TODAY: the button whose spoken name is SHOW_FIELD_NAMED filled with the field's aria-label. MUST BECOME: unchanged, or
 * the product's own mark of that press.
 */
export function showPress(page: ParentNode, field: Element): HTMLButtonElement | null {
  const name = field.getAttribute("aria-label");
  if (name === null) return null;
  const spoken = fill(SHOW_FIELD_NAMED, name);
  return [...page.querySelectorAll("button")].find((b) => b.getAttribute("aria-label") === spoken) ?? null;
}
