import { describe, expect, it } from "vitest";
import type { LifecycleNotice } from "../vault/store";
import {
  fill,
  SAVED_OVER_CHANGE_MANY,
  SAVED_OVER_CHANGE_MANY_NO_VAULT,
  SAVED_OVER_CHANGE_ONE,
  SAVED_OVER_CHANGE_ONE_NO_VAULT,
  SAVED_OVER_CHANGE_ONE_NOTHING_NAMED,
  SAVED_OVER_CHANGE_ONE_UNNAMED,
} from "./copy";
import { noticeBody } from "./Vault";

/**
 * A copy kept or moved by andvari whose own save was answered over a change made elsewhere: the save stands, the other
 * value stays in the item's history, and one line says so, in six forms by what can be named.
 */
const notice = (parkedCount: number, vaultName: string, itemName?: string): LifecycleNotice =>
  ({ id: "n", vaultId: "v", vaultName, kind: "saved-over-change", parkedCount, ...(itemName !== undefined ? { itemName } : {}) }) as unknown as LifecycleNotice;

describe("a kept or moved copy saved over a change made elsewhere", () => {
  it("one item: named or not, in a vault with a name to show or not", () => {
    expect(noticeBody(notice(1, "Personal", "Card (conflict 2026-01-03)")).body).toBe(fill(SAVED_OVER_CHANGE_ONE, "Card (conflict 2026-01-03)", "Personal"));
    expect(noticeBody(notice(1, "", "Card")).body).toBe(fill(SAVED_OVER_CHANGE_ONE_NO_VAULT, "Card"));
    expect(noticeBody(notice(1, "Family")).body).toBe(fill(SAVED_OVER_CHANGE_ONE_UNNAMED, "Family"));
    expect(noticeBody(notice(1, "Family", " ")).body).toBe(fill(SAVED_OVER_CHANGE_ONE_UNNAMED, "Family"));
    expect(noticeBody(notice(1, "", "")).body).toBe(SAVED_OVER_CHANGE_ONE_NOTHING_NAMED);
  });

  it("two or more items are counted, in a vault with a name to show or not, and no item is named", () => {
    expect(noticeBody(notice(2, "Family", "Card")).body).toBe(fill(SAVED_OVER_CHANGE_MANY, "2", "Family"));
    expect(noticeBody(notice(3, "")).body).toBe(fill(SAVED_OVER_CHANGE_MANY_NO_VAULT, "3"));
    expect(noticeBody(notice(2, "Family")).warn).toBe(false);
  });
});
