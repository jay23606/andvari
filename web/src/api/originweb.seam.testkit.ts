// THE SEAM of the tests that every proof the web vault sends names the origin it was signed for, and that a sign-in
// which meets the server's moved answer says so in approved words (api/proofnamesorigin.test.ts,
// ui/signinmoved.drawn.test.ts): the ONE file of these tests that names what the change adds before it exists.
//
// Every entry says what it must MEAN. An entry marked PLACEHOLDER stands in for something today's code does not have:
// it runs today, and the tests that need it fail. Whoever makes the change replaces the RIGHT-HAND SIDE of an entry with
// the product's own name of that meaning and changes nothing else, in this file or any other. A body holds no rule of
// its own: it never decides an outcome, never retries, never picks or rewrites an origin. An entry that cannot keep its
// meaning with the real code is a question for a written review, not an edit.
//
// These tests pin required behaviour; no assertion, fixture value or expected count changes without that review's
// written yes.
import { CARD_MOVED_WEB, fill, SIGN_IN_SERVER_MOVED_UNCONFIRMED } from "../ui/copy";
import { ORIGIN_HEADER as PROOF_ORIGIN_HEADER } from "../crypto/authproof";
import { ORIGIN_MOVED } from "./wireclient";

// ------------------------------------------------------------------ the named origin (spec 03 §2.1)

/**
 * PLACEHOLDER. MEANING: the name of the request header in which a request on a proof names the origin its proof was
 * signed for (spec 03 §2.1, "The named origin"; core AuthProof's origin header).
 *
 * TODAY: the spec's name, written here; the web defines no constant for it. MUST BECOME: the product's own constant (for
 * example beside PROOF_HEADER in crypto/authproof.ts), whose value is this same name.
 */
export const ORIGIN_HEADER: string = PROOF_ORIGIN_HEADER;

/**
 * MEANING: the origin a request, as it was handed to fetch, names as the one its proof was signed for; null when it
 * names none. Read without regard to the case of the header's name, from the headers exactly as they were handed over
 * (a plain record, a Headers object or a list of pairs). A request that names it more than once answers every value
 * joined, so it never equals one origin. Not a placeholder: it reads {@link ORIGIN_HEADER} and decides nothing.
 */
export function declaredOrigin(init: RequestInit | undefined): string | null {
  const h = init?.headers;
  if (h === undefined || h === null) return null;
  const want = ORIGIN_HEADER.toLowerCase();
  if (typeof Headers !== "undefined" && h instanceof Headers) return h.get(ORIGIN_HEADER);
  const pairs: [string, string][] = Array.isArray(h) ? (h as [string, string][]) : Object.entries(h as Record<string, string>);
  const values = pairs.filter(([k]) => k.toLowerCase() === want).map(([, v]) => String(v));
  return values.length === 0 ? null : values.join(", ");
}

/**
 * MEANING: the status and the `error` code of the server's one moved answer (spec 03 §0.1 and §2.1). The spec's values.
 * PLACEHOLDER only in that the web defines no constant for them today; MUST BECOME: the product's constants, if the change
 * adds them, of these same values.
 */
export const MOVED_STATUS: number = 421;
export const MOVED_CODE: string = ORIGIN_MOVED;

// ------------------------------------------------------------------ what the sign-in says after a moved answer

/**
 * MEANING: the approved words the web's sign-in shows when the server answered that it moved and the card chain, read
 * again and verified forward from the pin, names [newOrigin]. The web cannot follow a move (another origin serves its
 * own web vault), so it says where the server went. Not a placeholder: the existing approved line CARD_MOVED_WEB, filled
 * with the new origin.
 */
export const movedLine = (newOrigin: string): string => fill(CARD_MOVED_WEB, newOrigin);

/**
 * PLACEHOLDER. MEANING: the approved words the web's sign-in shows when the server answered that it moved and no card
 * this browser verified names another origin. They say that the server says it moved, name no address, and never say
 * that the password was wrong.
 *
 * TODAY: the one existing approved line of that kind, CARD_MOVED_UPDATE. MUST BECOME: that line, or a line approved for
 * exactly this case.
 */
export const UNPROVEN_LINE: string = SIGN_IN_SERVER_MOVED_UNCONFIRMED;

// ------------------------------------------------------------------ where the walk over the proof routes starts

/**
 * MEANING: the names of the functions of the web app's main sources that sign a proof message (spec 03 §2.1). Every
 * proof the web sends is signed by one of them; the walk in api/proofnamesorigin.test.ts finds every route that reaches
 * one, from the sources.
 *
 * TODAY: crypto/authproof.ts signProof. MUST BECOME: the same list, with any signer the change adds. Never shortened.
 */
export const PROOF_SIGNERS: readonly string[] = ["signProof"];
