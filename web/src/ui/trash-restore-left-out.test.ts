import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { fill, TRASH_RESTORE_FILE_LEFT_OUT, TRASH_RESTORE_FILES_LEFT_OUT, trashRestoreLeftOutText } from "./copy";

/**
 * After a restore from the trash that left files out (the server no longer held them), the Trash view says so, with the
 * item's name and, where more than the one file the item named, how many. Nothing is said when no file was left out.
 * The form is chosen by trashRestoreLeftOutText; the Trash view's restore handler is a component closure, so its use of
 * the store's count is pinned on the source.
 */
const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));
const vaultTsx = readFileSync(here("./Vault.tsx"), "utf8");

describe("the line after a restore from the trash that left files out", () => {
  it("the item named one file and it was left out: the one-file form, with the item's name", () => {
    expect(trashRestoreLeftOutText("Locker", 1, 1)).toBe(fill(TRASH_RESTORE_FILE_LEFT_OUT, "Locker"));
  });

  it("one of two files left out: the counted form, with the item's name and the count", () => {
    expect(trashRestoreLeftOutText("Locker", 2, 1)).toBe(fill(TRASH_RESTORE_FILES_LEFT_OUT, "Locker", "1"));
  });

  it("every one of several files left out: the counted form, with the count", () => {
    expect(trashRestoreLeftOutText("Locker", 3, 3)).toBe(fill(TRASH_RESTORE_FILES_LEFT_OUT, "Locker", "3"));
  });

  it("no file left out: nothing is said", () => {
    expect(trashRestoreLeftOutText("Locker", 2, 0)).toBeNull();
    expect(trashRestoreLeftOutText("Locker", 1, 0)).toBeNull();
    expect(trashRestoreLeftOutText("Locker", 0, 0)).toBeNull();
  });

  it("each form holds the item's name and the counted form the count, filled once", () => {
    const one = trashRestoreLeftOutText("Locker", 1, 1)!;
    const many = trashRestoreLeftOutText("Locker", 4, 2)!;
    expect(one).toContain("“Locker”");
    expect(one).not.toMatch(/\{\d\}/);
    expect(many).toContain("“Locker”");
    expect(many).toContain(" 2 ");
    expect(many).not.toMatch(/\{\d\}/);
  });
});

describe("the Trash view shows the line from the store's count", () => {
  const start = vaultTsx.indexOf("function TrashView(");
  const end = vaultTsx.indexOf("\nfunction ", start + 1);
  const trash = vaultTsx.slice(start, end);

  it("the restore takes the store's count and chooses the line from it and the files the item named", () => {
    expect(start).toBeGreaterThan(-1);
    expect(trash).toContain("const { filesLeftOut } = await store.restoreDeleted(d.itemId, d.vaultId, whole);");
    expect(trash).toContain('setLeftOutLine(trashRestoreLeftOutText(whole.name, whole.attachments?.length ?? 0, filesLeftOut) ?? "");');
  });

  it("the line is drawn only when there is one, and a new restore clears the last", () => {
    expect(trash).toContain("{leftOutLine && <div");
    expect(trash).toContain('role="status">{leftOutLine}</div>}');
    const handler = trash.slice(trash.indexOf("const restore = async"), trash.indexOf("const { filesLeftOut }"));
    expect(handler).toContain('setLeftOutLine("");');
  });
});
