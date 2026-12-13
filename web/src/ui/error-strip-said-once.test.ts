import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { OfflineCopyBody, type OfflineCopyModel } from "./Settings";

/**
 * The offline copy card's result line: one that says the copy was not removed is drawn in the error strip, which a screen
 * reader says by itself when it appears (role=alert), so the card's polite region does not say it a second time. Every
 * other result is in the info strip and said by that region, as before.
 */
const model: OfflineCopyModel = {
  enabled: true,
  orgDisallowed: false,
  durable: true,
  demoted: false,
  lastSyncAt: 1_720_900_000_000,
  persisted: true,
  usageBytes: 2048,
  queued: 0,
};

const LINE = "the result line of the card";

const render = (noticeKind: "info" | "err"): string =>
  renderToStaticMarkup(
    createElement(OfflineCopyBody, {
      model,
      busy: false,
      notice: LINE,
      noticeKind,
      pendingConfirm: null,
      onToggle: () => {},
      onWipe: () => {},
      onConfirm: () => {},
      onCancelConfirm: () => {},
    }),
  );

const statusText = (html: string): string[] => [...html.matchAll(/<div[^>]*role="status"[^>]*>([^<]*)<\/div>/g)].map((m) => m[1]!);
const alertText = (html: string): string[] => [...html.matchAll(/<div class="msg err" role="alert">([^<]*)<\/div>/g)].map((m) => m[1]!);

describe("the offline copy card says each result once", () => {
  it("a copy not removed: the error strip says it, the polite region does not", () => {
    const html = render("err");
    expect(alertText(html)).toEqual([LINE]);
    expect(statusText(html)).not.toContain(LINE);
  });

  it("any other result: the info strip shows it and the polite region says it", () => {
    const html = render("info");
    expect(alertText(html)).toEqual([]);
    expect(statusText(html)).toContain(LINE);
  });
});
