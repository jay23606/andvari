// At phone width (560 px and narrower) a button keeps its words on one line where the row allows it:
// - an action row's spacer stops taking room: the main button takes the free width and the next keeps its own width at
//   the row's end, the row wrapping only when the words do not fit side by side;
// - a card keeps a phone's usual 16 px side gutter;
// - a choice group's buttons size to their words, each on one line, and the group still fills its row.
// The stylesheet is read as text; the 390 px walk checks the drawn result.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

const css = readFileSync(fileURLToPath(new URL("./styles.css", import.meta.url)), "utf8");

/** The body of the block opened by [head] (brace-matched). */
function block(src: string, head: string): string {
  const start = src.indexOf(head);
  expect(start, `no ${head}`).toBeGreaterThan(-1);
  let depth = 0;
  for (let i = src.indexOf("{", start); i < src.length; i++) {
    if (src[i] === "{") depth++;
    else if (src[i] === "}" && --depth === 0) return src.slice(start, i + 1);
  }
  throw new Error(`unterminated ${head}`);
}
/** The declarations of [selector] inside [src] (the first rule that starts with it). */
const rule = (src: string, selector: string): string => {
  const at = src.indexOf(`${selector} {`);
  expect(at, `no rule ${selector}`).toBeGreaterThan(-1);
  return src.slice(at, src.indexOf("}", at));
};
const phone = () => block(css, "@media (max-width: 560px)");

describe("a button's words at phone width", () => {
  it("an action row's spacer stops taking room: the main button takes the free width, the next keeps its own at the row's end, and the row wraps when the words do not fit", () => {
    const p = phone();
    expect(rule(p, ".actions:has(> .spacer)")).toMatch(/flex-wrap: wrap;/);
    expect(rule(p, ".actions:has(> .spacer) > .spacer")).toMatch(/display: none;/);
    expect(rule(p, ".actions:has(> .spacer) > button")).toMatch(/flex: 0 1 auto;/);
    expect(rule(p, ".actions:has(> .spacer) > button.primary")).toMatch(/flex: 1 1 auto;/);
    expect(rule(p, ".actions:has(> .spacer) > .spacer + *")).toMatch(/margin-left: auto;/);
  });

  it("a full-row button takes 15 px type, like the primary and secondary buttons", () => {
    expect(rule(phone(), ".actions.stack > button")).toMatch(/font-size: 15px;/);
  });

  it("a card keeps a 16 px side gutter", () => {
    const sheet = rule(phone(), ".sheet");
    expect(sheet).toMatch(/padding-left: 16px;/);
    expect(sheet).toMatch(/padding-right: 16px;/);
  });

  it("a choice group's buttons size to their words, each on one line, and the group still fills its row", () => {
    const b = rule(phone(), ".tabs button");
    expect(b).toMatch(/flex: 1 1 auto;/);
    expect(b).toMatch(/white-space: nowrap;/);
  });
});
