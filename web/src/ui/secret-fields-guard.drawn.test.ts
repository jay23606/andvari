// One guard over the web vault's item editor and item detail: it draws every kind of item (a login, a card, a note),
// each item's editor, a new item's editor and each item's detail, before and after every Show, and walks every input and
// text area drawn there. Each one whose name says a kind of secret (the seam's names) or that carries a mark of one (the
// seam's marks) must carry spellcheck "false", autocorrect "off" and autocapitalize "off". So a secret field added later,
// or drawn on a road these tests do not name one by one, fails here too. A field with no such name or mark (the item's
// name, the user name, the website, the cardholder, the expiry, the postal code) is not held to it.
import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { closePage, openPage } from "./dom.testkit";
import {
  bed,
  carriesAll,
  DETAIL_STATES,
  drawState,
  EDITOR_STATES,
  EVERY_STATE,
  fieldsOf,
  isSecret,
  kindOf,
  lacking,
  secretFieldsOf,
  showEvery,
  type View,
} from "./secretFieldsRig.testkit";
import { SECRET_NAMES, type SecretKind } from "./secretFieldsSeam.testkit";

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

describe("the guard: every secret field the editor and the detail draw", () => {
  it("of every kind of item, an item's and a new item's editor and the detail, as drawn and after every Show, carries spellcheck false, autocorrect off and autocapitalize off", async () => {
    const b = await bed();
    const lines: string[] = [];
    const seen = { editor: new Set<string>(), detail: new Set<string>() };
    for (const state of EVERY_STATE) {
      await view?.unmount();
      view = await drawState(b, state);
      const v = view;
      const where = EDITOR_STATES.includes(state) ? seen.editor : seen.detail;
      const walk = (when: string): void => {
        const fields = secretFieldsOf(v.page);
        for (const f of fields) where.add(kindOf(v.page, f) ?? "marked only");
        lines.push(...lacking(v.page, `${v.says}, ${when}`, fields));
      };
      walk("as drawn");
      await showEvery(v);
      walk("after every Show");
    }
    // The walk reached every kind: in the editor all five, in the detail the four it shows (a setup key is not shown there).
    const kinds = Object.keys(SECRET_NAMES) as SecretKind[];
    expect({ editor: kinds.filter((k) => seen.editor.has(k)), detail: kinds.filter((k) => seen.detail.has(k)) }).toEqual({
      editor: ["password", "setupKey", "cardNumber", "securityCode", "notes"],
      detail: ["password", "cardNumber", "securityCode", "notes"],
    });
    expect(DETAIL_STATES.length + EDITOR_STATES.length).toBe(EVERY_STATE.length);
    expect(lines).toEqual([]);
  });
});

describe("controls: the guard's own eyes, on fields planted in a page", () => {
  /** The planted fields, each marked by its data-sample; the page they are in. */
  function planted(): HTMLElement {
    const page = document.createElement("div");
    document.body.appendChild(page);
    page.innerHTML = [
      '<input data-sample="s1" aria-label="Password" type="password">',
      '<input data-sample="s2" aria-label="Password" spellcheck="false" autocorrect="off" autocapitalize="off">',
      '<div class="field"><label for="planted-3">Card number <span>Visa</span></label><input data-sample="s3" id="planted-3"></div>',
      '<div class="field"><label>Notes</label><textarea data-sample="s4" spellcheck="true" autocorrect="off" autocapitalize="off"></textarea></div>',
      '<input data-sample="s5" data-print-secret spellcheck="false" autocorrect="on" autocapitalize="off">',
      '<input data-sample="s6" autocomplete="new-password" spellcheck="false" autocorrect="off" autocapitalize="sentences">',
      '<input data-sample="s7" aria-label="Security code">',
      '<input data-sample="s8" aria-label="One-time code setup key (otpauth:// link or text)" spellcheck="FALSE" autocorrect="OFF" autocapitalize="Off">',
      '<div class="field"><label for="planted-9">Name</label><input data-sample="s9" id="planted-9"></div>',
      '<input data-sample="s10" aria-label="Username">',
      '<input data-sample="s11" aria-label="One-time code" readonly>',
      '<input data-sample="s12" type="file" aria-label="Attach files">',
    ].join("");
    // The seventh carries the three as properties, the way a page sets them on the element itself.
    const s7 = page.querySelector('[data-sample="s7"]') as unknown as Record<string, unknown>;
    s7.spellcheck = false;
    s7.autocorrect = false;
    s7.autocapitalize = "off";
    return page;
  }

  it("counts the five kinds and the marks as secret, and not the plain fields; flags a secret field that lacks any of the three", () => {
    const page = planted();
    const said: Record<string, string> = {};
    for (const f of fieldsOf(page)) {
      const sample = f.getAttribute("data-sample")!;
      said[sample] = isSecret(page, f) ? `${kindOf(page, f) ?? "marked"} ${carriesAll(f) ? "carries" : "lacks"}` : "plain";
    }
    expect(said).toEqual({
      s1: "password lacks",
      s2: "password carries",
      s3: "cardNumber lacks",
      s4: "notes lacks",
      s5: "marked lacks",
      s6: "marked lacks",
      s7: "securityCode carries",
      s8: "setupKey carries",
      s9: "plain",
      s10: "plain",
      s11: "plain",
      s12: "plain",
    });
    expect(lacking(page, "planted", secretFieldsOf(page)).length).toBe(5);
    page.remove();
  });
});
