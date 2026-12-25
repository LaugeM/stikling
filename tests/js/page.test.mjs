import assert from "node:assert/strict";
import { test } from "node:test";
import { showAlert } from "../../src/Stikling.Web/wwwroot/js/page.js";

test("an alert is shown in the middle of the screen, and one that fills most of it from its top", () => {
    const shown = [];
    let height = 0;
    let focused = 0;
    globalThis.window = { innerHeight: 900, stiklingTheme: { reducedMotion: () => true } };
    globalThis.document = {
        getElementById: id => id === "newer-version" ? {
            getBoundingClientRect: () => ({ height }),
            scrollIntoView: options => shown.push(options.block),
            focus: options => { focused += options.preventScroll ? 1 : 0; }
        } : null
    };

    for (height of [200, 1400])
        showAlert("newer-version");
    showAlert("not-there");

    assert.deepEqual(shown, ["center", "start"]);
    assert.equal(focused, 2);
});
