// The web vault's secret fields turn off the browser's spell checking and correction: every input and text area of the
// item editor and of the item's detail that holds a password, a setup key, a card number, a security code or notes
// carries spellcheck "false", autocorrect "off" and autocapitalize "off". A browser whose cloud spelling service is on
// (an enhanced spell check, an online editor) sends the text of a field it checks to that service; a secret must never
// be among it. Each field is checked hidden and shown (a shown password is a plain text field), held closed and typed
// into, in an item's editor and a new item's. Drawn over the real store; fields found through the seam
// (secretFieldsSeam.testkit.ts); a plain field such as the item's name or the user name is not checked here.
import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { closePage, openPage } from "./dom.testkit";
import {
  bed,
  type Bed,
  CARD,
  drawState,
  fieldOf,
  lacking,
  LOGIN,
  NOTE,
  plainFieldNamed,
  secretFieldsOf,
  show,
  showEvery,
  type State,
  TYPED,
  type View,
} from "./secretFieldsRig.testkit";
import { showPress, type SecretKind } from "./secretFieldsSeam.testkit";

let view: View | null = null;
beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  openPage();
});
afterEach(async () => {
  await view?.unmount();
  view = null;
  await closePage();
});

/** Draws [state]; the view is taken down after the test, or by the next draw. */
async function drawn(b: Bed, state: State): Promise<View> {
  await view?.unmount();
  view = await drawState(b, state);
  return view;
}

/**
 * The [kind] field of each of [states], hidden (as drawn) and, where it has a Show press, shown: the lines of those
 * that lack any of the three. [shownCheck] runs on each shown field first (what Show drew, as the rig expects it).
 */
async function kindIn(kind: SecretKind, states: readonly State[], shownCheck?: (state: State, field: HTMLInputElement | HTMLTextAreaElement) => void): Promise<string[]> {
  const b = await bed();
  const out: string[] = [];
  for (const state of states) {
    const v = await drawn(b, state);
    const hidden = fieldOf(v.page, kind);
    const hasShow = showPress(v.page, hidden) !== null;
    out.push(...lacking(v.page, `${v.says}, ${hasShow ? "hidden" : "as typed"}`, [hidden]));
    if (!hasShow) continue;
    await show(v, hidden);
    const shown = fieldOf(v.page, kind);
    shownCheck?.(state, shown);
    out.push(...lacking(v.page, `${v.says}, shown`, [shown]));
  }
  return out;
}

describe("the item editor's secret fields carry no spell checking and no correction", () => {
  it("a login's password: held closed and shown by Show (a plain text field then), and a new login's, typed and shown", async () => {
    const lines = await kindIn("password", ["login", "plainLogin", "newLogin"], (state, f) => {
      expect((f as HTMLInputElement).type, `${state}: the shown password is a plain text field`).toBe("text");
    });
    expect(lines).toEqual([]);
  });

  it("a login's setup key: held closed and shown, a login's with no key yet, and a new login's as typed (and shown, where it has a Show)", async () => {
    const lines = await kindIn("setupKey", ["login", "plainLogin", "newLogin"], (state, f) => {
      expect((f as HTMLInputElement).type, `${state}: the shown setup key is a plain text field`).toBe("text");
    });
    expect(lines).toEqual([]);
  });

  it("a card's number: held closed and shown, and a new card's as typed (and shown, where it has a Show)", async () => {
    const lines = await kindIn("cardNumber", ["card", "newCard"], (state, f) => {
      expect((f as HTMLInputElement).type, `${state}: the shown card number is a plain text field`).toBe("text");
    });
    expect(lines).toEqual([]);
  });

  it("a card's security code: held closed and shown, and a new card's, typed and shown", async () => {
    const lines = await kindIn("securityCode", ["card", "newCard"], (state, f) => {
      expect((f as HTMLInputElement).type, `${state}: the shown security code is a plain text field`).toBe("text");
    });
    expect(lines).toEqual([]);
  });

  it("notes of a login, a card and a note: held closed and opened by Show, and a new item's and a login's with none, typed", async () => {
    const lines = await kindIn("notes", ["login", "card", "note", "plainLogin", "newLogin", "newCard", "newNote"], (state, f) => {
      expect(f.readOnly, `${state}: the opened notes can be typed into`).toBe(false);
    });
    expect(lines).toEqual([]);
  });
});

describe("the item's detail draws its secrets with none either", () => {
  it("a login's password and notes, a card's number, security code and notes, a note's notes: hidden and after Show", async () => {
    const b = await bed();
    const out: string[] = [];
    const want: Record<string, SecretKind[]> = { loginDetail: ["password", "notes"], cardDetail: ["cardNumber", "securityCode", "notes"], noteDetail: ["notes"] };
    for (const state of ["loginDetail", "cardDetail", "noteDetail"] as const) {
      const v = await drawn(b, state);
      const kinds = want[state]!;
      out.push(...lacking(v.page, `${v.says}, hidden`, kinds.map((k) => fieldOf(v.page, k))));
      await showEvery(v);
      out.push(...lacking(v.page, `${v.says}, shown`, kinds.map((k) => fieldOf(v.page, k))));
    }
    expect(out).toEqual([]);
  });
});

describe("controls: the fields these tests check are drawn where they look, as they say", () => {
  it("each secret field is found once by its name, Show puts the stored value in it in plain text, and the plain fields are drawn beside them", async () => {
    const b = await bed();
    const said: Record<string, string> = {};
    const shownValues = async (state: State, kinds: SecretKind[]): Promise<void> => {
      const v = await drawn(b, state);
      for (const k of kinds) fieldOf(v.page, k);
      await showEvery(v);
      for (const k of kinds) {
        const f = fieldOf(v.page, k);
        said[`${state} ${k}`] = `${f.tagName === "INPUT" ? (f as HTMLInputElement).type : "textarea"} ${f.value}`;
      }
    };
    await shownValues("login", ["password", "setupKey", "notes"]);
    await shownValues("card", ["cardNumber", "securityCode", "notes"]);
    await shownValues("note", ["notes"]);
    await shownValues("loginDetail", ["password", "notes"]);
    await shownValues("cardDetail", ["cardNumber", "securityCode", "notes"]);
    await shownValues("noteDetail", ["notes"]);
    expect(said).toEqual({
      "login password": `text ${LOGIN.login!.password}`,
      "login setupKey": `text ${LOGIN.login!.totp}`,
      "login notes": `textarea ${LOGIN.notes}`,
      "card cardNumber": `text ${CARD.card!.number}`,
      "card securityCode": `text ${CARD.card!.securityCode}`,
      "card notes": `textarea ${CARD.notes}`,
      "note notes": `textarea ${NOTE.notes}`,
      "loginDetail password": `text ${LOGIN.login!.password}`,
      "loginDetail notes": `textarea ${LOGIN.notes}`,
      "cardDetail cardNumber": "text 4242 4242 4242 4242",
      "cardDetail securityCode": `text ${CARD.card!.securityCode}`,
      "cardDetail notes": `textarea ${CARD.notes}`,
      "noteDetail notes": `textarea ${NOTE.notes}`,
    });
    // A new item's secret fields, and a login's empty setup key and notes, are found once each and hold what was typed
    // into them (whether a field is drawn masked or in the clear while typed is not these tests' business).
    const typed: Record<string, string> = {};
    for (const [state, kinds] of [["newLogin", ["password", "setupKey", "notes"]], ["newCard", ["cardNumber", "securityCode", "notes"]], ["newNote", ["notes"]], ["plainLogin", ["setupKey", "notes"]]] as const) {
      const v = await drawn(b, state);
      for (const k of kinds) {
        const f = fieldOf(v.page, k);
        typed[`${state} ${k}`] = `${f.tagName.toLowerCase()} ${f.value}`;
      }
    }
    expect(typed).toEqual({
      "newLogin password": `input ${TYPED.password}`,
      "newLogin setupKey": `input ${TYPED.setupKey}`,
      "newLogin notes": `textarea ${TYPED.notes}`,
      "newCard cardNumber": `input ${TYPED.cardNumber}`,
      "newCard securityCode": `input ${TYPED.securityCode}`,
      "newCard notes": `textarea ${TYPED.notes}`,
      "newNote notes": `textarea ${TYPED.notes}`,
      "plainLogin setupKey": "input ",
      "plainLogin notes": "textarea ",
    });
    // The plain fields are drawn, and are not secret fields.
    const plain: string[] = [];
    for (const [state, names] of [["login", ["Name", "Username", "Website"]], ["card", ["Name", "Cardholder name", "Billing ZIP / postal code"]], ["loginDetail", ["Username"]], ["cardDetail", ["Cardholder", "Expiry", "Billing ZIP / postal code"]]] as const) {
      const v = await drawn(b, state);
      const secret = secretFieldsOf(v.page);
      for (const n of names) plain.push(`${state} ${n}: ${secret.includes(plainFieldNamed(v.page, n)) ? "secret" : "plain"}`);
    }
    expect(plain.filter((l) => !l.endsWith(": plain"))).toEqual([]);
  });
});
