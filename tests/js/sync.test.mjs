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

test("watch polls every 12 minutes and forget removes all DOM listeners and the timer", async () => {
    const fake = install();
    const windowListeners = new Map();
    const docListeners = new Map();
    const track = (map) => ({
        addEventListener(type, fn) {
            if (!map.has(type)) map.set(type, new Set());
            map.get(type).add(fn);
        },
        removeEventListener(type, fn) {
            map.get(type)?.delete(fn);
        }
    });
    Object.assign(fake.window, track(windowListeners));
    Object.assign(globalThis.document, { visibilityState: "visible", ...track(docListeners) });

    let scheduledMs = null;
    let clearedId = null;
    const origSetInterval = globalThis.setInterval;
    const origClearInterval = globalThis.clearInterval;
    globalThis.setInterval = (fn, ms) => { scheduledMs = ms; return 42; };
    globalThis.clearInterval = (id) => { clearedId = id; };

    try {
        const sync = await importFresh(SYNC, "listeners");
        const calls = [];
        const dotnet = { invokeMethodAsync: (...args) => calls.push(args) };

        sync.watch(dotnet);

        assert.equal(scheduledMs, 12 * 60 * 1000);
        assert.equal(windowListeners.get("online")?.size, 1);
        assert.equal(windowListeners.get("offline")?.size, 1);
        assert.equal(docListeners.get("visibilitychange")?.size, 1);

        sync.forget();

        assert.equal(clearedId, 42);
        assert.equal(windowListeners.get("online")?.size, 0);
        assert.equal(windowListeners.get("offline")?.size, 0);
        assert.equal(docListeners.get("visibilitychange")?.size, 0);

        // Watching again after forget attaches listeners cleanly
        sync.watch(dotnet);
        assert.equal(windowListeners.get("online")?.size, 1);
        assert.equal(windowListeners.get("offline")?.size, 1);
        assert.equal(docListeners.get("visibilitychange")?.size, 1);

        sync.forget();
    } finally {
        globalThis.setInterval = origSetInterval;
        globalThis.clearInterval = origClearInterval;
    }
});
