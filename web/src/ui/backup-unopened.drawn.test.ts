// A backup's done screen says how many items of the chosen vaults this browser can't open: they are in no backup this
// browser makes. The page is drawn over the real store and a fake server; the items are sealed in a format newer than
// this browser reads, as a newer app would seal them.
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { openBackup } from "../export/export";
import { BOB } from "../vault/fakesyncserver.testkit";
import { ITEM_FORMAT_VERSION } from "../vault/account";
import { buttonNamed, click, closePage, settle } from "./dom.testkit";
import { answerExportAsk } from "./exportask.testkit";
import { backupPanel, filesWritten, opened, type Opened } from "./removal.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

const PHRASE = "violet-harbour-quartz-1987-ledger-sunrise";

/** [count] new items of the shared vault, sealed in a format newer than this browser reads, reach bob's store. */
async function newerItems(f: Opened, count: number): Promise<void> {
  const ids = new Set<string>();
  for (let n = 1; n <= count; n++) {
    const name = `Newer ${n}`;
    await f.alice.store.save(null, { type: "login", name, login: { username: "a", password: `pw-${n}` } }, [], undefined, f.old);
    ids.add(f.alice.store.list().find((i) => i.doc.name === name)!.itemId);
  }
  f.server.tamper = (r, _since, userId) =>
    userId === BOB ? { ...r, items: r.items.map((i) => (ids.has(i.itemId) ? { ...i, formatVersion: ITEM_FORMAT_VERSION + 1 } : i)) } : r;
  await f.bob.store.sync();
  expect(f.bob.store.undecryptable().length).toBe(count);
  await f.screen.bell();
}

/** The page's text with its polite live regions taken out (what is drawn), and the text of those regions (what is said). */
function drawnAndSaid(page: HTMLElement): { drawn: string; said: string } {
  const polite = '[aria-live="polite"]';
  const said = [...page.querySelectorAll(polite)].map((r) => r.textContent ?? "").join(" ");
  const copy = page.cloneNode(true) as HTMLElement;
  for (const r of [...copy.querySelectorAll(polite)]) r.remove();
  return { drawn: copy.textContent ?? "", said };
}

/** The backup made from the panel: the done screen's text, drawn and said, and the names of the file's items. */
async function backUp(f: Opened): Promise<{ text: string; drawn: string; said: string; names: string[] }> {
  await backupPanel(f.screen, PHRASE);
  const written = await filesWritten(f.screen, async () => {
    await click(buttonNamed(f.screen.page, "Create encrypted backup"));
    await answerExportAsk(f.screen.page);
    for (let i = 0; i < 80 && !f.screen.text().includes("Done"); i++) await settle(20);
  });
  expect(written.length, f.screen.text().slice(0, 600)).toBe(1);
  const o = await openBackup(PHRASE, new Uint8Array(await written[0]!.arrayBuffer()));
  return { text: f.screen.text(), ...drawnAndSaid(f.screen.page), names: o.payload.items.map((i) => i.doc.name).sort() };
}

async function unopenedCase(count: number, line: string | null): Promise<void> {
  const f = await opened();
  await newerItems(f, count);
  const { text, drawn, said, names } = await backUp(f);
  expect({ gate: names.includes("Garden gate"), newer: names.filter((n) => n.startsWith("Newer")) }).toEqual({ gate: true, newer: [] });
  const saved = drawn.indexOf("Backup saved as " + String.fromCharCode(0x201c));
  expect(saved).toBeGreaterThanOrEqual(0);
  if (line === null) {
    expect(text.includes("Not in the backup")).toBe(false);
  } else {
    expect(drawn.split(line).length - 1, drawn.slice(0, 800)).toBe(1);
    expect(drawn.indexOf(line)).toBeGreaterThan(saved);
    expect(said.split(line).length - 1, said).toBe(1);
  }
  await f.screen.unmount();
}

describe("a backup's done screen counts the items this browser can't open", () => {
  it("one item", async () => {
    await unopenedCase(1, "Not in the backup: 1 item that this browser can't open.");
  }, 120_000);

  it("two items", async () => {
    await unopenedCase(2, "Not in the backup: 2 items that this browser can't open.");
  }, 120_000);

  it("none: nothing more is said", async () => {
    await unopenedCase(0, null);
  }, 120_000);
});
