import test from "node:test";
import assert from "node:assert/strict";

import { install, importFresh } from "./helpers.mjs";

const UPDATE = "../../src/Stikling.Web/wwwroot/js/update.js";

function page(serviceWorker) {
    install();
    globalThis.document.addEventListener = () => {};
    Object.defineProperty(globalThis.navigator, "serviceWorker", { value: serviceWorker, configurable: true });
    const session = new Map();
    globalThis.sessionStorage = {
        getItem: key => session.get(key) ?? null,
        setItem: (key, value) => session.set(key, value),
        removeItem: key => session.delete(key)
    };
}

function registrationWith(waiting = null) {
    return {
        waiting,
        updates: 0,
        listeners: [],
        addEventListener(name) { this.listeners.push(name); },
        async update() { this.updates++; }
    };
}

test("watch waits for a registration that hasn't been made yet", async () => {
    let register;
    page({
        controller: {},
        getRegistration: async () => undefined,
        ready: new Promise(resolve => { register = resolve; }),
        addEventListener() {}
    });
    const { watch } = await importFresh(UPDATE, "late");
    const told = [];
    const watching = watch({ async invokeMethodAsync(...args) { told.push(args); } });
    await new Promise(r => setImmediate(r));

    const reg = registrationWith({});
    register(reg);
    await watching;

    assert.deepEqual(told, [["OnUpdateReady", false]]);
    assert.deepEqual(reg.listeners, ["updatefound"]);
    assert.equal(reg.updates, 1);
});

test("watch stops waiting when no worker ever turns up", async t => {
    t.mock.timers.enable({ apis: ["setTimeout"] });
    page({ getRegistration: async () => undefined, ready: new Promise(() => {}) });
    const { watch } = await importFresh(UPDATE, "never");
    const watching = watch({});
    await new Promise(r => setImmediate(r));
    t.mock.timers.tick(5 * 60 * 1000);
    await watching;
});

test("watch does nothing where there are no service workers", async () => {
    page(undefined);
    const { watch } = await importFresh(UPDATE, "none");
    await watch({});
});
