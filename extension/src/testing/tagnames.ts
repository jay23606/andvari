// Drawn tests only (popupkit.ts): each element the page makes knows the tag it was made with, as a browser's does, so a
// test can tell an input or a text area from any other element. Imported before the page's own code (popupwithtags.ts),
// so it is in place before the page makes its first element. Where an element already has a tag name (a real page), it
// is left as it is.
const make = document.createElement.bind(document) as (tag: string, options?: ElementCreationOptions) => unknown;
(document as unknown as { createElement: (tag: string, options?: ElementCreationOptions) => unknown }).createElement = (tag, options) => {
  const made = make(tag, options) as Record<string, unknown>;
  if (!("tagName" in made)) made.tagName = String(tag).toUpperCase();
  return made;
};

export {};
