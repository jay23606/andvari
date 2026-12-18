// The ask before an attached file is downloaded, drawn over the web vault's own gate: the download has its own title,
// with the 30-second line under it, and the password's Show keeps the show title.
import { createElement } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { ApiClient } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { makeVault, openTab } from "../vault/askgate.testkit";
import type { VaultItem, VaultStore } from "../vault/store";
import { ASK_LINE, ASK_TITLE_DOWNLOAD, ASK_TITLE_SHOW } from "./copy";
import { buttonNamed, buttonsNamed, click, closePage, draw, type Drawn, openPage } from "./dom.testkit";
import { Detail } from "./Vault";

const noop = (): void => {};
function detailOf(item: VaultItem, store: VaultStore) {
  return createElement(Detail, { item, client: {} as ApiClient, store, policy: null, readOnly: true, copyOut: false, moveTargets: [], onUsed: noop, onEdit: noop, onDelete: async () => {}, onMoved: noop, onBack: noop });
}

const dialog = (page: HTMLElement): HTMLElement | null => page.querySelector('[role="dialog"]');

let screen: Drawn | null = null;
beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  openPage();
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  await closePage();
});

describe("the ask before a file is downloaded, web vault", () => {
  it("has its own title and the 30-second line under it", async () => {
    const v = await makeVault();
    const t = await openTab(v);
    screen = await draw(detailOf(t.store.get(v.loginId)!, t.store));
    await click(buttonNamed(screen.page, "Download"));
    const d = dialog(screen.page);
    expect(d?.querySelector("h2")?.textContent).toBe(ASK_TITLE_DOWNLOAD);
    expect(d?.textContent).toContain(ASK_LINE);
  });

  it("the password's Show keeps the show title", async () => {
    const v = await makeVault();
    const t = await openTab(v);
    screen = await draw(detailOf(t.store.get(v.loginId)!, t.store));
    await click(buttonsNamed(screen.page, "Show")[0]!);
    expect(dialog(screen.page)?.querySelector("h2")?.textContent).toBe(ASK_TITLE_SHOW);
  });
});
