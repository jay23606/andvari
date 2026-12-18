// The item editor drawn over the real store and the fake sync server: the editor is opened on a login holding a
// passkey, another device of the same account then replaces or removes that passkey, this browser syncs, and the person
// changes only the user name and presses Save. The stored item then holds the other device's passkey whole (its key not
// blank), or still none; the user name is saved. Where an older client wrote a record with an empty key meanwhile, the
// save drops that dead record and keeps every other field.
import { act, createElement } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "../vault/askanswer.testkit";
import { BOB, type Browser, family, freshDb } from "../vault/fakesyncserver.testkit";
import { openVaultCache } from "../vault/idbcache";
import { BLANK_KEYS, KEY_TWO, P1, P2, SHED, SHED_PW, elsewhere, idOf, names, passkeyIn, shed, storedAtServer } from "../vault/passkey-kept.testkit";
import { closePage, draw, type Drawn, openPage, settle, type } from "./dom.testkit";
import { Editor } from "./Vault";

let screen: Drawn | null = null;
/** The save the editor started last; submit() waits for it to end, so no save outlives the page. */
let saving: Promise<void> | null = null;
beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  openPage();
});
afterEach(async () => {
  saving = null;
  await screen?.unmount();
  screen = null;
  await closePage();
});

/** The editor of [itemId] as the vault screen opens it (the store's editor copy); its save goes through the store. */
function drawEditor(who: Browser, itemId: string): Promise<Drawn> {
  const e = who.store.editItem(itemId)!;
  const onSave = (d: ItemDoc): Promise<void> => {
    const run = who.store.save(itemId, d, [], undefined, e.vaultId).then(() => undefined);
    saving = run;
    return run;
  };
  return draw(createElement(Editor, { initial: e.doc, policy: null, ownsTarget: () => true, onSave, onCancel: () => {}, store: who.store, itemId }));
}

/** The editor's field labelled [label] (its input follows the label inside the field). */
function field(page: HTMLElement, label: string): HTMLInputElement {
  const lab = [...page.querySelectorAll("form label")].find((l) => (l.textContent ?? "").trim() === label);
  const input = lab?.parentElement?.querySelector("input, textarea");
  if (!input) throw new Error(`no field ${label}`);
  return input as HTMLInputElement;
}

async function submit(page: HTMLElement): Promise<void> {
  const form = page.querySelector("form")!;
  await act(async () => {
    form.dispatchEvent(new (form.ownerDocument.defaultView as unknown as { Event: typeof Event }).Event("submit", { bubbles: true, cancelable: true }));
  });
  // The editor may check the form before it calls its save; wait (bounded) for the save to start.
  for (let i = 0; saving === null && i < 200; i++) await settle(1);
  const run = saving as Promise<void> | null;
  saving = null;
  if (!run) throw new Error("the editor started no save");
  let timer: ReturnType<typeof setTimeout> | undefined;
  const ended = await Promise.race([
    run.then(() => true, () => true),
    new Promise<boolean>((done) => {
      timer = setTimeout(() => done(false), 15_000);
    }),
  ]);
  clearTimeout(timer);
  if (!ended) throw new Error("the save did not end within 15 s");
  // The editor's own finally (busy cleared, error shown) runs after the save ends.
  await settle(6);
}

async function opened() {
  freshDb();
  const f = await family(await openVaultCache(BOB));
  const pv = f.bob.account.personalVaultId!;
  await f.bob.store.save(null, shed(P1), [], undefined, pv);
  const id = idOf(f.bob, pv, SHED);
  screen = await drawEditor(f.bob, id);
  return { ...f, pv, id, page: screen.page };
}

describe("the editor saves an unrelated field over a passkey another device changed meanwhile", () => {
  it("replaced: the stored passkey is the other device's, whole, with a key that is not blank", async () => {
    const f = await opened();
    elsewhere(f.server, f.bob, f.pv, f.id, shed(P2));
    await f.bob.store.sync();
    await type(field(f.page, "Username"), "sam.r");
    await submit(f.page);
    await openAskGrace(f.bob.store);
    const here = f.bob.store.openItem(f.id)!.doc;
    const there = storedAtServer(f.server, f.bob, f.id);
    expect({
      passkey: passkeyIn(here),
      passkeyAtServer: passkeyIn(there),
      key: (passkeyIn(there) as Record<string, unknown> | undefined)?.privateKey,
      username: there.login?.username,
    }).toEqual({ passkey: P2, passkeyAtServer: P2, key: KEY_TWO, username: "sam.r" });
  });

  it("an older client wrote a record with an empty key: the save drops it, and every other field is kept", async () => {
    const f = await opened();
    elsewhere(f.server, f.bob, f.pv, f.id, shed(BLANK_KEYS[0]![1](P1)));
    await f.bob.store.sync();
    await type(field(f.page, "Username"), "sam.r");
    await submit(f.page);
    const there = storedAtServer(f.server, f.bob, f.id);
    const login = there.login as Record<string, unknown>;
    await openAskGrace(f.bob.store);
    expect({
      passkeyField: "passkey" in (f.bob.store.openItem(f.id)!.doc.login as Record<string, unknown>),
      passkeyFieldAtServer: "passkey" in login,
      name: there.name,
      username: login.username,
      password: login.password,
      notes: there.notes,
    }).toEqual({ passkeyField: false, passkeyFieldAtServer: false, name: SHED, username: "sam.r", password: SHED_PW, notes: shed().notes });
  });

  it("removed: the login still holds no passkey, and no record of the old one is written back", async () => {
    const f = await opened();
    elsewhere(f.server, f.bob, f.pv, f.id, shed());
    await f.bob.store.sync();
    await type(field(f.page, "Username"), "sam.r");
    await submit(f.page);
    const there = storedAtServer(f.server, f.bob, f.id);
    await openAskGrace(f.bob.store);
    expect({
      passkey: passkeyIn(f.bob.store.openItem(f.id)!.doc),
      passkeyAtServer: passkeyIn(there),
      oldNamed: names(there, P1.credentialId),
      username: there.login?.username,
    }).toEqual({ passkey: undefined, passkeyAtServer: undefined, oldNamed: false, username: "sam.r" });
  });
});
