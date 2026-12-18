// At phone width (560 px and narrower) nothing of the vault runs off the screen or out of a button: the toolbar keeps
// one row under the search, the sort and filter share one row, Health's table becomes stacked entries that say only
// what there is to say, a card's number hidden shows only its last four, the vault's secondary buttons each take a full
// row (words wider than the row wrap inside it), and the list's loading, empty and nothing-matches lines stand in one
// centred place.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { family } from "../vault/fakesyncserver.testkit";
import { answerShowAsk } from "./askanswer.testkit";
import { buttonNamed, buttonsNamed, click, closePage, openPage, settle } from "./dom.testkit";
import { drawVault, type DrawnVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));
const read = (p: string) => readFileSync(here(p), "utf8");
const css = read("./styles.css");

/** The body of the block opened by [head] (brace-matched). */
function block(src: string, head: string, from = 0): string {
  const start = src.indexOf(head, from);
  expect(start, `no ${head}`).toBeGreaterThan(-1);
  let depth = 0;
  for (let i = src.indexOf("{", start); i < src.length; i++) {
    if (src[i] === "{") depth++;
    else if (src[i] === "}" && --depth === 0) return src.slice(start, i + 1);
  }
  throw new Error(`unterminated ${head}`);
}
const phone = () => block(css, "@media (max-width: 560px)");
/** The declarations of [selector] inside [src] (the first rule that starts with it). */
const rule = (src: string, selector: string): string => {
  const at = src.indexOf(`${selector} {`);
  expect(at, `no rule ${selector}`).toBeGreaterThan(-1);
  return src.slice(at, src.indexOf("}", at));
};

async function drawnAt(width: number): Promise<DrawnVault> {
  openPage().happyDOM.setViewport({ width, height: 844 });
  const { bob } = await family();
  await bob.store.save(null, { type: "card", name: "Everyday", card: { number: "4242424242424242" } });
  return drawVault(bob);
}

describe("the toolbar at phone width", () => {
  it("control: wider than 560 px and narrower than the two panes, the three add buttons stand as they are", async () => {
    const screen = await drawnAt(1000);
    expect(buttonsNamed(screen.page, "+ Login")).toHaveLength(1);
    expect(buttonsNamed(screen.page, "+ Note")).toHaveLength(1);
    expect(buttonNamed(screen.page, "+ Login").getAttribute("aria-haspopup")).toBeNull();
  }, 120_000);

  it("at 390 px one add button opens a menu of the kinds, so the toolbar keeps one row", async () => {
    const screen = await drawnAt(390);
    const add = buttonNamed(screen.page, "+ New");
    expect(add.getAttribute("aria-haspopup")).toBe("menu");
    expect(buttonsNamed(screen.page, "+ Note")).toHaveLength(0);
    await click(add);
    const items = [...screen.page.querySelectorAll('[role="menu"] [role="menuitem"]')].map((b) => b.textContent);
    expect(items.slice(0, 2)).toEqual(["+ Login", "+ Note"]);
    await click([...screen.page.querySelectorAll('[role="menuitem"]')].find((b) => b.textContent === "+ Note")!);
    expect(screen.page.querySelector("form")).not.toBeNull();
  }, 120_000);

  it("the search keeps its own row and the toolbar's buttons never wrap inside", () => {
    expect(phone()).toMatch(/\.toolbar > input \{ flex: 1 1 100%; \}/);
    expect(css).toMatch(/\.toolbar > button, \.toolbar \.menu-wrap > button \{ white-space: nowrap; \}/);
  });
});

describe("sort and filter at phone width", () => {
  it("the selects share one row at equal width, their text cut at the end", () => {
    const sel = rule(phone(), ".listctl select");
    expect(sel).toMatch(/flex: 1 1 0/);
    expect(sel).toMatch(/min-width: 0/);
    expect(sel).toMatch(/text-overflow: ellipsis/);
    expect(rule(phone(), ".listctl")).toMatch(/flex-wrap: nowrap/);
  });
});

describe("Health at phone width", () => {
  it("each row becomes a stacked entry: no header, no sideways table, the two-step column dropped", () => {
    const p = phone();
    expect(rule(p, ".health-table thead")).toMatch(/display: none/);
    expect(rule(p, ".health-table tr")).toMatch(/display: block/);
    expect(rule(p, ".health-table td")).toMatch(/display: inline/);
    expect(rule(p, ".health-table td")).toMatch(/font-size: 13px/);
    expect(rule(p, ".health-table td")).toMatch(/color: var\(--ink-dim\)/);
    expect(rule(p, ".health-table td:first-child")).toMatch(/display: block/);
    expect(rule(p, ".health-table td.totp-cell")).toMatch(/display: none/);
    expect(p).not.toContain("attr(data-label)");
  });

  it("a stacked entry says reuse only where reused and breaches only where a scan found some", async () => {
    expect(rule(phone(), ".health-table td.phone-omit")).toMatch(/display: none/);
    openPage().happyDOM.setViewport({ width: 390, height: 844 });
    const { bob } = await family();
    await bob.store.save(null, { type: "login", name: "twin-a", login: { username: "b", password: "pw-tw1" } });
    await bob.store.save(null, { type: "login", name: "twin-b", login: { username: "b", password: "pw-tw1" } });
    const screen = await drawVault(bob);
    await click(buttonNamed(screen.page, "Health"));
    const cells = (name: string) => {
      const row = [...screen.page.querySelectorAll(".health-table tbody tr")].find((r) => r.querySelector("td")?.textContent === name);
      expect(row, `${name}: ${screen.text()}`).toBeDefined();
      const at = (label: string) => row!.querySelector(`td[data-label="${label}"]`) as HTMLElement;
      return { reused: at("Reused"), breaches: at("Breaches") };
    };
    // A login with its own password: no reuse part; the wide table still says "no" in its column.
    expect(cells("bank").reused.classList.contains("phone-omit")).toBe(true);
    expect(cells("bank").reused.textContent).toBe("no");
    // A reused one keeps its reuse part.
    expect(cells("twin-a").reused.classList.contains("phone-omit")).toBe(false);
    expect(cells("twin-a").reused.querySelector(".phone-part")?.textContent).toBe("Also used by 1 other login");
    // No scan has run, so no breach state is known: no breaches part on any row.
    for (const name of ["bank", "twin-a", "twin-b"]) expect(cells(name).breaches.classList.contains("phone-omit"), name).toBe(true);
    // The strength part always stands.
    expect(screen.page.querySelectorAll('.health-table td[data-label="Strength"].phone-omit')).toHaveLength(0);
    // Once a scan has answered none, the wide table says none and the stacked entry adds nothing, as the apps do.
    await click(buttonNamed(screen.page, "Scan for breaches"));
    await settle(40);
    for (const name of ["bank", "twin-a", "twin-b"]) {
      expect(cells(name).breaches.classList.contains("phone-omit"), name).toBe(true);
      expect(cells(name).breaches.textContent, name).toBe("none");
    }
  }, 120_000);

  it("the table names its cells by the words of its own header", () => {
    const health = read("./Health.tsx");
    expect(health).toContain('className="table health-table"');
    for (const label of ["Strength", "Reused", "Breaches"]) expect(health).toContain(`data-label="${label}"`);
    expect(health).toContain('className="totp-cell"');
  });
});

describe("a card's number, hidden", () => {
  it("shows only its last four behind the list's mask, never a run of dots wider than the field", async () => {
    const screen = await drawnAt(390);
    const row = [...screen.page.querySelectorAll("button.item")].find((b) => b.querySelector(".name")?.textContent === "Everyday");
    await click(row!);
    const field = screen.page.querySelector('input[aria-label="Card number"]') as HTMLInputElement;
    expect(field).not.toBeNull();
    expect(field.value).toBe("••4242");
    expect(field.type).toBe("text");
    const show = [...(field.parentElement?.querySelectorAll("button") ?? [])].find((b) => b.textContent === "Show");
    await click(show!);
    await answerShowAsk(screen.page);
    expect((screen.page.querySelector('input[aria-label="Card number"]') as HTMLInputElement).value).toBe("4242 4242 4242 4242");
  }, 120_000);
});

describe("the vault's secondary buttons at phone width", () => {
  it("each takes a full row, at least 44 px high; words wider than the row wrap, centred and balanced, inside it", () => {
    const stack = rule(phone(), ".actions.stack > button");
    expect(stack).toMatch(/width: 100%/);
    expect(stack).toMatch(/min-height: 44px/);
    expect(stack).toMatch(/white-space: normal/);
    expect(stack).not.toMatch(/nowrap/);
    expect(stack).toMatch(/text-align: center/);
    expect(stack).toMatch(/text-wrap: balance/);
    expect(rule(phone(), ".actions.stack")).toMatch(/flex-direction: column/);
    expect(read("./Settings.tsx")).toMatch(/<div className="actions stack">\s*\{onBackup && <button/);
    expect(read("./Vault.tsx")).toMatch(/<div className="actions stack" style=\{\{ marginTop: 6 \}\}>\s*\{!copyOnly && <button/);
  });
});

describe("loading, empty and nothing-matches stand in one place", () => {
  it("the list's busy dial and its line sit in the empty state's centred place, at body size in the dimmed ink", () => {
    expect(read("./Vault.tsx")).toContain('<div className="empty loading" role="status"><Busy>Loading…</Busy></div>');
    const loading = rule(css, ".empty.loading");
    expect(loading).toMatch(/color: var\(--ink-dim\)/);
    expect(loading).toMatch(/font-size: inherit/);
    expect(rule(css, ".empty")).toMatch(/text-align: center/);
  });
});
