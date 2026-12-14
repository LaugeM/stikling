import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import vm from "node:vm";

const template = readFileSync(new URL("../../src/Stikling.Web/wwwroot/index.html", import.meta.url), "utf8");
const source = template.match(/<script id="app-start">([\s\S]*?)<\/script>/)[1];

// Run the actual boot script, with a successful download whenever it adds the Blazor script.
function visit(path, { front = false, reading = false, returning = false } = {}) {
    const calls = [];
    const loading = { hidden: true };
    const button = { addEventListener(name, handler) { this[name] = handler; } };
    const intro = {
        lang: path.startsWith("/da/") ? "da" : "en",
        remove: () => calls.push("remove"),
        querySelector: () => loading,
        querySelectorAll: () => []
    };
    const document = {
        baseURI: "https://stikling.app/",
        documentElement: { dataset: { bsTheme: "light" }, classList: { contains: () => returning, add() {} } },
        getElementById: id => ({ intro: front ? intro : null, "intro-open": button, app: {} })[id],
        querySelector: selector => selector === ".static-page" && reading,
        querySelectorAll: () => [],
        addEventListener() {},
        createElement: () => ({ setAttribute(name, value) { this[name] = value; } }),
        head: {
            appendChild(script) {
                if (!script.src.startsWith("_framework/")) return;
                calls.push("download");
                assert.equal(script.autostart, "false");
                script.onload();
            }
        }
    };
    const window = {
        addEventListener() {},
        stiklingLanguage: {
            stripAddress: () => calls.push("strip")
        }
    };
    const navigator = {
        serviceWorker: { register: (url, options) => calls.push([url, options.updateViaCache]) }
    };
    const Blazor = { start: async () => { calls.push("start"); } };
    const location = new URL(path, document.baseURI);
    class MutationObserver { observe() {} }
    vm.runInNewContext(source, { window, document, navigator, location, URL, MutationObserver, Blazor });
    return { calls, button, loading };
}

const boot = ["download", "strip", "start", ["service-worker.js", "none"]];

test("the front page stays put until Open starts the download", () => {
    for (const path of ["/", "/da/?from=search"]) {
        const { calls, button, loading } = visit(path, { front: true });
        assert.deepEqual(calls, []);
        assert.equal(loading.hidden, true);
        button.click();
        assert.equal(button.hidden, true);
        assert.equal(loading.hidden, false);
        assert.deepEqual(calls, boot);
    }
});

test("reading pages stay static unless the worker already controls the page", () => {
    assert.deepEqual(visit("/da/help", { reading: true }).calls, []);
    assert.deepEqual(visit("/da/help", { reading: true, returning: true }).calls, boot);
});

test("the app shell, cached front page and deep links open immediately", () => {
    for (const path of ["/", "/plants", "/da/settings"]) {
        assert.deepEqual(visit(path).calls, boot);
    }
    for (const path of ["/l/ABC", "/received/abc", "/plants"]) {
        assert.deepEqual(visit(path, { front: true }).calls, ["remove", ...boot]);
    }
    assert.deepEqual(visit("/", { front: true, returning: true }).calls, ["remove", ...boot]);
});
