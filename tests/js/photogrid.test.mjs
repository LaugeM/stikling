import test from "node:test";
import assert from "node:assert/strict";

import { importFresh } from "./helpers.mjs";

const PHOTOGRID = "../../src/Stikling.Web/wwwroot/js/photogrid.js";

test("the page hears how many photos fit and how tall a row is, and only when that changes", async t => {
    const originalObserver = globalThis.ResizeObserver;
    const originalStyle = globalThis.getComputedStyle;
    t.after(() => {
        globalThis.ResizeObserver = originalObserver;
        globalThis.getComputedStyle = originalStyle;
    });
    let resized = null;
    let watched = 0;
    globalThis.ResizeObserver = class {
        constructor(update) { resized = update; }
        observe() { watched++; }
        disconnect() { watched--; }
    };
    let style = { gridTemplateColumns: "120px 120px 120px", columnGap: "4px" };
    globalThis.getComputedStyle = () => style;
    const calls = [];
    const { observe, unobserve } = await importFresh(PHOTOGRID, "grid");
    const element = {};

    observe(element, { invokeMethodAsync: (...args) => calls.push(args) });
    resized();
    assert.deepEqual(calls, [["SetGrid", 3, 124]]);

    // A hidden element has no columns to measure
    style = { gridTemplateColumns: "none", columnGap: "normal" };
    resized();
    style = { gridTemplateColumns: "150.5px 150.5px", columnGap: "normal" };
    resized();
    assert.deepEqual(calls, [["SetGrid", 3, 124], ["SetGrid", 2, 150.5]]);

    unobserve(element);
    assert.equal(watched, 0);
});
