// Health at phone width (560 px and narrower): each entry reads as one line in the apps' words, as the iPhone's does:
// the strength first, then "Also used by N other login(s)" only where the password is reused, then "Seen in N breach(es)"
// only where a scan found some. Nothing is said where nothing is reused, before a scan, or where a scan found none, and
// no column's header word comes before a part. The wide table keeps its columns and their words. The page draws both
// words, each in a span the stylesheet shows at its own width (wide-part, phone-part); the stylesheet is read as text.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { createElement } from "react";
import { afterAll, beforeAll, describe, expect, it, onTestFinished } from "vitest";
import type { ApiClient } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { family } from "../vault/fakesyncserver.testkit";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { Health } from "./Health";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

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

async function sha1Upper(text: string): Promise<string> {
  const d = new Uint8Array(await crypto.subtle.digest("SHA-1", new TextEncoder().encode(text)));
  return [...d].map((b) => b.toString(16).padStart(2, "0")).join("").toUpperCase();
}

/** Two logins share it: each is also used by 1 other. A scan finds it in 3 breaches. */
const TWIN = "pw-tw1-y7";
/** Three logins share it: each is also used by 2 others. A scan finds it in 1 breach. */
const TRIO = "pw-tr3-y7";
/** One login's own. Its range answers, without it: a scan finds it in none. */
const SOLO = "pw-so1-y7";

async function drawnHealth(): Promise<Drawn> {
  openPage().happyDOM.setViewport({ width: 390, height: 844 });
  const { bob } = await family();
  const logins: [string, string][] = [["twin-a", TWIN], ["twin-b", TWIN], ["trio-a", TRIO], ["trio-b", TRIO], ["trio-c", TRIO], ["solo", SOLO]];
  for (const [name, password] of logins) await bob.store.save(null, { type: "login", name, login: { username: "y", password } });
  const found = new Map<string, number>([[await sha1Upper(TWIN), 3], [await sha1Upper(TRIO), 1]]);
  const solo = await sha1Upper(SOLO);
  const client = {
    hibpRange: async (prefix: string) => {
      const lines = [...found].filter(([h]) => h.startsWith(prefix)).map(([h, n]) => `${h.slice(5)}:${n}`);
      if (solo.startsWith(prefix)) lines.push(`${"0".repeat(35)}:1`);
      return lines.join("\r\n");
    },
  } as unknown as ApiClient;
  const screen = await draw(
    createElement(Health, { items: bob.store.list(), client, userId: bob.person.userId, onOpenItem: () => {}, store: bob.store, onChanged: () => {} }),
  );
  onTestFinished(async () => {
    await screen.unmount();
  });
  await settle();
  return screen;
}

/** The parts of [name]'s entry: the cells its stacked line is made of. */
function parts(page: ParentNode, name: string): { strength: HTMLElement; reused: HTMLElement; breaches: HTMLElement } {
  const row = [...page.querySelectorAll(".health-table tbody tr")].find((r) => r.querySelector("td")?.textContent === name);
  expect(row, `an entry for ${name}`).toBeDefined();
  const at = (label: string) => row!.querySelector(`td[data-label="${label}"]`) as HTMLElement;
  return { strength: at("Strength"), reused: at("Reused"), breaches: at("Breaches") };
}
const phoneWords = (cell: Element): string | null | undefined => cell.querySelector(".phone-part")?.textContent;
const wideWords = (cell: Element): string | null | undefined => cell.querySelector(".wide-part")?.textContent;

describe("Health's entry at phone width", () => {
  it("where a password is reused it says so in the apps' words, in the error colour; the wide table keeps its count", async () => {
    const screen = await drawnHealth();
    const twin = parts(screen.page, "twin-a").reused;
    expect(phoneWords(twin)).toBe("Also used by 1 other login");
    expect(twin.querySelector(".phone-part")!.closest(".tone-bad"), "in the error colour").not.toBeNull();
    expect(wideWords(twin)).toBe("1 other");
    expect(twin.classList.contains("phone-omit")).toBe(false);
    const trio = parts(screen.page, "trio-a").reused;
    expect(phoneWords(trio)).toBe("Also used by 2 other logins");
    expect(wideWords(trio)).toBe("2 others");
    // Its own password: nothing said at phone width; the wide table still says "no".
    const solo = parts(screen.page, "solo").reused;
    expect(solo.classList.contains("phone-omit")).toBe(true);
    expect(solo.querySelector(".phone-part")).toBeNull();
    expect(solo.textContent).toBe("no");
  }, 120_000);

  it("breaches are said only where a scan found some: before a scan, and where it found none, nothing is added", async () => {
    const screen = await drawnHealth();
    for (const name of ["twin-a", "trio-a", "solo"]) {
      const b = parts(screen.page, name).breaches;
      expect(b.classList.contains("phone-omit"), `${name} before a scan`).toBe(true);
      expect(b.querySelector(".phone-part"), `${name} before a scan`).toBeNull();
    }
    await click(buttonNamed(screen.page, "Scan for breaches"));
    await settle(40);
    const twin = parts(screen.page, "twin-a").breaches;
    expect(twin.classList.contains("phone-omit")).toBe(false);
    expect(phoneWords(twin)).toBe("Seen in 3 breaches");
    expect(twin.querySelector(".phone-part")!.closest(".tone-bad"), "in the error colour").not.toBeNull();
    expect(wideWords(twin)).toBe("3");
    const trio = parts(screen.page, "trio-a").breaches;
    expect(trio.classList.contains("phone-omit")).toBe(false);
    expect(phoneWords(trio)).toBe("Seen in 1 breach");
    expect(wideWords(trio)).toBe("1");
    const solo = parts(screen.page, "solo").breaches;
    expect(solo.classList.contains("phone-omit"), "a scan that found none adds nothing").toBe(true);
    expect(solo.querySelector(".phone-part")).toBeNull();
    expect(solo.textContent, "the wide table still says none").toBe("none");
  }, 120_000);

  it("the strength comes first and each later part follows after a dot, with no column's header word before it", () => {
    const phone = block(css, "@media (max-width: 560px)");
    expect(phone).not.toContain("attr(data-label)");
    // Each part's words stay whole on a line; a dot ends the line of a part that another drawn part follows, held to
    // its last word, and the line breaks only after it, so no line starts with a dot.
    expect(rule(phone, ".health-table td[data-label] > *")).toMatch(/white-space: nowrap;/);
    expect(rule(phone, ".health-table td[data-label]:has(~ td[data-label]:not(.phone-omit))::after")).toMatch(/content: "\\00a0·";/);
    expect(rule(phone, ".health-table td[data-label] ~ td[data-label]::before")).toMatch(/content: " ";/);
    expect(rule(phone, ".health-table .wide-part")).toMatch(/display: none;/);
    expect(rule(phone, ".health-table .phone-part")).toMatch(/display: inline;/);
    // Wider than 560 px only the wide words are drawn.
    const wide = css.slice(0, css.indexOf("@media (max-width: 560px)"));
    expect(rule(wide, ".health-table .phone-part")).toMatch(/display: none;/);
  });
});
