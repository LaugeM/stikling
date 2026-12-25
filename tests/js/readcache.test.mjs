import test from "node:test";
import assert from "node:assert/strict";

import { install, importFresh } from "./helpers.mjs";

const READCACHE = "../../src/Stikling.Web/wwwroot/js/readcache.js";

// Channels that hand a message to every other open channel with the same name, like the browser's own
function fakeChannels() {
    const open = new Set();
    globalThis.BroadcastChannel = class {
        constructor(name) {
            this.name = name;
            open.add(this);
        }
        postMessage(data) {
            for (const other of open)
                if (other !== this && other.name === this.name) other.onmessage?.({ data });
        }
        close() { open.delete(this); }
    };
    return open;
}

function fakeDocument() {
    const listeners = new Set();
    Object.assign(globalThis.document, {
        visibilityState: "visible",
        addEventListener: (type, fn) => { if (type === "visibilitychange") listeners.add(fn); },
        removeEventListener: (type, fn) => listeners.delete(fn)
    });
    return listeners;
}

function page() {
    const dropped = [];
    return { dropped, invokeMethodAsync: async (method, store) => { dropped.push([method, store]); } };
}

async function withChannels(run) {
    const original = globalThis.BroadcastChannel;
    try {
        await run();
    } finally {
        globalThis.BroadcastChannel = original;
    }
}

test("a change in one tab drops the store in the other tabs and not in its own", () => withChannels(async () => {
    install();
    fakeDocument();
    fakeChannels();
    const first = await importFresh(READCACHE, "first");
    const second = await importFresh(READCACHE, "second");
    const mine = page(), other = page();
    assert.equal(first.watch(mine), true);
    assert.equal(second.watch(other), true);

    first.changed("plants");
    first.changed(null);

    assert.deepEqual(other.dropped, [["OnChangedElsewhere", "plants"], ["OnChangedElsewhere", null]]);
    assert.deepEqual(mine.dropped, []);
}));

test("a tab that comes back to the front drops everything, and one going away doesn't", () => withChannels(async () => {
    install();
    const listeners = fakeDocument();
    fakeChannels();
    const module = await importFresh(READCACHE, "shown");
    const mine = page();
    module.watch(mine);

    globalThis.document.visibilityState = "hidden";
    for (const listener of listeners) listener();
    assert.deepEqual(mine.dropped, []);

    globalThis.document.visibilityState = "visible";
    for (const listener of listeners) listener();
    assert.deepEqual(mine.dropped, [["OnChangedElsewhere", null]]);
}));

test("a browser that can't tell its tabs apart says so, so nothing is held", () => withChannels(async () => {
    install();
    const listeners = fakeDocument();
    globalThis.BroadcastChannel = undefined;
    const module = await importFresh(READCACHE, "none");

    assert.equal(module.watch(page()), false);
    assert.equal(listeners.size, 0);
    module.changed("plants");
}));

test("removing the copy the tabs have open is told to the others and not to its own", () => withChannels(async () => {
    install();
    fakeDocument();
    const open = fakeChannels();
    const first = await importFresh(READCACHE, "remover");
    const second = await importFresh(READCACHE, "watcher");
    const mine = page(), other = page();
    first.watch(mine);
    second.watch(other);

    first.removed(null);

    assert.deepEqual(other.dropped, [["OnRemovedElsewhere", undefined]]);
    assert.deepEqual(mine.dropped, []);
    assert.equal(open.size, 2);
}));

test("removing another copy is told under its own name", () => withChannels(async () => {
    const id = "0f8fad5b-d9cb-469f-a165-70867728950e";
    install();
    fakeDocument();
    const open = fakeChannels();
    const module = await importFresh(READCACHE, "removes-another");
    const mine = page();
    module.watch(mine);
    const heard = [];
    new BroadcastChannel(`stikling-records-stikling-${id}`).onmessage = event => heard.push(event.data);

    module.removed(id);

    assert.equal(heard.length, 1);
    assert.deepEqual(mine.dropped, []);
    assert.equal(open.size, 2);
}));

test("forget closes the channel and stops listening", () => withChannels(async () => {
    install();
    const listeners = fakeDocument();
    const open = fakeChannels();
    const module = await importFresh(READCACHE, "forget");
    module.watch(page());

    module.forget();

    assert.equal(open.size, 0);
    assert.equal(listeners.size, 0);
}));
