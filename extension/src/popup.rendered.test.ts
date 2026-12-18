// node --test. What the first rendered run of the popup (headless Chrome, 2026-11-16) found wrong, pinned so it does not
// come back. The run itself lives outside the repository (it drives the release build with a stand-in worker).
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";

const read = (p: string) => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf-8");
const css = read("../popup.css");
const popup = read("./popup.ts");

test("the popup is one column capped at Chrome's 600px, and only the scroll region gives up height", () => {
  // A card notice above the 400px vault pushed the message, Lock and Sign out out of the popup.
  assert.ok(css.includes("body:has(> .pop-head) { display: flex; flex-direction: column; max-height: 600px; }"));
  assert.ok(css.includes("body:has(> .pop-head) > * { flex: none; }"));
  assert.ok(css.includes("body:has(> .pop-head) > .pop-scroll { flex: 0 1 auto; min-height: 0; overflow-y: auto; }"));
  // A long message under the sign-in form takes the decorative hero's room.
  assert.ok(css.includes("body:has(#msg:not([hidden])) #locked .hero { display: none; }"));
  // Scoped to the popup: the options page and the connector window share this file.
  assert.ok(read("../popup.html").includes('<header class="pop-head">'));
  assert.ok(!read("../options.html").includes("pop-head") && !read("../connector.html").includes("pop-head"));
});

/** Every declaration block whose selector list names [selector] exactly, joined (later blocks after earlier ones). */
const declarationsOf = (sheet: string, selector: string): string =>
  [...sheet.replace(/\/\*[\s\S]*?\*\//g, "").matchAll(/([^{}]+)\{([^{}]*)\}/g)]
    .filter((m) => m[1]!.split(",").map((s) => s.replace(/\s+/g, " ").trim()).includes(selector))
    .map((m) => m[2]!)
    .join(";");

test("the scroll region ends where the footer starts: what it cannot fit scrolls inside it, never under the footer", () => {
  // At the browser's tallest popup, notices above the search took the open vault's room. A box that shrinks without
  // clipping lets the rest (the search, the Save in rows) run on below it, where the footer is drawn over it. The
  // scroll region scrolls what it cannot fit, so its bottom is the top of the message strip and the footer.
  const region = declarationsOf(css, "body:has(> .pop-head) > .pop-scroll");
  assert.match(region, /(?:^|;)\s*overflow-y:\s*auto\s*(?:;|$)/, "the region scrolls what it cannot fit");
  assert.ok(!/(?:^|;)\s*overflow(?:-y)?:\s*visible/.test(region), "and never lets it run on under the footer");
  // The footer stays in the column's flow after the region and the message strip: nothing places it over them.
  const html = read("../popup.html");
  const unlockedAt = html.indexOf('\n    <section id="unlocked" class="unlocked" hidden>');
  const regionEnd = html.indexOf('\n    </div>\n', unlockedAt);
  const msgAt = html.indexOf('\n    <div id="msg" class="msg" hidden></div>');
  const footAt = html.indexOf('\n    <footer class="pop-foot">');
  assert.ok(unlockedAt > 0 && regionEnd > unlockedAt && msgAt > regionEnd && footAt > msgAt, "body's children, in this order");
  const foot = declarationsOf(css, ".pop-foot");
  assert.ok(!/(?:^|;)\s*(?:position|inset|top|bottom|z-index)\s*:/.test(foot), "the footer is not positioned");
  // And it has the popup's own background with the hairline on top, so nothing could show through it.
  assert.match(foot, /(?:^|;)\s*background:\s*var\(--bg\)\s*(?:;|$)/);
  assert.match(foot, /(?:^|;)\s*border-top:\s*1px solid var\(--edge\)\s*(?:;|$)/);
  // Both are the popup's existing tokens, in both themes.
  for (const block of [":root", ':root[data-theme="light"]', ':root[data-theme="dark"]']) {
    const tokens = declarationsOf(css, block);
    assert.match(tokens, /--bg:\s*#[0-9a-f]{6}/i, `${block} defines --bg`);
  }
  assert.match(declarationsOf(css, ":root"), /--edge:\s*/, ":root defines --edge");
});

// Every rule of a sheet, one entry per selector of its list, so a rule is found whatever else shares its list.
const safariCss = read("../popup.safari.css");
const splitList = (list: string): string[] => {
  const out: string[] = [];
  let depth = 0;
  let at = 0;
  for (let i = 0; i < list.length; i++) {
    if (list[i] === "(") depth++;
    else if (list[i] === ")") depth--;
    else if (list[i] === "," && depth === 0) { out.push(list.slice(at, i)); at = i + 1; }
  }
  out.push(list.slice(at));
  return out.map((s) => s.replace(/\s+/g, " ").trim()).filter((s) => s !== "");
};
const everyRule = (sheet: string) =>
  [...sheet.replace(/\/\*[\s\S]*?\*\//g, "").matchAll(/([^{}]+)\{([^{}]*)\}/g)].flatMap((m) => splitList(m[1]!).map((sel) => ({ sel, body: m[2]! })));
const valueOf = (body: string, prop: string) => new RegExp(`(?:^|[;\\s])${prop}:\\s*([^;]+?)\\s*(?:;|$)`).exec(body)?.[1];
/** The element a selector styles: its last compound, with what stands inside :has() and :not() left out. */
const subjectOf = (sel: string): string => {
  let s = sel;
  for (let i = 0; i < 4; i++) s = s.replace(/\([^()]*\)/g, "()");
  return s.split(/\s*[>+~]\s*|\s+/).pop() ?? "";
};
const names = (subject: string, tokens: readonly string[]) => tokens.some((t) => new RegExp(`${t.replace(".", "\\.")}(?![\\w-])`).test(subject));
/** How much a rule lets its element shrink in a flex column (undefined: the rule does not say). */
const shrinkOf = (body: string): number | undefined => {
  const own = valueOf(body, "flex-shrink");
  if (own !== undefined) return Number(own);
  const flex = valueOf(body, "flex");
  if (flex === undefined) return undefined;
  if (flex === "none") return 0;
  const parts = flex.split(/\s+/);
  return parts.length >= 2 && /^\d/.test(parts[1]!) ? Number(parts[1]) : 1;
};
const scrollsY = (body: string) => /^(auto|scroll)$/.test(valueOf(body, "overflow-y") ?? valueOf(body, "overflow")?.split(/\s+/).pop() ?? "");
/** The markup inside the scroll region, from its opening tag to the tag that closes it. */
const regionMarkup = (): string => {
  const html = read("../popup.html");
  const open = html.indexOf('<div class="pop-scroll">');
  if (open < 0) return "";
  const tags = /<div\b|<\/div>/g;
  tags.lastIndex = open + 1;
  let depth = 1;
  for (let m = tags.exec(html), n = 0; m && n < 10_000; m = tags.exec(html), n++) {
    depth += m[0] === "</div>" ? -1 : 1;
    if (depth === 0) return html.slice(open, m.index);
  }
  return "";
};
// The blocks that stand between the header and the footer, and the open vault's own.
const blockTokens = [
  ".host-grant-cta", ".update-banner", ".update-quiet", ".must-change-strip", ".grants-waiting",
  ".locked", ".confirm-server", ".detail", ".unlocked", "#unlocked", ".qu-offer", "#qu-offer", "#qu-enroll",
  ".toolbar", ".save-vault", "#save-vault", ".vault-scroll", "#vault-scroll",
] as const;

test("the notices and the open vault's blocks keep their full height: they sit in the one scroll region and never shrink", () => {
  const region = regionMarkup();
  for (const id of ["host-grant-cta", "autofill-grant", "update", "update-quiet", "card-notice", "grants-waiting", "wrong-vault", "timer-notice", "captures-lost", "confirm-server", "locked", "unlocked", "qu-offer", "save-vault", "vault-scroll", "detail"]) {
    assert.ok(region.includes(` id="${id}"`), `${id} is inside the scroll region`);
  }
  for (const out of ['class="pop-head"', 'id="msg"', 'class="pop-foot"']) assert.ok(!region.includes(out), `${out} stays fixed`);
  // Each block in the region and in the open vault is told not to shrink; it is scrolled past instead.
  const rules = everyRule(css);
  assert.ok(rules.some((r) => r.sel === ".pop-scroll > *" && shrinkOf(r.body) === 0), "the region's blocks do not shrink");
  assert.ok(rules.some((r) => r.sel === ".unlocked > *" && shrinkOf(r.body) === 0), "the open vault's blocks do not shrink");
  // And no rule, in either sheet, gives one of them a height of its own, a shrink or a clip.
  for (const [sheet, text] of [["popup.css", css], ["popup.safari.css", safariCss]] as const) {
    for (const r of everyRule(text).filter((x) => names(subjectOf(x.sel), blockTokens))) {
      const shrink = shrinkOf(r.body);
      assert.ok(shrink === undefined || shrink === 0, `${sheet}: ${r.sel} may shrink`);
      assert.equal(valueOf(r.body, "height"), undefined, `${sheet}: ${r.sel} has a height`);
      assert.ok([undefined, "none"].includes(valueOf(r.body, "max-height")), `${sheet}: ${r.sel} has a max-height`);
      assert.ok(!/(?:^|[;\s])overflow(?:-[xy])?:/.test(r.body), `${sheet}: ${r.sel} clips or scrolls on its own`);
    }
  }
});

test("exactly one region scrolls, between the header and the footer; the popup's page itself does not", () => {
  assert.deepEqual(everyRule(css).filter((r) => scrollsY(r.body)).map((r) => r.sel), ["body:has(> .pop-head) > .pop-scroll"]);
  assert.deepEqual(everyRule(safariCss).filter((r) => scrollsY(r.body)).map((r) => r.sel), ["body:has(> .pop-head) > .pop-scroll"]);
  // The region may shrink to nothing, so no other child of the column has to give way or push the page past 600px.
  const column = everyRule(css).filter((r) => r.sel.startsWith("body:has(> .pop-head) > "));
  for (const r of column) {
    if (r.sel === "body:has(> .pop-head) > .pop-scroll") {
      assert.equal(shrinkOf(r.body), 1, "the region gives up height");
      assert.equal(valueOf(r.body, "min-height"), "0", "down to nothing");
    } else {
      assert.ok([undefined, 0].includes(shrinkOf(r.body)), `${r.sel} may shrink`);
      assert.equal(valueOf(r.body, "min-height"), undefined, `${r.sel} holds a minimum height`);
    }
  }
  // In the Safari sheet the page stays still too.
  assert.ok(everyRule(safariCss).some((r) => r.sel === "body" && valueOf(r.body, "overflow") === "hidden"));
});

test("the scroll region is the containing block of what it holds, so a hidden label inside it cannot make the page scroll", () => {
  // A visually hidden label is absolute. With the page as its containing block it was placed outside the region's
  // clip, and the page itself scrolled by its height. A positioned region places it, and clips it, like the rest.
  assert.equal(valueOf(declarationsOf(css, ".visually-hidden"), "position"), "absolute");
  assert.match(regionMarkup(), /class="visually-hidden"/, "a visually hidden label sits inside the region");
  // The last position any rule gives the region: popup.css alone on the desktop, then popup.safari.css in Safari.
  const positionOf = (sheets: readonly string[]) =>
    sheets
      .flatMap((s) => everyRule(s))
      .filter((r) => names(subjectOf(r.sel), [".pop-scroll"]))
      .map((r) => valueOf(r.body, "position"))
      .filter((v) => v !== undefined)
      .pop();
  assert.equal(positionOf([css]), "relative", "the desktop region is positioned");
  assert.equal(positionOf([css, safariCss]), "relative", "the Safari region is positioned");
});

test("the rule holds whatever selector names the open vault or its list, in the Safari sheet too", () => {
  const vault = [".unlocked", "#unlocked", ".vault-scroll", "#vault-scroll"];
  const found: string[] = [];
  for (const [sheet, text] of [["popup.css", css], ["popup.safari.css", safariCss]] as const) {
    for (const r of everyRule(text).filter((x) => names(subjectOf(x.sel), vault))) {
      found.push(r.sel);
      assert.ok(!/(?:^|[;\s])overflow(?:-[xy])?:/.test(r.body), `${sheet}: ${r.sel} clips or scrolls the open vault`);
      assert.ok([undefined, 0].includes(shrinkOf(r.body)), `${sheet}: ${r.sel} lets the open vault shrink`);
      assert.equal(valueOf(r.body, "min-height"), undefined, `${sheet}: ${r.sel} sizes the open vault`);
      assert.ok([undefined, "none"].includes(valueOf(r.body, "max-height")), `${sheet}: ${r.sel} caps the open vault`);
    }
  }
  assert.ok(found.includes(".unlocked") && found.includes(".vault-scroll"), found.join(" | "));
});

test("a card row gives its text the row's width: the buttons stand under it and the destination line wraps", () => {
  // At 360px the buttons kept their room beside the text, so the name, the masked number and where a fill would go all
  // ended in an ellipsis. Only a card row matches these rules; login rows are drawn as before.
  const cardRowSource = popup.slice(popup.indexOf("function cardRow("), popup.indexOf("/** The card details a fill writes"));
  assert.ok(cardRowSource.includes('r.className = "item card";'));
  assert.ok(css.includes(".item.card { flex-wrap: wrap;"));
  assert.ok(css.includes(".item.card .acts { flex: 1 0 100%;"));
  const dest = css.split("\n").find((l) => l.startsWith(".item.card .card-fill-dest")) ?? "";
  assert.ok(dest.includes("white-space: normal;"), dest);
  assert.ok(dest.includes("overflow: visible;"), dest);
  assert.ok(dest.includes("text-overflow: clip;"), dest);
  assert.ok(dest.includes("overflow-wrap: anywhere;"), dest);
  // No rule of the card row matches a login row, and the buttons keep their smallest width and their hover reveal.
  for (const l of css.split("\n").filter((x) => x.startsWith(".item.card"))) assert.ok(!l.includes("#site-list") && !l.includes("#all-list"), l);
  assert.ok(popup.includes('r.className = "item";'), "login rows keep the plain item class");
  assert.ok(css.includes(".acts .fill-btn { min-width: 46px;"));
  assert.ok(css.includes("#all-list .item:focus-within .acts { opacity: 1; pointer-events: auto; }"));
});

// Read from the style sheet's text: each rule is the selector list and its declarations up to the closing brace.
const rules = [...css.replace(/\/\*[\s\S]*?\*\//g, (c) => " ".repeat(c.length)).matchAll(/([^{}@]+)\{([^{}]*)\}/g)].map((m) => ({ at: m.index ?? 0, sel: m[1].trim(), body: m[2] }));
const declOf = (body: string, prop: string) => new RegExp(`(^|[;\\s])${prop}:\\s*([^;]+?)\\s*(;|$)`).exec(body)?.[2];
const opacityOf = (body: string) => declOf(body, "opacity");
const displayOf = (body: string) => declOf(body, "display");
const only = (sel: string) => {
  const found = rules.filter((r) => r.sel === sel);
  assert.equal(found.length, 1, sel);
  return found[0].body;
};
const px = (v: string | undefined) => Number(/^(\d+(?:\.\d+)?)px$/.exec(v ?? "")?.[1] ?? NaN);
// Where a login row's text starts: the tile's width and the row's gap beside it.
const textStart = px(declOf(only(".item .glyph"), "width")) + px(declOf(rules.find((r) => r.sel === ".item")?.body ?? "", "gap"));

test("a card row shows its buttons at rest, and no later rule takes that back", () => {
  const cardActs = only(".item.card .acts");
  assert.equal(displayOf(cardActs), "grid");
  const at = rules.find((r) => r.sel === ".item.card .acts")?.at ?? 0;
  const after = rules.filter((r) => r.at > at && /\.acts/.test(r.sel) && displayOf(r.body) !== undefined && !/#site-list|#all-list|^\.detail/.test(r.sel));
  assert.deepEqual(after.map((r) => r.sel), []);
});

// The rules inside the style sheet's pointer-that-can-hover block, and the sheet without that block.
const hoverBlockRe = /@media \(hover: hover\) \{([\s\S]*?)\n\}/g;
const uncommented = css.replace(/\/\*[\s\S]*?\*\//g, (c) => " ".repeat(c.length));
const hoverOnly = [...uncommented.matchAll(hoverBlockRe)].map((m) => m[1]).join("\n");
const outsideHover = uncommented.replace(hoverBlockRe, "");
const rulesIn = (text: string) => [...text.matchAll(/([^{}@]+)\{([^{}]*)\}/g)].map((m) => ({ sel: m[1].trim(), body: m[2] }));
// A rule that can reach a login row's buttons: not the detail view's, not a card row's.
const loginActs = (sel: string) => /\.acts\b/.test(sel) && !/^\.detail|\.item\.card/.test(sel) && !sel.split(",").every((s) => /^\s*\.detail|\.item\.card/.test(s));

test("a login row's buttons are always laid out: no hover or focus changes their display or visibility", () => {
  // A touch screen's first tap on a row is also its hover. Safari on a phone sends no click for a tap whose hover makes
  // hidden content appear (a display or visibility change), so one tap must change neither.
  assert.equal(displayOf(only(".item .acts")), "flex");
  for (const r of rules.filter((x) => loginActs(x.sel) && /:hover|:focus-within|:focus\b/.test(x.sel))) {
    assert.equal(displayOf(r.body), undefined, r.sel);
    assert.equal(declOf(r.body, "visibility"), undefined, r.sel);
  }
  // At rest no rule takes them out of the layout, except a row with nothing to copy.
  for (const r of rules.filter((x) => loginActs(x.sel) && !/:empty/.test(x.sel))) {
    assert.ok(displayOf(r.body) === undefined || displayOf(r.body) === "flex", r.sel);
    assert.equal(declOf(r.body, "visibility"), undefined, r.sel);
  }
});

test("an All logins row's buttons at rest take no width, are see-through and take no tap or click", () => {
  const acts = only("#all-list .item .acts");
  assert.equal(declOf(acts, "position"), "absolute", "out of the row's flow, so they take no width");
  assert.equal(opacityOf(acts), "0");
  assert.equal(declOf(acts, "pointer-events"), "none", "a tap or click on the row reaches the row, not a hidden button");
  // The only other rules that touch them are the ones that show them.
  for (const r of rules.filter((x) => loginActs(x.sel) && x.sel.includes("#all-list") && x.sel !== "#all-list .item .acts")) {
    assert.ok(/:hover|:focus-within/.test(r.sel), r.sel);
  }
});

test("focus within an All logins row shows its buttons and makes them clickable", () => {
  const shown = only("#all-list .item:focus-within .acts");
  assert.equal(opacityOf(shown), "1");
  assert.equal(declOf(shown, "pointer-events"), "auto");
});

test("only a pointer that can hover shows an All logins row's buttons by resting on the row", () => {
  const inHover = rulesIn(hoverOnly).filter((r) => r.sel === "#all-list .item:hover .acts");
  assert.equal(inHover.length, 1, "the hover reveal sits in @media (hover: hover)");
  assert.equal(opacityOf(inHover[0].body), "1");
  assert.equal(declOf(inHover[0].body, "pointer-events"), "auto");
  // Outside that block no hover rule reaches a login row's buttons, so on a touch screen a tap is only a tap.
  for (const r of rulesIn(outsideHover).filter((x) => loginActs(x.sel))) assert.ok(!/:hover/.test(r.sel), r.sel);
});

test("Tab and Shift+Tab both reach an All logins row's buttons, in the order open, code, buttons", () => {
  // They stay in the focus order: nothing removes them from it at rest, so going back from the next row reaches them
  // as going forward from the row's open control does, and focus within the row shows them (above).
  const rowSource = popup.slice(popup.indexOf("function row(it: MatchItem)"), popup.indexOf("// ---- item detail"));
  assert.ok(rowSource.indexOf("r.append(glyph, body);") < rowSource.indexOf("r.append(totpChip(it.itemId));"));
  assert.ok(rowSource.indexOf("r.append(totpChip(it.itemId));") < rowSource.indexOf("r.append(acts);"));
  assert.ok(!/tabIndex = -1|inert|\.hidden = true|setAttribute\("hidden"/.test(rowSource));
  const btn = popup.slice(popup.indexOf("function actBtn("), popup.indexOf("function flash("));
  assert.ok(btn.includes('document.createElement("button")'));
  assert.ok(!/tabIndex = -1|inert/.test(btn));
  assert.ok(popup.includes('b.setAttribute("aria-label", title);'));
  // A button inside a box that is not laid out is not in the focus order: the box at rest must be laid out.
  for (const sel of [".item .acts", "#all-list .item .acts"]) {
    assert.notEqual(displayOf(only(sel)) ?? "flex", "none", sel);
    assert.equal(declOf(only(sel), "visibility"), undefined, sel);
  }
  for (const r of rules.filter((x) => /\.acts\b/.test(x.sel) && /\.fill-btn|button/.test(x.sel))) {
    assert.notEqual(displayOf(r.body), "none", r.sel);
    assert.equal(declOf(r.body, "visibility"), undefined, r.sel);
  }
});

test("a login row's name and username take the row's whole width beside the tile: the chips give way to a line below", () => {
  assert.equal(textStart, 40);
  const row = only("#site-list .item, #all-list .item");
  assert.equal(declOf(row, "flex-wrap"), "wrap");
  const body = only("#site-list .item .body, #all-list .item .body");
  assert.equal(declOf(body, "flex"), `1 0 calc(100% - ${textStart}px)`, "the text never shrinks below the line beside the tile");
  assert.equal(declOf(body, "min-width"), "0", "a long name or username still ends in an ellipsis inside the row");
  // The first chip after the text, the code or the buttons, starts where the name starts.
  assert.equal(declOf(only("#site-list .item .body + *, #all-list .item .body + .totp-chip"), "margin-left"), `${textStart}px`);
});

test("the This site row shows its code and buttons at all times, on their own line under the name", () => {
  assert.equal(displayOf(only("#site-list .item .acts")), "flex");
  assert.equal(displayOf(only("#site-list .item .acts:empty")), "none", "a row with nothing to copy has no empty line");
});

test("an All logins row's buttons sit over the right end of the row on its own background, so the row keeps its height", () => {
  assert.equal(declOf(only("#all-list .item"), "position"), "relative");
  const acts = only("#all-list .item .acts");
  assert.equal(declOf(acts, "position"), "absolute", "out of the row's flow: showing them changes no height or width");
  assert.equal(declOf(acts, "top"), "0");
  assert.equal(declOf(acts, "bottom"), "0");
  assert.equal(declOf(acts, "right"), declOf(rules.find((r) => r.sel === ".item")?.body ?? "", "padding")?.split(/\s+/)[1]);
  assert.equal(declOf(acts, "background"), declOf(rules.find((r) => r.sel === ".item")?.body ?? "", "background"));
});

test("the password label is never uppercased: it names an email and an origin", () => {
  assert.ok(css.includes("#password-label { text-transform: none;"));
});

test("the first popup preselects neither choice, and its two buttons do not touch", () => {
  assert.ok(!popup.includes("pub.focus()"));
  assert.ok(popup.includes("if (document.activeElement === pub) pub.blur();"));
  assert.ok(css.includes(".confirm-server .primary + .primary { margin-top: 8px; }"));
});

test("the unlocked view's quick-unlock offer and enroll form keep the popup's side margins", () => {
  assert.ok(css.includes("#unlocked > .qu-offer { margin: 10px 16px 2px; }"));
  assert.ok(css.includes("#unlocked > #qu-enroll { margin: 4px 16px 0; }"));
});

test("rendered: at a phone's width the server address takes the whole row, so its placeholder is not cut", () => {
  const opts = read("../options.html");
  const media = opts.slice(opts.indexOf("@media (max-width: 480px) {"));
  assert.ok(media.length > 0 && opts.includes("@media (max-width: 480px) {"));
  assert.ok(/^@media \(max-width: 480px\) \{\s*\.row \{\s*flex-direction: column;\s*align-items: stretch;\s*\}\s*\.row button \{\s*width: 100%;\s*\}/.test(media));
});

test("rendered: in the two stops Forget this server is a whole-width plain button, not focused at open", () => {
  const html = read("../popup.html");
  assert.ok(html.includes('<button id="confirm-server-not-mine" class="ghost confirm-server-forget" type="button">Forget this server</button>'));
  assert.ok(css.includes(".confirm-server .confirm-server-forget { width: 100%;"));
  const stop = popup.slice(popup.indexOf('if (block.kind === "fork" || block.kind === "pin_damaged") {'), popup.indexOf("// `no_server`: the first popup"));
  assert.ok(stop.includes("notMine.hidden = false;") && !stop.includes("notMine.focus()"), "Enter does not forget the server");
});

test("rendered: no ruled strip above the quick-unlock PIN when a message takes the hero's room", () => {
  assert.ok(css.includes("body:has(#msg:not([hidden])) #locked .qu-block { margin-top: 0; padding-top: 0; border-top: 0; }"));
});

test("the quick-unlock offer does not promise to skip a one-time code an account may not have", () => {
  const html = read("../popup.html");
  const offer = html.slice(html.indexOf('<div id="qu-offer"'), html.indexOf('<div class="qu-acts">', html.indexOf('<div id="qu-offer"')));
  // What this is about: the old promise is gone. The offer's own words are not pinned here (they await the owner's).
  assert.ok(!offer.includes("<em>and</em> your one-time code"));
});

test("a quick unlock that opened the vault but could not update its record says so, after the vault is shown", () => {
  const line = 'if (r.notice === "quick_unlock_not_updated") showMsg("info", QUICK_UNLOCK_NOT_UPDATED);';
  for (const lane of ["async function quUnlock(", "async function quBioUnlock("]) {
    const fn = popup.slice(popup.indexOf(lane), popup.indexOf("\n}\n", popup.indexOf(lane)));
    assert.ok(fn.indexOf("await refresh();") > 0 && fn.indexOf(line) > fn.indexOf("await refresh();"), lane);
  }
});

test("a password or one-time-code sign-in that opened the vault says what it could not do, after the vault is shown", () => {
  for (const lane of ["async function unlock(", "async function verifyTotp("]) {
    const fn = popup.slice(popup.indexOf(lane), popup.indexOf("\n}\n", popup.indexOf(lane)));
    assert.ok(fn.indexOf("await refresh();") > 0 && fn.indexOf("showSignInNotice(r.notice);") > fn.indexOf("await refresh();"), lane);
  }
  assert.ok(popup.includes('if (notice === "session_not_saved") showMsg("info", SESSION_NOT_SAVED);'));
});

test("a session the server ended offers no quick unlock (the worker refuses to enroll one)", () => {
  const at = popup.indexOf("showMsg(\"info\", s.serverEndedUnconfirmed ? sessionNotConfirmedNotice(unsaved) : serverEndedNotice(unsaved));");
  assert.ok(at > 0);
  const block = popup.slice(at, at + 400);
  for (const id of ["qu-offer", "qu-enroll", "qu-settings"]) assert.ok(block.includes(`el("${id}").hidden = true;`), id);
});

test("an alarm the browser refused is one line beside the open vault, and none while locked", () => {
  assert.ok(read("../popup.html").includes('<div id="timer-notice" class="must-change-strip grants-waiting" role="status" hidden></div>'));
  assert.ok(popup.includes('const timerLine = s.unlocked ? timerNoticeLine(s.timerNotice) : "";'));
  assert.ok(popup.includes('el("timer-notice").hidden = timerLine === "";'));
});
