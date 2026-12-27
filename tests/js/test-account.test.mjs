import test from "node:test";
import assert from "node:assert/strict";

const values = new Map();
globalThis.localStorage = {
    getItem: key => values.get(key) ?? null,
    setItem: (key, value) => values.set(key, value),
    removeItem: key => values.delete(key),
};
globalThis.window = new EventTarget();
globalThis.location = { origin: "http://localhost:5170" };

const account = await import("../../src/Stikling.Web/wwwroot/js/test-account.js");

const KEY = btoa("a key for test people only, not used anywhere");

function stored(key, newValue) {
    window.dispatchEvent(Object.assign(new Event("storage"), { key, newValue }));
}

test("a test person who signs out in one tab is signed out in the others, as with Clerk", async () => {
    const told = [];
    await account.load("anna", KEY, { invokeMethodAsync: async (method, state) => told.push([method, state.signedIn]) });
    assert.ok(await account.getToken());

    stored("stikling-theme", null);
    stored("stikling-test-signed-in-at", "2026-01-01T00:00:00Z");
    assert.deepEqual(told, []);

    stored("stikling-test-signed-in-at", null);
    assert.deepEqual(told, [["OnChanged", false]]);
    assert.equal(await account.getToken(), null);

    account.forget();
    stored("stikling-test-signed-in-at", null);
    assert.equal(told.length, 1);
});
