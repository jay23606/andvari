/*
 * THE TEST SEAM of the tests that every proof the extension sends names the origin it was signed for, and that a
 * sign-in at a server that moved stops, or meets the server's moved answer, with approved words
 * (proofnamesorigin.test.ts, signinmoved.harness.test.ts): the ONE file of these tests that names what the change adds
 * before it exists, and where the popup shows what it says.
 *
 * Every entry says what it must MEAN. An entry marked PLACEHOLDER stands in for something today's code does not have: it
 * runs today, and the tests that need it fail. Whoever makes the change replaces the RIGHT-HAND SIDE of an entry with
 * the product's own name of that meaning and changes nothing else, in this file or any other. A body holds no rule of
 * its own: it never decides an outcome, never retries, never picks or rewrites an origin, and only reads what the
 * worker sent or what the popup drew. An entry that cannot keep its meaning with the real code is a question for a
 * written review, not an edit.
 *
 * This file runs under Node's type stripping: no enums, no parameter properties, no namespaces.
 *
 * These tests pin required behaviour; no assertion, fixture value or expected count changes without that review's
 * written yes.
 */
import { MOVE_TO, SERVER_MOVED_NOTICE } from "../copy.ts";
import { fillApproved, SIGN_IN_SERVER_MOVED_UNCONFIRMED } from "../errors.ts";
import { ORIGIN_HEADER as PROOF_ORIGIN_HEADER } from "../crypto.ts";
import { ORIGIN_MOVED } from "../api.ts";
import { textOf } from "./popupkit.ts";
import type { drawPopup } from "./popupkit.ts";

// ------------------------------------------------------------------ the named origin (spec 03 §2.1)

/**
 * PLACEHOLDER. MEANING: the name of the request header in which a request on a proof names the origin its proof was
 * signed for (spec 03 §2.1, "The named origin"; core AuthProof's origin header).
 *
 * TODAY: the spec's name, written here; the extension defines no constant for it. MUST BECOME: the product's own
 * constant (for example beside PROOF_HEADER in crypto.ts), whose value is this same name.
 */
export const ORIGIN_HEADER: string = PROOF_ORIGIN_HEADER;

/**
 * MEANING: the origin a request, as it was handed to fetch, names as the one its proof was signed for; null when it
 * names none. Read without regard to the case of the header's name, from the headers exactly as they were handed over
 * (a plain record, a Headers object or a list of pairs). A request that names it more than once answers every value
 * joined, so it never equals one origin. Not a placeholder: it reads {@link ORIGIN_HEADER} and decides nothing.
 */
export function declaredOrigin(headers: unknown): string | null {
  if (headers === undefined || headers === null) return null;
  if (typeof Headers !== "undefined" && headers instanceof Headers) return headers.get(ORIGIN_HEADER);
  const want = ORIGIN_HEADER.toLowerCase();
  const pairs: [string, string][] = Array.isArray(headers) ? (headers as [string, string][]) : Object.entries(headers as Record<string, string>);
  const values = pairs.filter(([k]) => k.toLowerCase() === want).map(([, v]) => String(v));
  return values.length === 0 ? null : values.join(", ");
}

/**
 * MEANING: the status and the `error` code of the server's one moved answer (spec 03 §0.1 and §2.1). The spec's values.
 * PLACEHOLDER only in that the extension defines no constant for them today; MUST BECOME: the product's constants, if the
 * change adds them, of these same values.
 */
export const MOVED_STATUS: number = 421;
export const MOVED_CODE: string = ORIGIN_MOVED;

// ------------------------------------------------------------------ what the popup says about a move

/**
 * MEANING: the approved words the popup shows for a move a verified card names: [name] the server's name, [from] the
 * address this browser pinned, [to] the new one. Not a placeholder: the existing approved SERVER_MOVED_NOTICE.
 */
export const movedNotice = (name: string, from: string, to: string): string => fillApproved(SERVER_MOVED_NOTICE, name, from, to);

/** MEANING: the words of the press that follows that move, at the person's choice. Not a placeholder: the existing approved MOVE_TO. */
export const followWords = (to: string): string => fillApproved(MOVE_TO, to);

/**
 * PLACEHOLDER. MEANING: the approved words the popup shows when the server answered that it moved and no card this
 * browser verified names another origin. They say that the server says it moved, name no address, and never say that
 * the password was wrong.
 *
 * TODAY: the one existing approved line of that kind, SERVER_MOVED_UPDATE. MUST BECOME: that line, or a line approved
 * for exactly this case.
 */
export const UNPROVEN_LINE: string = SIGN_IN_SERVER_MOVED_UNCONFIRMED;

// ------------------------------------------------------------------ where the popup shows it

type Drawn = Awaited<ReturnType<typeof drawPopup>>;

/**
 * MEANING: every line the drawn popup shows the person now, as text: its message line, and the server card's notice
 * (its title when shown, its text, its press when shown) while that notice is shown.
 *
 * TODAY: the element `msg`, and `card-notice-title`, `card-notice-text` and `card-notice-follow` while `card-notice` is
 * not hidden (popup.ts showMsg and renderCardNotice). MUST BECOME: the same, or the elements where the change shows these.
 */
export function shownLines(p: Drawn): string[] {
  const lines: string[] = [];
  const msg = textOf(p.byId("msg")).trim();
  if (msg !== "") lines.push(msg);
  if (p.byId("card-notice").hidden === false) {
    if (p.byId("card-notice-title").hidden === false) lines.push(textOf(p.byId("card-notice-title")).trim());
    lines.push(textOf(p.byId("card-notice-text")).trim());
    if (p.byId("card-notice-follow").hidden === false) lines.push(textOf(p.byId("card-notice-follow")).trim());
  }
  return lines.filter((l) => l !== "");
}

/**
 * MEANING: the press, while the popup shows it, that follows a move a verified card names, at the person's choice: its
 * words, and the act of pressing it. Null while none is shown.
 *
 * TODAY: `card-notice-follow` while `card-notice` is shown and the press is not hidden (popup.ts renderCardNotice).
 * MUST BECOME: the same, or the press the change shows for it.
 */
export function followPress(p: Drawn): { words: string; press: () => Promise<unknown> } | null {
  const b = p.byId("card-notice-follow");
  if (p.byId("card-notice").hidden !== false || b.hidden !== false) return null;
  return { words: textOf(b).trim(), press: () => (b.fire as (type: string) => Promise<unknown>)("click") };
}

// ------------------------------------------------------------------ where the walk over the proof routes starts

/**
 * MEANING: the names of the functions of the extension's main sources that sign a proof message (spec 03 §2.1). Every
 * proof the extension sends is signed by one of them; the walk in proofnamesorigin.test.ts finds every route that reaches
 * one, from the sources.
 *
 * TODAY: crypto.ts signProof. MUST BECOME: the same list, with any signer the change adds. Never shortened.
 */
export const PROOF_SIGNERS: readonly string[] = ["signProof"];
