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

test("a second tab cannot start sync while a session-ending action is in progress", async () => {
    install();
    let exclusive;
    Object.defineProperty(globalThis.navigator, "locks", {
        configurable: true,
        value: {
            async request(name, options, work) {
                if (!work) return exclusive = options();
                if (options.mode === "shared") await exclusive;
                return work();
            }
        }
    });
    const first = await importFresh(SYNC, "signing-out");
    const second = await importFresh(SYNC, "syncing");
    await first.beginSessionEnd();
    let ran = false;
    const sync = second.runLocked({ invokeMethodAsync: async () => { ran = true; } }, "RunAsync");
    await new Promise(resolve => setTimeout(resolve, 0));
    assert.equal(ran, false);
    first.endSessionEnd();
    await sync;
    second.forget();
    assert.equal(ran, true);
});
