// What the tests of a shared vault's owner, shown beside the vault wherever the web vault offers or lists it, take from
// the product. Only the right-hand side of an entry may be replaced, by a single call or value that keeps what the entry
// says it MEANS; nothing else in this file changes without a written review. An entry never cleans, looks up or repairs
// a name on the test's behalf: what the product draws is its answer. This file needs the shown-name rule of
// itemtext.ts, which the build these tests judge carries.
import { shownName as port } from "./itemtext";

/**
 * A name as the web shows it: one safe line, the TypeScript twin of core ItemText.label
 * (core/src/commonMain/kotlin/io/silencelen/andvari/core/app/content/ItemText.kt:18-56). The product's own function,
 * the one every shown name goes through (itemtext.ts shownName).
 */
export const shownName: (raw: string) => string = port;

/**
 * The fixed words the web draws in place of the owner of a shared vault who is not a current contact in this browser
 * (no contact, a contact whose key is not the owner key in the vault's log, one to be linked again or not marked here).
 * Never a name.
 * Approved wording when filled; until then a text no build draws.
 */
export const NOT_A_CONTACT: string = "someone you're not connected with";

/**
 * What the web draws for the person's own vault (the personal vault, or a shared vault this account owns) where it
 * draws an owner: null where it draws nothing, else the fixed words that say it is theirs. Never anyone's name.
 * Today: null.
 */
export const YOURS: string | null = "Yours";
