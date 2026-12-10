import test from "node:test";
import assert from "node:assert/strict";

import { install, importFresh } from "./helpers.mjs";

const SYNC = "../../src/Stikling.Web/wwwroot/js/sync.js";

test("cancelWaiting gives up a wait for another tab's lock without failing", async () => {
    install();
    // A lock another tab never lets go of
    Object.defineProperty(globalThis.navigator, "locks", {
        configurable: true,
        value: {
            request: (name, { signal }) => new Promise((resolve, reject) =>
                signal.addEventListener("abort", () => reject(new DOMException("aborted", "AbortError"))))
        }
    });
    const sync = await importFresh(SYNC, "cancel");
    let ran = false;

    const waiting = sync.runLocked({ invokeMethodAsync: async () => { ran = true; } }, "RunAsync");
    sync.cancelWaiting();
    await waiting;

    assert.equal(ran, false);
});
