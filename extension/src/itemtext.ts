// A name another person chose, as it is shown: the TypeScript twin of core ItemText.label. The web keeps this file at
// web/src/ui/itemtext.ts and the extension at extension/src/itemtext.ts; the two files are the same byte for byte, with
// no imports, so that each package uses its own copy and both show and compare a name by one rule.

/** The longest name shown, in UTF-16 units; a longer one ends with an ellipsis (core ItemText.LABEL_MAX_CHARS). */
export const LABEL_MAX_CHARS = 200;

/** White space, the line and paragraph separators (Unicode Zs, Zl, Zp) and control characters (Cc): each run
 *  becomes one space. */
const SPACE = /[\p{Zs}\p{Zl}\p{Zp}\p{Cc}]/u;
/** Format characters (Cf): the direction embeddings, overrides, isolates and marks, zero-width spaces and joiners,
 *  the word joiner, the byte order mark, the soft hyphen. Dropped. */
const FORMAT = /\p{Cf}/u;

const isHigh = (c: number): boolean => c >= 0xd800 && c <= 0xdbff;
const isLow = (c: number): boolean => c >= 0xdc00 && c <= 0xdfff;

/** The ellipsis that ends a cut name (U+2026), as core writes it. */
const ELLIPSIS = String.fromCharCode(0x2026);

/**
 * [text] as one safe line of at most [max] UTF-16 units, as core ItemText.label makes it: control characters, white
 * space and the line and paragraph separators become one space, none at the start or the end; format characters are
 * dropped; a lone surrogate half is dropped; a longer line is cut at [max], never inside a surrogate pair, trimmed,
 * and ends with an ellipsis. So a name cannot reverse what follows it, break the line it is in, hide part of itself, or
 * push the rest out of sight. Only what is shown changes: the name as written stays as it is everywhere else.
 */
export function shownName(text: string, max: number = LABEL_MAX_CHARS): string {
  let out = "";
  let lastSpace = true;
  let cut = false;
  let i = 0;
  while (i < text.length) {
    const c = text.charCodeAt(i);
    i++;
    if (isHigh(c)) {
      // A lone surrogate half is not a character: dropped, so no cut ever splits a pair into one.
      if (i < text.length && isLow(text.charCodeAt(i))) {
        out += text.slice(i - 1, i + 1);
        i++;
        lastSpace = false;
      }
    } else if (isLow(c)) {
      // A lone low half: dropped.
    } else {
      const ch = String.fromCharCode(c);
      if (SPACE.test(ch)) {
        if (!lastSpace) {
          out += " ";
          lastSpace = true;
        }
      } else if (!FORMAT.test(ch)) {
        out += ch;
        lastSpace = false;
      }
    }
    if (out.length > max) {
      cut = true;
      break;
    }
  }
  if (!cut) return out.replace(/ +$/, "");
  let end = max;
  if (end > 0 && isHigh(out.charCodeAt(end - 1))) end--;
  return out.slice(0, end).replace(/ +$/, "") + ELLIPSIS;
}

/**
 * [text] as two names are compared: its shown line, NFKC-folded, with every character a screen draws as nothing taken
 * out (default-ignorable and format characters, by code point, so those outside the first plane too: a combining
 * grapheme joiner, a variation selector, a tag character), each run of spaces as one, trimmed and in lower case. Two
 * names with the same fold read as one name on the screen, so a list shows each with something that tells them apart.
 */
export function nameFold(text: string): string {
  return shownName(text)
    .normalize("NFKC")
    .replace(/[\p{Default_Ignorable_Code_Point}\p{Cf}]/gu, "")
    .replace(/\s+/gu, " ")
    .trim()
    .toLowerCase();
}
