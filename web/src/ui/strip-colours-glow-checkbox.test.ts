import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

/**
 * Light red and green words, the page's gold glow, the tick boxes and the first paragraph of a message strip, read from
 * the real styles.css. Ratios are WCAG's relative-luminance contrast; a tinted plate is its token at the rule's own
 * percentage over the opaque surface, as color-mix(..., transparent) draws it.
 */
const css = readFileSync(fileURLToPath(new URL("./styles.css", import.meta.url)), "utf8");

function tokens(from: number): Record<string, string> {
  const open = css.indexOf("{", from);
  const body = css.slice(open + 1, css.indexOf("}", open));
  const map: Record<string, string> = {};
  for (const m of body.matchAll(/(--[\w-]+):\s*(#[0-9a-fA-F]{3,8})\s*;/g)) map[m[1]!] = m[2]!.toLowerCase();
  return map;
}
const dark = tokens(css.indexOf(":root"));
const light = tokens(css.indexOf(":root", css.indexOf("prefers-color-scheme: light")));
const lightForced = tokens(css.indexOf(':root[data-theme="light"]'));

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
/** [fg] at [alpha] over the opaque [bg]. */
const over = (fg: number[], alpha: number, bg: number[]): number[] => fg.map((f, i) => f * alpha + bg[i]! * (1 - alpha));

const AA = 4.5;

describe("light red and green words read at 4.5:1 or more", () => {
  for (const surface of ["--bg", "--bg-raised"] as const) {
    it(`the red words of an error strip on their own plate over ${surface}`, () => {
      const danger = rgb(light["--danger"]!);
      const plate = over(danger, 0.12, rgb(light[surface]!));
      expect(ratio(danger, plate)).toBeGreaterThanOrEqual(AA);
    });
    it(`the green words of a success strip on their own plate over ${surface}`, () => {
      const ok = rgb(light["--ok"]!);
      const plate = over(ok, 0.12, rgb(light[surface]!));
      expect(ratio(ok, plate)).toBeGreaterThanOrEqual(AA);
    });
  }

  it("the forced light theme takes the same red and green", () => {
    expect(lightForced["--danger"]).toBe(light["--danger"]);
    expect(lightForced["--ok"]).toBe(light["--ok"]);
  });

  it("the dark red and green stay as they are", () => {
    expect(dark["--danger"]).toBe("#d97f6f");
    expect(dark["--ok"]).toBe("#7fa86a");
  });
});

describe("the page's gold glow", () => {
  const bodyRule = /\nbody\s*\{([^}]*)\}/.exec(css)?.[1] ?? "";
  const first = /radial-gradient\([^,]*,\s*rgba\((\d+),\s*(\d+),\s*(\d+),\s*([\d.]+)\)/.exec(bodyRule);

  it("is read from the body's background", () => {
    expect(first, "the body's first radial glow").not.toBeNull();
  });

  // Taken at the glow's full strength, its centre: no point of the page is stronger.
  for (const [theme, map] of [["light", light], ["dark", dark]] as const) {
    it(`leaves the quiet labels (ink-faint) at 4.5:1 or more where it is strongest, in ${theme}`, () => {
      const [r, g, b, a] = first!.slice(1).map(Number);
      const ground = over([r! / 255, g! / 255, b! / 255], a!, rgb(map["--bg"]!));
      expect(ratio(rgb(map["--ink-faint"]!), ground)).toBeGreaterThanOrEqual(AA);
    });
  }
});

describe("tick boxes and message strips", () => {
  it("a tick box takes the palette's gold, not the browser's own blue", () => {
    const rule = /input\[type="checkbox"\]\s*\{([^}]*)\}/g;
    const accents = [...css.matchAll(rule)].map((m) => /accent-color:\s*([^;]+);/.exec(m[1]!)?.[1]?.trim()).filter(Boolean);
    expect(accents).toEqual(["var(--gold-text)"]);
  });

  it("a strip's first paragraph starts flush with the strip's own padding", () => {
    expect(css).toMatch(/\.msg > p:first-child\s*\{\s*margin-top:\s*0;\s*\}/);
  });
});
