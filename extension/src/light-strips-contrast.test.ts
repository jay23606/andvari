// node --test. In light, the popup's red and green words on their own tinted strips (the error message, the must-change
// strip, the success message) and the in-page red result line read at 4.5:1 or more. Tokens are parsed from the real
// popup.css and content-ui.ts; a strip's plate is its token at the rule's percentage over the opaque surface, as
// color-mix(..., transparent) draws it.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";

const read = (p: string) => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf8");
const popupCss = read("../popup.css");
const overlayTs = read("./content-ui.ts");

function block(src: string, from: number): Record<string, string> {
  const open = src.indexOf("{", from);
  const map: Record<string, string> = {};
  for (const m of src.slice(open + 1, src.indexOf("}", open)).matchAll(/(--[\w-]+):\s*(#[0-9a-fA-F]{3,8})\s*;/g)) map[m[1]!] = m[2]!.toLowerCase();
  return map;
}
const light = block(popupCss, popupCss.indexOf(":root", popupCss.indexOf("prefers-color-scheme: light")));
const lightForced = block(popupCss, popupCss.indexOf(':root[data-theme="light"]'));
const overlayLight = block(overlayTs, overlayTs.indexOf("{", overlayTs.indexOf("@media (prefers-color-scheme: light)")));

const rgb = (hex: string): number[] => {
  let h = hex.replace("#", "");
  if (h.length === 3) h = h.split("").map((c) => c + c).join("");
  return [0, 2, 4].map((i) => parseInt(h.slice(i, i + 2), 16) / 255);
};
const lum = (c: number[]): number => {
  const [r, g, b] = c.map((v) => (v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4)));
  return 0.2126 * r! + 0.7152 * g! + 0.0722 * b!;
};
const ratio = (a: number[], b: number[]): number => {
  const [hi, lo] = [lum(a), lum(b)].sort((x, y) => y - x);
  return (hi! + 0.05) / (lo! + 0.05);
};
const over = (fg: number[], alpha: number, bg: number[]): number[] => fg.map((f, i) => f * alpha + bg[i]! * (1 - alpha));
const AA = 4.5;

/** The background percentage of `color-mix(in oklab, var(--tok) N%, transparent)` in [rule]'s own block. */
function platePct(rule: string, tok: string): number {
  const esc = rule.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const body = new RegExp(`(?:^|\\n)${esc}\\s*\\{([^}]*)\\}`).exec(popupCss)?.[1];
  assert.ok(body, `${rule} is in popup.css`);
  const m = new RegExp(`background:\\s*color-mix\\(in oklab,\\s*var\\(${tok}\\)\\s*(\\d+)%`).exec(body!);
  assert.ok(m, `${rule} mixes its plate from ${tok}`);
  return Number(m![1]) / 100;
}

for (const [rule, tok] of [[".msg.err", "--danger"], [".must-change-strip", "--danger"], [".msg.ok", "--ok"]] as const) {
  for (const surface of ["--bg", "--bg-raised"] as const) {
    test(`light: ${rule} words (${tok}) on their own plate over ${surface} read at ${AA}:1 or more`, () => {
      const fg = rgb(light[tok]!);
      const r = ratio(fg, over(fg, platePct(rule, tok), rgb(light[surface]!)));
      assert.ok(r >= AA, `${r.toFixed(2)} < ${AA}`);
    });
  }
}

test("light: the forced light theme takes the same red and green as the light scheme", () => {
  assert.equal(lightForced["--danger"], light["--danger"]);
  assert.equal(lightForced["--ok"], light["--ok"]);
});

test("light: the in-page red result line reads at 4.5:1 or more on the in-page panel", () => {
  const r = ratio(rgb(overlayLight["--anv-danger"]!), rgb(overlayLight["--anv-bg"]!));
  assert.ok(r >= AA, `${r.toFixed(2)} < ${AA}`);
  assert.equal(overlayLight["--anv-danger"], light["--danger"], "the in-page red is the popup's");
  assert.equal(overlayLight["--anv-ok"], light["--ok"], "the in-page green is the popup's");
});

test("light: the in-page red and green are #a33a28 and #42672f", () => {
  assert.equal(overlayLight["--anv-danger"], "#a33a28");
  assert.equal(overlayLight["--anv-ok"], "#42672f");
});
