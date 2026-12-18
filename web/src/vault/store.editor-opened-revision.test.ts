// The vault's editor saves the copy of an item it made as it opened. A change another browser of the account made to the
// item meanwhile, which reached this browser by a sync, must not be reverted by that save without a word: the save goes
// from the revision the editor opened on, so the change meets the conflict handling, and neither version is lost (the
// item, or a conflict copy the person can see, holds each). With no change meanwhile the save is a plain save. Driven
// through the real VaultStore in two browsers of one account, over a fake server that grades a put by its base revision.
import { describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import { randomBytes } from "../crypto/provider";
import { editorCopy, newFile, twoBrowsers, typedInto } from "./openedRevisionRig.testkit";
import { openEditor, saveEdit, sentBase } from "./openedRevisionSeam.testkit";

const BANK: ItemDoc = { type: "login", name: "Bank", login: { username: "ana", password: "pw-old1", uris: ["https://bank.example.com"] } };
const THEIR_USERNAME = "ana@example.com";
const THEIR_PASSWORD = "pw-new2";
const MY_NAME = "Bank at home";

/** The other browser's change to the login: a new user name and a new password, typed into its editor. */
const theirChange = (d: ItemDoc): ItemDoc => typedInto({ ...d, login: { ...d.login, username: THEIR_USERNAME, password: THEIR_PASSWORD } }, "password");

describe("an editor's save over a change another browser made meanwhile", () => {
  it("keeps the other browser's change beside the edit, in both browsers, and the person is told", async () => {
    const rig = await twoBrowsers();
    const id = await rig.add(BANK);
    const atOpen = rig.revOf(id);
    const opened = openEditor(rig.here.store, id);
    const form = editorCopy(opened);

    await rig.otherEdits(id, theirChange);
    await rig.here.store.sync();
    expect(rig.here.store.openItem(id)?.doc.login?.username, "rig: the other browser's change reached this browser before the save").toBe(THEIR_USERNAME);
    expect(rig.revOf(id)).toBeGreaterThan(atOpen);

    await saveEdit(rig.here.store, opened, { ...form, name: MY_NAME });
    await rig.settle();

    await rig.expectNeitherLost(id, "the other browser's user name", (v) => v.username === THEIR_USERNAME, "the name saved here", (v) => v.name === MY_NAME);
    await rig.expectNeitherLost(id, "the other browser's password", (v) => v.password === THEIR_PASSWORD, "the name saved here", (v) => v.name === MY_NAME);
  });

  it("with no change meanwhile, the same save is a plain save: no copy, nothing told", async () => {
    const rig = await twoBrowsers();
    const id = await rig.add(BANK);
    const opened = openEditor(rig.here.store, id);
    const form = editorCopy(opened);

    await saveEdit(rig.here.store, opened, { ...form, name: MY_NAME });
    await rig.settle();

    await rig.expectPlainSave(id, "the name saved here, the user name and the password it had", (v) => v.name === MY_NAME && v.username === "ana" && v.password === "pw-old1");
  });

  it("the put goes from the revision the editor opened on, not the one held at the save", async () => {
    const rig = await twoBrowsers();
    const id = await rig.add(BANK);
    const atOpen = rig.revOf(id);
    const opened = openEditor(rig.here.store, id);
    const form = editorCopy(opened);

    await rig.otherEdits(id, theirChange);
    await rig.here.store.sync();
    const heldAtSave = rig.revOf(id);
    expect(rig.here.store.get(id)?.rev, "rig: this browser holds the other browser's change before the save").toBe(heldAtSave);
    expect(heldAtSave).toBeGreaterThan(atOpen);

    const from = rig.server.received.length;
    await saveEdit(rig.here.store, opened, { ...form, name: MY_NAME });
    expect(sentBase(rig.server.received.slice(from), id), `the put goes from the revision opened (${atOpen}), not the one held at the save (${heldAtSave})`).toBe(atOpen);

    await rig.settle();
    await rig.expectNeitherLost(id, "the other browser's user name", (v) => v.username === THEIR_USERNAME, "the name saved here", (v) => v.name === MY_NAME);
  });

  it("with no change meanwhile, the put goes from the revision the editor opened on", async () => {
    const rig = await twoBrowsers();
    const id = await rig.add(BANK);
    const atOpen = rig.revOf(id);
    const opened = openEditor(rig.here.store, id);
    const form = editorCopy(opened);

    const from = rig.server.received.length;
    await saveEdit(rig.here.store, opened, { ...form, name: MY_NAME });
    expect(sentBase(rig.server.received.slice(from), id)).toBe(atOpen);
  });

  it("a file the other browser added meanwhile is not dropped by the save", async () => {
    const rig = await twoBrowsers();
    const id = await rig.add(BANK);
    const atOpen = rig.revOf(id);
    const opened = openEditor(rig.here.store, id);
    const form = editorCopy(opened);

    const bytes = randomBytes(64);
    await rig.otherEdits(id, (d) => d, [newFile("receipt.txt", bytes)]);
    await rig.here.store.sync();
    expect(rig.here.store.get(id)?.doc.attachments?.map((a) => a.name), "rig: the other browser's file reached this browser before the save").toEqual(["receipt.txt"]);
    expect(rig.revOf(id)).toBeGreaterThan(atOpen);

    await saveEdit(rig.here.store, opened, { ...form, name: MY_NAME });
    await rig.settle();

    for (const [who, b] of [["this browser", rig.here], ["the other browser", rig.other]] as const) {
      const files = await rig.filesNamed(b.store, id, "receipt.txt");
      expect(files.length, `${who}: the other browser's file is still on the item or on a copy it lists: ${JSON.stringify(await rig.seen(b.store, id))}`).toBeGreaterThan(0);
      for (const f of files) expect(f, `${who}: the file reads back as it was added`).toEqual(bytes);
    }
    await rig.expectNeitherLost(id, "the version with the other browser's file", (v) => v.files.includes("receipt.txt"), "the name saved here", (v) => v.name === MY_NAME);
  });
});
