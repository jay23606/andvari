import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { Account } from "./account";
import { newBrowser, spoilAskSetting } from "./askGateSeam";
import { ASK_CANARY, AskClocks, type AskRigData, asking, makeVault, openGrace, openTab, settledOf, yes } from "./askgate.testkit";

/**
 * Asking before showing or copying, the setting on the web vault (these cases pin required behaviour; change one only with
 * a written security review): the ask-again setting is kept in this browser only. It reads ON when nothing is kept or what
 * is kept cannot be read; it is never synced, sealed into the account's state or sent to the server, so another browser
 * of the same account reads its own; turning it OFF is asked first, even inside the grace; turning it ON is at once.
 * Nothing a server serves can turn it off (no synced or served document names it: the source scan below).
 */

let clocks: AskClocks;
let v: AskRigData;

beforeAll(async () => {
  await initSodium();
});
beforeEach(async () => {
  clocks = new AskClocks();
  clocks.install();
  v = await makeVault();
});
afterEach(() => {
  clocks.restore();
  vi.restoreAllMocks();
});

describe("the setting is this browser's own", () => {
  it("reads on in a new browser, and on again when what the browser keeps for it cannot be read", async () => {
    const browser = newBrowser();
    expect((await openTab(v, browser)).gate.askAgainOn, "on by default").toBe(true);
    spoilAskSetting(browser, v.account.userId);
    expect((await openTab(v, browser)).gate.askAgainOn, "an unreadable setting reads on (fail closed)").toBe(true);
  });

  it("turning it off is asked first, even inside the grace; a cancel leaves it on; the yes turns it off for this browser only", async () => {
    const browser = newBrowser();
    const tab = await openTab(v, browser);
    await openGrace(tab, v, clocks);
    // Inside the grace: the grace covers shows and copies, never the setting.
    const off = tab.gate.setAskAgain(false);
    const a = asking(tab.gate, "turning the setting off inside the grace");
    expect(a.use).toBe("setting-off");
    expect(a.itemId).toBeNull();
    expect(tab.gate.askAgainOn, "not off before the yes").toBe(true);
    tab.gate.cancelAsk();
    await off;
    expect(tab.gate.askAgainOn, "a cancel leaves it on").toBe(true);
    // Asked again, and this time the yes, watching everything that could carry it off the device.
    const sealedState = vi.spyOn(Account.prototype, "sealAccountState");
    const sealedItem = vi.spyOn(Account.prototype, "sealItem");
    const encrypted = vi.spyOn(Account.prototype, "encryptItem");
    const callsBefore = tab.wire.calls.length;
    const again = tab.gate.setAskAgain(false);
    asking(tab.gate, "turning the setting off");
    expect(await yes(tab.gate, clocks)).toBe("ok");
    await again;
    await settledOf(Promise.resolve());
    expect(tab.gate.askAgainOn, "off after the yes").toBe(false);
    expect(tab.wire.calls.slice(callsBefore), "turning the setting off sent something to the server").toEqual([]);
    expect(sealedState, "turning the setting off wrote the account's synced state").not.toHaveBeenCalled();
    expect(sealedItem).not.toHaveBeenCalled();
    expect(encrypted).not.toHaveBeenCalled();
    // Another tab of this browser reads it off; another browser of the same account reads its own (on).
    expect((await openTab(v, browser)).gate.askAgainOn, "the setting is kept in this browser").toBe(false);
    expect((await openTab(v, newBrowser())).gate.askAgainOn, "the setting reached another browser: it was synced").toBe(true);
    // Turning it on is at once and sends nothing.
    const callsOn = tab.wire.calls.length;
    await tab.gate.setAskAgain(true);
    expect(tab.gate.askAgainOn).toBe(true);
    expect(tab.gate.ask).toBeNull();
    expect(tab.wire.calls.slice(callsOn)).toEqual([]);
    const p = tab.gate.requestSecret(v.loginId, "password", "show");
    expect((await settledOf(p)).done, "turning it on left a grace open").toBe(false);
    tab.gate.cancelAsk();
  });

  it("with the setting off, a show comes at once; a sync after the change sends nothing about it", async () => {
    const tab = await openTab(v);
    const off = tab.gate.setAskAgain(false);
    asking(tab.gate);
    await yes(tab.gate, clocks);
    await off;
    const s = await settledOf(tab.gate.requestSecret(v.loginId, "password", "show"));
    expect(s.done && s.value).toBe(ASK_CANARY.PASSWORD);
    const sealedState = vi.spyOn(Account.prototype, "sealAccountState");
    await tab.store.sync();
    for (const call of sealedState.mock.calls) expect(JSON.stringify(call), "the account's synced state names the setting").not.toMatch(/ask.?again/i);
  });
});

describe("no synced, sent or served document names the setting (green on today's code)", () => {
  const srcDir = fileURLToPath(new URL("..", import.meta.url));
  /**
   * What leaves the browser or comes from the server: the wire and its types, the account's synced state, the server's
   * policy and its clamps, the Settings flows that write to the server.
   */
  const SCANNED = [/^api\//, /^vault\/accountdoc[^/]*\.ts$/, /^vault\/accountstate[^/]*\.ts$/, /^vault\/settingsflow\.ts$/, /^ui\/policyclamp\.ts$/, /^vault\/registration\.ts$/];
  const NAMES = /askAgain|ask_again|askagain|AskAgain|ASK_AGAIN|askBefore|ask_before/;

  function files(dir: string): string[] {
    const out: string[] = [];
    for (const name of readdirSync(dir)) {
      const p = join(dir, name);
      if (statSync(p).isDirectory()) out.push(...files(p));
      else if (/\.tsx?$/.test(name) && !/\.test\.tsx?$|\.testkit\.ts$/.test(name)) out.push(p);
    }
    return out;
  }

  it("the scanned files exist, and none of them names the ask-again setting", () => {
    const scanned = files(srcDir)
      .map((p) => relative(srcDir, p).split("\\").join("/"))
      .filter((rel) => SCANNED.some((r) => r.test(rel)));
    expect(scanned.length, "the scan found the wire and the synced state").toBeGreaterThan(5);
    const naming = scanned.filter((rel) => NAMES.test(readFileSync(join(srcDir, rel), "utf8")));
    expect(naming, "a synced, sent or served document names the ask-again setting").toEqual([]);
  });
});
