// The ask before a secret is shown or copied, drawn over the stand-in gate: the dialog for show and for copy, a wrong
// answer, the wait, Cancel, the keys, the Settings row and its turn-off ask, and the screens with no gate at all.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { createElement, useState } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ApiClient } from "../api/client";
import { FakeAskDevice, FakeAskGate } from "../vault/askgate-fake.testkit";
import type { AskAnswer, AskGate, AskState, SecretField, SecretUse, VaultItem, VaultStore } from "../vault/store";
import { AskAgainSetting, askWaitLine, liveAskGate } from "./AskAgain";
import { ASK_CANCEL, ASK_CONFIRM, ASK_LINE, ASK_PASSWORD_FIELD, ASK_SETTING_LINE_PASSWORD, ASK_SETTING_ROW, ASK_TITLE_COPY, ASK_TITLE_SETTING_OFF, ASK_TITLE_SHOW, ASK_WAIT, ASK_WAIT_ONE, ASK_WRONG_PASSWORD, fill } from "./copy";
import { buttonNamed, buttonsNamed, click, closePage, draw, type Drawn, drawnWhen, focused, openPage, settle, type } from "./dom.testkit";
import { Detail } from "./Vault";

const MASTER = "pw-a1";
const PW = "pw-b2";
const CARD = "4111111111111111";
const CODE = "737";

const login: VaultItem = { itemId: "i1", vaultId: "v1", rev: 1, updatedAt: 0, formatVersion: 1, doc: { type: "login", name: "bank", login: { username: "a", password: PW } } };
const card: VaultItem = { itemId: "i2", vaultId: "v1", rev: 1, updatedAt: 0, formatVersion: 1, doc: { type: "card", name: "visa", card: { number: CARD, securityCode: CODE } } };

function fields(id: string): Record<string, string> {
  return id === "i1" ? { password: PW } : { cardNumber: CARD, cardCode: CODE };
}

let clock = 1_000_000;
function gateOver(device = new FakeAskDevice()): FakeAskGate {
  return new FakeAskGate({ device, account: "acc", master: MASTER, now: () => clock, reveal: (itemId, field) => fields(itemId)[field] ?? null });
}

/** A store with no gate: the detail opens a hidden value through its opening point at the press. */
const noGate = { openItem: (id: string) => [login, card].find((i) => i.itemId === id) };

const noop = (): void => {};
function detailOf(item: VaultItem, store: unknown, onUsed: () => void = noop) {
  return createElement(Detail, { item, client: {} as ApiClient, store: store as VaultStore, policy: null, readOnly: true, copyOut: false, moveTargets: [], onUsed, onEdit: noop, onDelete: async () => {}, onMoved: noop, onBack: noop });
}
function drawDetail(item: VaultItem, store: unknown, onUsed: () => void = noop): Promise<Drawn> {
  return draw(detailOf(item, store, onUsed));
}

/** Whether the vault screen mounts Detail keyed by its item, read from the screen's source. */
const vaultSource = readFileSync(fileURLToPath(new URL("./Vault.tsx", import.meta.url)), "utf8");
const vaultKeysDetail = /<Detail\s+(?:\/\/[^\n]*\n\s*)*key=\{current\.itemId\}/.test(vaultSource);

/** Details drawn side by side in one root, each in a section of its own key; the test redraws them all or drops some. */
type Shown = { key: string; item: VaultItem }[];
let showNow: (s: Shown) => void = noop;
function Holder({ first, store, onUsed = noop }: { first: Shown; store: unknown; onUsed?: () => void }) {
  const [shown, setShown] = useState(first);
  showNow = (s) => setShown([...s]);
  return createElement("div", null, shown.map((s) => createElement("section", { key: s.key, "data-key": s.key }, detailOf(s.item, store, onUsed))));
}
async function show(s: Shown): Promise<void> {
  const { act } = await import("react");
  await act(async () => showNow(s));
}
const slot = (page: HTMLElement, key: string): HTMLElement => page.querySelector(`section[data-key="${key}"]`) as HTMLElement;

/** A hand-held gate: a request puts its ask on show and waits until the test says yes; the answer is the test's. */
type HandGate = AskGate & { ask: AskState; cancels: number; yes(value: string | null): void };
function handGate(o: { answer?: (g: HandGate) => Promise<AskAnswer>; cancelKeepsWaiting?: boolean; waitUntil?: number } = {}): HandGate {
  let settleRequest: ((v: string | null) => void) | null = null;
  const g: HandGate = {
    ask: null,
    askAgainOn: true,
    notice: null,
    subscribe: () => () => {},
    cancels: 0,
    requestSecret(itemId: string, _field: SecretField, use: SecretUse) {
      g.ask = { use, itemId, wrongTries: 0, waitUntil: o.waitUntil ?? null };
      return new Promise<string | null>((r) => {
        settleRequest = r;
      });
    },
    answerAsk: (_given: string) => (o.answer ? o.answer(g) : Promise.resolve("wrong")),
    cancelAsk() {
      g.cancels++;
      g.ask = null;
      if (!o.cancelKeepsWaiting) settleRequest?.(null);
    },
    setAskAgain: async () => {},
    yes(value) {
      g.ask = null;
      settleRequest?.(value);
    },
  };
  return g;
}

const dialog = (page: HTMLElement): HTMLElement | null => page.querySelector('[role="dialog"]');
const field = (page: HTMLElement): HTMLInputElement => dialog(page)!.querySelector("input") as HTMLInputElement;
const copied: string[] = [];

let screen: Drawn | null = null;
beforeEach(() => {
  openPage();
  copied.length = 0;
  Object.defineProperty(globalThis.navigator, "clipboard", { configurable: true, value: { writeText: async (t: string) => { copied.push(t); } } });
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  await closePage();
});

describe("the ask before showing or copying, web vault", () => {
  it("treats the store's unwired stub, and a store without a gate, as no gate", async () => {
    const { AskGateStub } = await import("../vault/store");
    expect(liveAskGate({ askGate: new AskGateStub() })).toBeNull();
    expect(liveAskGate({} as VaultStore)).toBeNull();
    const g = gateOver();
    expect(liveAskGate({ askGate: g })).toBe(g);
  });

  it("with no gate, Show opens nothing and nothing asks", async () => {
    screen = await drawDetail(login, noGate);
    await click(buttonNamed(screen.page, "Show"));
    expect(dialog(screen.page)).toBeNull();
    expect((screen.page.querySelector('input[aria-label="Password"]') as HTMLInputElement).value).not.toContain(PW);
  });

  it("Show asks with the show title and the 30-second line, and a yes shows the value", async () => {
    const g = gateOver();
    screen = await drawDetail(login, { askGate: g });
    const pwInput = screen.page.querySelector('input[aria-label="Password"]') as HTMLInputElement;
    expect(pwInput.value).not.toContain(PW);
    await click(buttonNamed(screen.page, "Show"));
    const d = dialog(screen.page)!;
    expect(d.getAttribute("aria-modal")).toBe("true");
    expect(d.querySelector("h2")!.textContent).toBe(ASK_TITLE_SHOW);
    expect(d.textContent).toContain(ASK_LINE);
    expect(d.querySelector("label")!.textContent).toBe(ASK_PASSWORD_FIELD);
    const names = [...d.querySelectorAll("button")].map((b) => b.textContent);
    expect(names.indexOf(ASK_CANCEL)).toBeLessThan(names.indexOf(ASK_CONFIRM));
    expect(focused()).toBe(field(screen.page));
    expect(buttonNamed(d, ASK_CONFIRM).disabled).toBe(true);
    await type(field(screen.page), MASTER);
    await click(buttonNamed(d, ASK_CONFIRM));
    expect(dialog(screen.page)).toBeNull();
    expect((screen.page.querySelector('input[aria-label="Password"]') as HTMLInputElement).value).toBe(PW);
  });

  it("Copy asks with the copy title, and a yes copies the value", async () => {
    const g = gateOver();
    screen = await drawDetail(card, { askGate: g });
    await click(buttonsNamed(screen.page, "Copy").at(-1)!);
    expect(dialog(screen.page)!.querySelector("h2")!.textContent).toBe(ASK_TITLE_COPY);
    expect(copied).toEqual([]);
    await type(field(screen.page), MASTER);
    await click(buttonNamed(dialog(screen.page)!, ASK_CONFIRM));
    expect(copied).toEqual([CODE]);
  });

  it("a wrong answer keeps the dialog, says the wrong line out loud, and empties the field", async () => {
    const g = gateOver();
    screen = await drawDetail(login, { askGate: g });
    await click(buttonNamed(screen.page, "Show"));
    await type(field(screen.page), "pw-x9");
    await click(buttonNamed(dialog(screen.page)!, ASK_CONFIRM));
    const d = dialog(screen.page)!;
    expect(d).not.toBeNull();
    expect(d.textContent).toContain(ASK_WRONG_PASSWORD);
    expect(d.querySelector('[aria-live="assertive"]')!.textContent).toBe(ASK_WRONG_PASSWORD);
    expect(field(screen.page).value).toBe("");
    expect(field(screen.page).getAttribute("aria-invalid")).toBe("true");
    expect(d.innerHTML).not.toContain("pw-x9");
  });

  it("Cancel opens nothing and says nothing", async () => {
    const g = gateOver();
    screen = await drawDetail(login, { askGate: g });
    await click(buttonNamed(screen.page, "Show"));
    await type(field(screen.page), "pw-x9");
    await click(buttonNamed(dialog(screen.page)!, ASK_CANCEL));
    expect(dialog(screen.page)).toBeNull();
    expect(g.ask).toBeNull();
    expect(screen.page.textContent).not.toContain(ASK_WRONG_PASSWORD);
    expect(screen.page.innerHTML).not.toContain(PW);
    expect(screen.page.innerHTML).not.toContain("pw-x9");
  });

  it("Escape is Cancel, Tab stays inside the dialog, and the focus goes back after", async () => {
    const g = gateOver();
    screen = await drawDetail(login, { askGate: g });
    const show = buttonNamed(screen.page, "Show");
    show.focus();
    await click(show);
    const d = dialog(screen.page)!;
    const confirm = buttonNamed(d, ASK_CONFIRM);
    await type(field(screen.page), "x");
    confirm.focus();
    await keyOn(confirm, "Tab");
    expect(focused()).toBe(field(screen.page));
    await keyOn(field(screen.page), "Tab", true);
    expect(focused()).toBe(confirm);
    await keyOn(field(screen.page), "Escape");
    expect(dialog(screen.page)).toBeNull();
    expect(g.ask).toBeNull();
    expect(focused()).toBe(show);
  });

  it("a wait shows its line in place of the wrong line and keeps Confirm off until it ends", async () => {
    const waiting = handGate({ waitUntil: Date.now() + 5_000, answer: async () => "wait" });
    screen = await drawDetail(login, { askGate: waiting });
    await click(buttonNamed(screen.page, "Show"));
    const d = dialog(screen.page)!;
    await type(field(screen.page), MASTER);
    expect(d.textContent).toContain(fill(ASK_WAIT, "5"));
    expect(d.textContent).not.toContain(ASK_WRONG_PASSWORD);
    expect(buttonNamed(d, ASK_CONFIRM).disabled).toBe(true);
    expect(askWaitLine(1)).toBe(ASK_WAIT_ONE);
    expect(askWaitLine(12)).toBe(fill(ASK_WAIT, "12"));
  });

  it("the typed password is gone from the field and the dialog after a yes", async () => {
    const g = gateOver();
    screen = await drawDetail(login, { askGate: g });
    await click(buttonNamed(screen.page, "Show"));
    await type(field(screen.page), MASTER);
    await click(buttonNamed(dialog(screen.page)!, ASK_CONFIRM));
    expect(screen.page.innerHTML).not.toContain(MASTER);
    await click(buttonNamed(screen.page, "Hide"));
    await click(buttonNamed(screen.page, "Show"));
    expect(dialog(screen.page)).toBeNull();
  });
});

describe("an ask belongs to the screen that started it, web vault", () => {
  it("leaving an item mid-ask cancels its ask: the next item draws no dialog and a later yes copies nothing", async () => {
    const g = gateOver();
    let used = 0;
    screen = await drawDetail(login, { askGate: g }, () => used++);
    await click(buttonsNamed(screen.page, "Copy").at(-1)!);
    expect(g.ask).not.toBeNull();
    await screen.unmount();
    screen = null;
    expect(g.ask).toBeNull();
    screen = await drawDetail(card, { askGate: g }, () => used++);
    expect(dialog(screen.page)).toBeNull();
    expect(await g.answerAsk(MASTER)).toBe("wrong");
    await settle();
    expect(copied).toEqual([]);
    expect(used).toBe(0);
  });

  it("a host draws only its own ask: the Settings row never draws an item's ask", async () => {
    const g = gateOver();
    const store = { askGate: g } as unknown as VaultStore;
    screen = await drawDetail(login, store);
    await click(buttonsNamed(screen.page, "Copy").at(-1)!);
    const settings = await draw(createElement(AskAgainSetting, { store }));
    try {
      expect(settings.page.querySelector('input[role="switch"]')).not.toBeNull();
      expect(dialog(settings.page)).toBeNull();
      expect(dialog(screen.page)!.querySelector("h2")!.textContent).toBe(ASK_TITLE_COPY);
    } finally {
      await settings.unmount();
    }
  });

  it("a yes that arrives after the item was left copies nothing and records no use", async () => {
    const g = handGate({ cancelKeepsWaiting: true });
    let used = 0;
    screen = await drawDetail(login, { askGate: g }, () => used++);
    await click(buttonsNamed(screen.page, "Copy").at(-1)!);
    expect(dialog(screen.page)).not.toBeNull();
    await screen.unmount();
    screen = null;
    expect(g.cancels).toBe(1);
    g.yes(PW);
    await settle();
    expect(copied).toEqual([]);
    expect(used).toBe(0);
  });

  it("with no gate, Copy of the password and of the card fields copies nothing and nothing asks", async () => {
    let used = 0;
    screen = await drawDetail(login, noGate, () => used++);
    await click(buttonsNamed(screen.page, "Copy").at(-1)!);
    expect(dialog(screen.page)).toBeNull();
    expect(copied).toEqual([]);
    expect(used).toBe(0);
    await screen.unmount();
    screen = await drawDetail(card, noGate);
    const [number, code] = buttonsNamed(screen.page, "Copy");
    await click(number!);
    await click(code!);
    expect(dialog(screen.page)).toBeNull();
    expect(copied).toEqual([]);
  });

  it("Confirm stays off while an answer is being checked", async () => {
    const g = handGate({ answer: () => new Promise<AskAnswer>(() => {}) });
    screen = await drawDetail(login, { askGate: g });
    await click(buttonNamed(screen.page, "Show"));
    await type(field(screen.page), MASTER);
    await click(buttonNamed(dialog(screen.page)!, ASK_CONFIRM));
    await type(field(screen.page), "x");
    expect(field(screen.page).value).toBe("x");
    expect(buttonNamed(dialog(screen.page)!, ASK_CONFIRM).disabled).toBe(true);
  });

  it("the wait is said out loud once, not again as its seconds count down", async () => {
    // The page's clock is held by the test, so the seconds shown depend on the time it moves and not on the machine's pace.
    vi.useFakeTimers({ toFake: ["Date"] });
    try {
      const start = Date.now();
      const g = handGate({
        answer: async (h) => {
          h.ask = { ...h.ask!, waitUntil: Date.now() + 5_000 };
          return "wait";
        },
      });
      screen = await drawDetail(login, { askGate: g });
      await click(buttonNamed(screen.page, "Show"));
      await type(field(screen.page), "pw-x9");
      await click(buttonNamed(dialog(screen.page)!, ASK_CONFIRM));
      const live = dialog(screen.page)!.querySelector('[aria-live="assertive"]')!;
      expect(live.textContent).toBe(fill(ASK_WAIT, "5"));
      vi.setSystemTime(start + 1_300);
      const shown = screen.page;
      await drawnWhen(() => (dialog(shown)!.textContent ?? "").includes(fill(ASK_WAIT, "4")), "the countdown shows 4 seconds");
      expect(dialog(screen.page)!.textContent).toContain(fill(ASK_WAIT, "4"));
      expect(live.textContent).toBe(fill(ASK_WAIT, "5"));
    } finally {
      vi.useRealTimers();
    }
  });

  it("an answer that fails to be checked keeps the dialog as it was, adds no line, and is not left unhandled", async () => {
    const unhandled: unknown[] = [];
    const hear = (e: unknown): void => {
      unhandled.push(e);
    };
    process.on("unhandledRejection", hear);
    try {
      const g = handGate({ answer: async () => Promise.reject(new Error("check failed")) });
      screen = await drawDetail(login, { askGate: g });
      await click(buttonNamed(screen.page, "Show"));
      await type(field(screen.page), MASTER);
      await click(buttonNamed(dialog(screen.page)!, ASK_CONFIRM));
      await settle(5);
      const d = dialog(screen.page)!;
      expect(d).not.toBeNull();
      expect(field(screen.page).disabled).toBe(false);
      expect(field(screen.page).value).toBe("");
      expect(field(screen.page).getAttribute("aria-invalid")).toBeNull();
      expect(d.querySelector(".ask-err")).toBeNull();
      expect(d.querySelector('[aria-live="assertive"]')!.textContent).toBe("");
      expect(d.innerHTML).not.toContain(MASTER);
      expect(unhandled).toEqual([]);
    } finally {
      process.off("unhandledRejection", hear);
    }
  });

  it("after a click on the backdrop, Tab and Escape still stay with the dialog", async () => {
    const g = gateOver();
    screen = await drawDetail(login, { askGate: g });
    await click(buttonNamed(screen.page, "Show"));
    await click(screen.page.querySelector(".ask-backdrop")!);
    (focused() as HTMLElement).blur();
    const body = screen.page.ownerDocument.body;
    expect(focused()).toBe(body);
    await keyOn(body, "Tab");
    expect(focused()).toBe(field(screen.page));
    (focused() as HTMLElement).blur();
    await keyOn(body, "Escape");
    expect(dialog(screen.page)).toBeNull();
    expect(g.ask).toBeNull();
  });

  it("an item switch in the vault's Detail ends the old item's ask: the new item draws none and a later yes copies nothing", async () => {
    const g = gateOver();
    let used = 0;
    const mounted = (item: VaultItem): Shown => [{ key: vaultKeysDetail ? item.itemId : "detail", item }];
    screen = await draw(createElement(Holder, { first: mounted(login), store: { askGate: g }, onUsed: () => used++ }));
    await click(buttonsNamed(screen.page, "Copy").at(-1)!);
    expect(dialog(screen.page)).not.toBeNull();
    await show(mounted(card));
    expect(dialog(screen.page)).toBeNull();
    expect(g.ask).toBeNull();
    expect(await g.answerAsk(MASTER)).toBe("wrong");
    await settle();
    expect(copied).toEqual([]);
    expect(used).toBe(0);
  });

  it("two pages of one item: the older page neither draws nor cancels the newer page's ask while its own request waits", async () => {
    const g = handGate();
    const pair: Shown = [
      { key: "older", item: login },
      { key: "newer", item: login },
    ];
    screen = await draw(createElement(Holder, { first: pair, store: { askGate: g } }));
    await click(buttonsNamed(slot(screen.page, "older"), "Copy").at(-1)!);
    await click(buttonsNamed(slot(screen.page, "newer"), "Copy").at(-1)!);
    await show(pair);
    expect(dialog(slot(screen.page, "older"))).toBeNull();
    expect(dialog(slot(screen.page, "newer"))).not.toBeNull();
    await show(pair.slice(1));
    expect(g.cancels).toBe(0);
    expect(g.ask).not.toBeNull();
    expect(dialog(slot(screen.page, "newer"))).not.toBeNull();
    g.yes(PW);
    await settle();
    expect(copied).toEqual([PW]);
  });

  it("an ask that no page here started is not drawn, even while a request of this page waits", async () => {
    const g = handGate();
    const one: Shown = [{ key: "one", item: login }];
    screen = await draw(createElement(Holder, { first: one, store: { askGate: g } }));
    await click(buttonsNamed(screen.page, "Copy").at(-1)!);
    void g.requestSecret(card.itemId, "cardNumber", "copy");
    await show(one);
    expect(dialog(screen.page)).toBeNull();
  });

  it("Show then Copy: the copy ask is drawn and a yes copies the value", async () => {
    const g = gateOver();
    screen = await drawDetail(login, { askGate: g });
    await click(buttonNamed(screen.page, "Show"));
    await click(buttonsNamed(screen.page, "Copy").at(-1)!);
    expect(dialog(screen.page)!.querySelector("h2")!.textContent).toBe(ASK_TITLE_COPY);
    await type(field(screen.page), MASTER);
    await click(buttonNamed(dialog(screen.page)!, ASK_CONFIRM));
    expect(copied).toEqual([PW]);
  });

  it("once its dialog is gone, an Escape on the page cancels nothing", async () => {
    const g = handGate();
    screen = await drawDetail(login, { askGate: g });
    await click(buttonNamed(screen.page, "Show"));
    expect(dialog(screen.page)).not.toBeNull();
    g.yes(PW);
    await settle();
    expect(dialog(screen.page)).toBeNull();
    await keyOn(screen.page.ownerDocument.body, "Escape");
    expect(g.cancels).toBe(0);
  });
});

describe("the Settings row, web vault", () => {
  it("is not drawn with no gate", async () => {
    screen = await draw(createElement(AskAgainSetting, { store: {} as VaultStore }));
    expect(screen.page.textContent).toBe("");
  });

  it("is a switch with its words, on by default; off goes through the ask; on is at once", async () => {
    const device = new FakeAskDevice();
    const g = gateOver(device);
    screen = await draw(createElement(AskAgainSetting, { store: { askGate: g } as unknown as VaultStore }));
    const sw = screen.page.querySelector('input[role="switch"]') as HTMLInputElement;
    expect(sw.checked).toBe(true);
    expect(screen.page.textContent).toContain(ASK_SETTING_ROW);
    expect(screen.page.textContent).toContain(ASK_SETTING_LINE_PASSWORD);
    await click(sw);
    const d = dialog(screen.page)!;
    expect(d.querySelector("h2")!.textContent).toBe(ASK_TITLE_SETTING_OFF);
    expect(d.textContent).not.toContain(ASK_LINE);
    expect(device.askAgainOn).toBe(true);
    await type(field(screen.page), MASTER);
    await click(buttonNamed(d, ASK_CONFIRM));
    await settle();
    expect(device.askAgainOn).toBe(false);
    expect((screen.page.querySelector('input[role="switch"]') as HTMLInputElement).checked).toBe(false);
    await click(screen.page.querySelector('input[role="switch"]')!);
    expect(dialog(screen.page)).toBeNull();
    expect(device.askAgainOn).toBe(true);
  });
});

/** The style sheet as text, and the declarations of the rule whose selector is exactly `selector` (at any depth). */
const css = readFileSync(fileURLToPath(new URL("./styles.css", import.meta.url)), "utf8");
function cssRule(selector: string, within = css): string {
  const m = new RegExp(`(^|\\n)\\s*${selector.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}\\s*\\{([^}]*)\\}`).exec(within);
  expect(m, `rule "${selector}" is missing from styles.css`).toBeTruthy();
  return m![2]!;
}
/** The text of the at-rule block that starts with `head`, up to its matching closing brace. */
function cssBlock(head: string): string {
  const at = css.indexOf(head);
  expect(at, `block "${head}" is missing from styles.css`).toBeGreaterThanOrEqual(0);
  let depth = 0;
  for (let i = css.indexOf("{", at); i < css.length && i >= 0; i++) {
    if (css[i] === "{") depth++;
    else if (css[i] === "}" && --depth === 0) return css.slice(at, i + 1);
  }
  throw new Error(`block "${head}" never closes`);
}

describe("the dialog's look, web vault", () => {
  it("Cancel then Confirm stand in the dialog's one row of buttons, the quiet one first and the filled one last", async () => {
    screen = await drawDetail(login, { askGate: gateOver() });
    await click(buttonNamed(screen.page, "Show"));
    const row = dialog(screen.page)!.querySelector(".ask-actions")!;
    const buttons = [...row.children] as HTMLButtonElement[];
    expect(buttons.map((b) => b.textContent)).toEqual([ASK_CANCEL, ASK_CONFIRM]);
    expect(buttons[0]!.className).toBe("ghost");
    expect(buttons[1]!.className).toBe("primary");
  });

  it("the row keeps both buttons at their own width at the dialog's end, not a full-width bar", () => {
    const row = cssRule(".ask-panel .ask-actions");
    expect(row).toContain("display: flex");
    expect(row).toContain("justify-content: flex-end");
    const each = cssRule(".ask-panel .ask-actions > button");
    expect(each).toContain("width: auto");
    expect(each).toContain("flex: 0 1 auto");
  });

  it("only when the words do not fit do the buttons stack, both full width, Confirm on top", () => {
    expect(cssRule(".ask-panel form")).toContain("container-type: inline-size");
    const narrow = cssBlock("@container (max-width: ");
    expect(cssRule(".ask-panel .ask-actions", narrow)).toContain("flex-direction: column-reverse");
    expect(cssRule(".ask-panel .ask-actions > button", narrow)).toContain("width: 100%");
    // Wider words than the narrow form expects still never run past the dialog: a wrapped row puts Confirm on top.
    expect(cssRule(".ask-panel .ask-actions")).toContain("flex-wrap: wrap-reverse");
  });

  it("the turn-off dialog leaves about 16 between its title and the field's label", async () => {
    screen = await draw(createElement(AskAgainSetting, { store: { askGate: gateOver() } as unknown as VaultStore }));
    await click(screen.page.querySelector('input[role="switch"]')!);
    const title = dialog(screen.page)!.querySelector("h2")!;
    expect(title.nextElementSibling!.tagName).toBe("FORM");
    expect(cssRule(".ask-panel h2 + form")).toContain("margin-top: 16px");
  });
});

describe("the Settings row's place, web vault", () => {
  const settings = readFileSync(fileURLToPath(new URL("./Settings.tsx", import.meta.url)), "utf8");
  it("stands with the security settings, after the recovery kit's card and above Appearance", () => {
    const kit = settings.indexOf("<RotateKitCard ");
    const row = settings.indexOf("<AskAgainSetting store={store} />");
    const appearance = settings.indexOf("<AppearanceCard />");
    expect(kit).toBeGreaterThan(0);
    expect(row).toBeGreaterThan(kit);
    expect(appearance).toBeGreaterThan(row);
  });

  it("stays outside the cards that need the server, so it works on the offline copy as before", () => {
    const row = settings.indexOf("<AskAgainSetting store={store} />");
    const between = settings.slice(settings.indexOf("<RotateKitCard "), row);
    expect(between).toContain("</fieldset>");
    expect(settings.slice(row, settings.indexOf("<AppearanceCard />"))).not.toContain("<fieldset");
  });
});

async function keyOn(target: Element, key: string, shiftKey = false): Promise<void> {
  const { act } = await import("react");
  await act(async () => {
    target.dispatchEvent(new (window as unknown as { KeyboardEvent: typeof KeyboardEvent }).KeyboardEvent("keydown", { key, shiftKey, bubbles: true, cancelable: true }));
  });
  await settle();
}
