// For the drawn tests that run the one-time code chips' ticker (popupchips.entry.ts loads this before popup.ts). The
// stand-in document of popupkit.ts finds no element by a selector, so there the ticker never meets a chip. This gives
// the page what the ticker reads, as a browser's DOM does: the document finds the chips (".totp-chip") in the lists and
// the login's view, and each element it makes finds its own parts by their class (".code", ".ring").

type Part = { className?: unknown; children?: Part[]; querySelector?: unknown };

const hasClass = (n: Part, name: string): boolean => String(n.className ?? "").split(/\s+/).includes(name);

/** The elements under [n] that carry the class [name], in order. */
function under(n: Part | null, name: string, out: Part[] = []): Part[] {
  for (const k of n?.children ?? []) {
    if (hasClass(k, name)) out.push(k);
    under(k, name, out);
  }
  return out;
}

/** The class a ".name" selector asks for, or null for any other selector. */
const classOf = (selector: string): string | null => (/^\.[\w-]+$/.test(selector) ? selector.slice(1) : null);

const page = document as unknown as {
  createElement: (tag: string) => Part;
  getElementById: (id: string) => Part | null;
  querySelectorAll: (selector: string) => Part[];
};
const make = page.createElement.bind(page);
page.createElement = (tag: string): Part => {
  const made = make(tag);
  made.querySelector = (selector: string): Part | null => {
    const name = classOf(selector);
    return name === null ? null : (under(made, name)[0] ?? null);
  };
  return made;
};
page.querySelectorAll = (selector: string): Part[] => {
  const name = classOf(selector);
  if (name === null) return [];
  return ["site-list", "all-list", "detail-body"].flatMap((id) => under(page.getElementById(id), name));
};
