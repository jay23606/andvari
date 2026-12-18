// At 1024 px and wider the vault's page is a frame of two panes, at most 1280 px wide with 24 px margins: the list pane
// 400 px, the item pane the rest (at least 520 px) behind a 1 px edge line, held under the appbar with a scroll of its
// own. The chosen row has a 1 px gold border on the rows' own fill, with no bar at its side; the empty item pane's diamond is
// gold over a dim line. Every other view is one column at most 840 px wide, where Health's seven tiles stand in one row.
// Narrower than 1024 px none of it applies. The stylesheet is read as text; the pictures check the drawn result.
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
const wide = () => block(css, "@media (min-width: 1024px)");

describe("the wide layout, 1024 px and wider", () => {
  it("every view but the vault's two panes is one column at most 840 px wide", () => {
    expect(rule(wide(), ".wrap")).toMatch(/max-width: 840px;/);
  });

  it("the two panes: a frame at most 1280 px wide with 24 px margins, the list pane 400 px, the item pane the rest and at least 520 px", () => {
    const w = wide();
    const frame = rule(w, ".wrap:has(> .panes)");
    expect(frame).toMatch(/max-width: 1328px;/);
    expect(frame).toMatch(/padding: 0 24px;/);
    const panes = rule(w, ".panes");
    expect(panes).toMatch(/display: grid;/);
    expect(panes).toMatch(/grid-template-columns: 400px minmax\(520px, 1fr\);/);
  });

  it("the list pane's toolbar in three rows: the search alone; + New with the icons at the row's end; sort and the filters at equal width, cut at their end", () => {
    const w = wide();
    expect(rule(w, ".pane-list .toolbar > input")).toMatch(/flex: 1 1 100%;/);
    const end = w.slice(w.indexOf('.pane-list .toolbar > button[aria-label="Import"]'));
    expect(end.slice(0, end.indexOf("}")), "Import, or Export where there is no Import, starts the icons at the row's end").toMatch(
      /^\.pane-list \.toolbar > button\[aria-label="Import"\],\n\s+\.pane-list \.toolbar:not\(:has\(> button\[aria-label="Import"\]\)\) > \.menu-wrap:has\(> button\[aria-label="Export"\]\) \{ margin-left: auto;/,
    );
    expect(rule(w, '.pane-list .toolbar > .menu-wrap:has(> button[aria-label="New item"]) > .menu'), "+ New's menu opens under it, from its left edge").toMatch(/left: 0; right: auto;/);
    expect(rule(w, ".pane-list .listctl")).toMatch(/flex-wrap: nowrap;/);
    const sel = rule(w, ".pane-list .listctl select");
    expect(sel).toMatch(/flex: 1 1 0;/);
    expect(sel).toMatch(/min-width: 0;/);
    expect(sel).toMatch(/text-overflow: ellipsis;/);
  });

  it("the item pane: a 1 px edge line beside the list down to the window's foot, held under the appbar, with a scroll of its own", () => {
    const p = rule(wide(), ".pane-item");
    expect(p).toMatch(/border-left: 1px solid var\(--edge\);/);
    expect(p).toMatch(/position: sticky;/);
    expect(p).toMatch(/top: var\(--appbar-h, 0px\);/);
    expect(p, "the pane fills the window under the appbar, so its edge line never stops short").toMatch(/[^-]height: calc\(100vh - var\(--appbar-h, 0px\)\);/);
    expect(p).toMatch(/overflow-y: auto;/);
    expect(p).toMatch(/overscroll-behavior: contain;/);
  });

  it("the item's own column in the pane: at most 760 px, today's item column, from the pane's left edge", () => {
    const body = rule(wide(), ".pane-body");
    expect(body).toMatch(/max-width: 760px;/);
    expect(body, "kept to the pane's left edge, not centred").not.toMatch(/margin/);
  });

  it("the chosen row: a 1 px gold border on the rows' own fill, kept under the pointer, with no bar at its side", () => {
    const r = rule(wide(), ".item.selected, .item.selected:hover");
    expect(r).toMatch(/border-color: var\(--gold\);/);
    expect(r, "no fill of its own").not.toMatch(/background/);
    expect(r).not.toMatch(/border-left|box-shadow/);
    expect(rule(css, ".item")).toMatch(/border: 1px solid/);
  });

  it("the empty item pane: the diamond in gold over one dim line", () => {
    const w = wide();
    expect(rule(w, ".pane-empty")).toMatch(/color: var\(--ink-dim\);/);
    expect(rule(w, ".pane-empty svg")).toMatch(/color: var\(--gold\);/);
  });

  it("Health's seven tiles stand in one row", () => {
    expect(rule(wide(), ".health-tiles")).toMatch(/grid-template-columns: repeat\(7, minmax\(0, 1fr\)\);/);
  });

  it("narrower than 1024 px none of it applies: its rules stand only in the wide block", () => {
    const outside = css.replace(wide(), "");
    for (const sel of [".panes {", ".pane-item {", ".pane-empty", ".wrap:has(> .panes)", ".item.selected", ".health-tiles {", ".pane-list .toolbar", ".pane-list .listctl"]) {
      expect(outside, sel).not.toContain(sel);
    }
  });
});
