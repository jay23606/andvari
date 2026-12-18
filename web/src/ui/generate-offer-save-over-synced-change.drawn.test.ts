// The generate offer's save (Health's Staleness tab, after a "Wrong password" verdict) over a change another browser made
// to the same login while that save ran: the change syncs into this page after the offer read the login and before the
// store reads the base of the offer's save. The save goes from the revision the offer was drawn from, so the server meets
// the other change as a conflict and neither is lost: the login keeps the offer's new password, and the other browser's
// version stands beside it as one conflict copy. Drawn over a real store on the grading server of
// itemcountercheck.testkit.ts; the other browser's change and this page's sync run in a test-side wrapper of this page's
// store.save, never in the product.
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ItemDoc } from "../api/types";
import { initSodium } from "../crypto/sodium";
import type { Browser } from "../vault/fakesyncserver.testkit";
import { edit, passwordOf } from "../vault/itemcounter.testkit";
import { type CheckRig, checkRig, usernameOf, withLogin } from "../vault/itemcountercheck.testkit";
import { conflictCopyId } from "../vault/store";
import { buttonNamed, buttonsNamed, click, closePage, drawnWhen } from "./dom.testkit";
import { drawScreen, freshProfile, pressGenerateOffer, type Screen } from "./editorLockRig.testkit";
import { GENERATE_OFFER_LABEL } from "./editorLockSeam.testkit";

/** Every password the generator made in this test, in order (the generator itself runs; each value is kept here). */
const made = vi.hoisted(() => [] as string[]);
vi.mock("../crypto/generator", async (real) => {
  const r = await real<typeof import("../crypto/generator")>();
  return {
    ...r,
    generatePassword: (...a: Parameters<typeof r.generatePassword>) => {
      const p = r.generatePassword(...a);
      made.push(p);
      return p;
    },
  };
});

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshProfile();
  made.length = 0;
});
afterEach(() => {
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

const NAME = "Garden gate";
const ITEM: ItemDoc = { type: "login", name: NAME, login: { username: "gate-keeper", password: "pw-g93", uris: ["https://gate.example.org"] } };
/** The user name the other browser writes while this page's offer saves. */
const THEIRS = "keeper-from-the-other-browser";

interface Bed {
  g: CheckRig;
  id: string;
  screen: Screen;
}

/** The other browser adds [ITEM] to the shared vault, this browser takes it in, and this browser's vault screen is drawn. */
async function bed(): Promise<Bed> {
  const g = await checkRig({ withCopy: false });
  g.server.grades = true;
  await g.alice.store.save(null, ITEM, [], undefined, g.shared);
  await g.bob.store.sync();
  const id = g.bob.store.list().find((i) => i.doc.name === NAME)?.itemId;
  if (id === undefined) throw new Error("rig: this browser does not list the login");
  const screen = await drawScreen(g.bob);
  return { g, id, screen };
}

/** Health, its Staleness tab, the check of the login named [name] alone and the verdict "Wrong password": the offer. */
async function toOfferFor(screen: Screen, name: string): Promise<void> {
  await click(buttonNamed(screen.page, "Health"));
  await click(buttonNamed(screen.page, "Staleness"));
  const row = [...screen.page.querySelectorAll("tr")].find((r) => r.querySelector("button.link")?.textContent === name);
  if (row === undefined) throw new Error(`rig: no staleness row named ${name}: ${screen.text()}`);
  await click(buttonNamed(row, "Check"));
  await click(buttonNamed(screen.page, "Wrong password"));
  await drawnWhen(() => buttonsNamed(screen.page, GENERATE_OFFER_LABEL).length === 1, "the offer after a wrong-password verdict");
}

/**
 * At this page's next save of the login: the other browser, synced first, changes the login's user name, and this page
 * syncs that in; then the save goes on. The change so lands after the offer read the login and before the store reads
 * the save's base. [seen]: the user name this page held for the login as its save went on (null while no save of the
 * login came). [theirsClean]: whether the server took the other browser's change with no conflict.
 */
function theirChangeLandsAtTheSave(b: Bed): { seen: () => string | undefined | null; theirsClean: () => boolean } {
  const store = b.g.bob.store;
  const save = store.save.bind(store);
  let seen: string | undefined | null = null;
  let theirsClean = false;
  store.save = async (...args: Parameters<typeof save>) => {
    if (seen === null && args[0] === b.id) {
      await b.g.alice.store.sync();
      await edit(b.g.alice, b.id, (d) => withLogin(d, { username: THEIRS }));
      theirsClean = b.g.server.items.get(b.id)?.conflict === false;
      await store.sync();
      seen = usernameOf(b.g.bob, b.id);
    }
    return save(...args);
  };
  return { seen: () => seen, theirsClean: () => theirsClean };
}

/** Every row [who] lists that was not listed before the offer: whether it is a conflict copy of the login, and its user name. */
async function newRows(who: Browser, b: Bed, before: ReadonlySet<string>): Promise<{ copyOfTheLogin: boolean; username: string | undefined }[]> {
  const copies = new Set<string>();
  for (let rev = 1; rev <= b.g.server.rev; rev++) copies.add(await conflictCopyId(b.id, rev));
  return who.store
    .list()
    .filter((i) => !before.has(i.itemId))
    .map((i) => ({ copyOfTheLogin: copies.has(i.itemId), username: i.doc.login?.username }));
}

describe("the generate offer's save over a change another browser made to the login while that save ran", () => {
  it("goes from the revision the offer was drawn from: the login keeps the new password, the other change stands beside it as one conflict copy", async () => {
    const b = await bed();
    await toOfferFor(b.screen, NAME);
    const browsers = [["this browser", b.g.bob], ["the other browser", b.g.alice]] as const;
    const before = new Map(browsers.map(([, w]) => [w, new Set(w.store.list().map((i) => i.itemId))]));
    const hook = theirChangeLandsAtTheSave(b);
    await pressGenerateOffer(b.screen);
    expect(hook.theirsClean(), "rig: the server took the other browser's change with no conflict").toBe(true);
    expect(hook.seen(), "rig: the other browser's change reached this page as the offer's save went on").toBe(THEIRS);
    await b.g.bob.store.sync();
    await b.g.alice.store.sync();
    for (const [who, w] of browsers) {
      expect(await newRows(w, b, before.get(w)!), `${who}: the other browser's change is kept beside the login as one conflict copy, and nothing else`).toEqual([
        { copyOfTheLogin: true, username: THEIRS },
      ]);
      const pw = passwordOf(w, b.id);
      expect(pw !== undefined && made.includes(pw), `${who}: the login keeps the offer's new password`).toBe(true);
    }
  });
});
