// The import compares the person's file with the destination vault inside the store, as the native apps do, so the
// plan needs no ask: with no grace open the preview is drawn, no ask is drawn, and the rows already in the vault are
// skipped.
import { act } from "react";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { BOB } from "../vault/fakesyncserver.testkit";
import { showOrCopyAsk } from "./askanswer.testkit";
import { click, closePage } from "./dom.testkit";
import type { DrawnVault } from "./vaultscreen.testkit";
import { GATE, opened, type Opened, winOf } from "./removal.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

async function servePersonalRow(f: Opened): Promise<void> {
  const personal = f.bob.account.personalVaultId!;
  f.server.tamper = (r, _since, userId) =>
    userId === BOB ? { ...r, vaults: [...r.vaults, { vaultId: personal, type: "personal", rev: r.rev, metaBlob: "", createdAt: 0 } as (typeof r.vaults)[number]] } : r;
  await f.screen.bell();
}

async function pick(screen: DrawnVault, input: HTMLInputElement, name: string, text: string): Promise<void> {
  const win = winOf(screen);
  const file = new win.File([text], name, { type: "text/csv" });
  await act(async () => {
    Object.defineProperty(input, "files", { configurable: true, value: [file] });
    input.dispatchEvent(new win.Event("change", { bubbles: true }));
  });
  await screen.bell().catch(() => {});
}

async function choose(screen: DrawnVault, select: HTMLSelectElement, value: string): Promise<void> {
  const win = winOf(screen);
  await act(async () => {
    select.value = value;
    select.dispatchEvent(new win.Event("change", { bubbles: true }));
  });
}

/** Every dialog on the page that asks for a password. */
const passwordDialogs = (screen: DrawnVault): Element[] =>
  [...screen.page.querySelectorAll('[role="dialog"]')].filter((d) => d.querySelector('input[type="password"]') !== null);

const importButton = (screen: DrawnVault): string | undefined =>
  [...screen.page.querySelectorAll("button")].find((b) => b.textContent?.startsWith("Import "))?.textContent ?? undefined;

describe("the import's plan", () => {
  it("the import plans with no grace open and draws no ask", async () => {
    const f = await opened();
    const { screen, old } = f;
    await servePersonalRow(f);
    await click([...screen.page.querySelectorAll("button")].find((b) => b.getAttribute("aria-label") === "Import")!);
    const fileInput = [...screen.page.querySelectorAll("input")].find((i) => i.type === "file" && i.getAttribute("aria-label") !== "Attach files")!;
    // One row is the gate as the shared vault holds it; one is new.
    const csv = `name,url,username,password,note\n${GATE.name},${GATE.login!.uris![0]},${GATE.login!.username},${GATE.login!.password},${GATE.notes}\nImported row,https://row.example.org,row-user,row-pw-61,\n`;
    await pick(screen, fileInput as HTMLInputElement, "browser.csv", csv);
    const drawn = () => ({
      unreadable: screen.text().includes("That file could not be read"),
      askDrawn: showOrCopyAsk(screen.page) !== null || passwordDialogs(screen).length > 0,
      button: importButton(screen),
    });
    // The personal vault holds neither row.
    expect(drawn(), screen.text().slice(0, 900)).toEqual({ unreadable: false, askDrawn: false, button: "Import 2 items" });
    const select = [...screen.page.querySelectorAll("select")].find((s) => [...s.options].some((o) => o.value === old)) as HTMLSelectElement | undefined;
    expect(select, screen.text().slice(0, 900)).toBeDefined();
    await choose(screen, select!, old);
    // The shared vault holds the gate, so only the new row is planned.
    expect(drawn(), screen.text().slice(0, 900)).toEqual({ unreadable: false, askDrawn: false, button: "Import 1 item" });
    await screen.unmount();
  });
});
