import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import vm from "node:vm";

const template = readFileSync(new URL("../../src/Stikling.Web/wwwroot/index.html", import.meta.url), "utf8");

function inlineScript(id) {
    const match = template.match(new RegExp(`<script id="${id}">([\\s\\S]*?)<\\/script>`));
    assert.ok(match, `index.html has a <script id="${id}">`);
    return match[1];
}

const visitMode = inlineScript("visit-mode");
const appStart = inlineScript("app-start");

// Run the early visit check and the startup script in the same page.
function visit(path, {
    front = false, reading = false,
    returning = false, controlled = false, standalone = false,
    storage = true, start = "resolves", fetch = null
} = {}) {
    const calls = [];
    const classes = new Set();
    const loading = { hidden: true, focusCalls: [], focus(options) { this.focusCalls.push(options); } };
    const button = { addEventListener(name, handler) { this[name] = handler; } };
    const intro = {
        lang: path.startsWith("/da/") ? "da" : "en",
        remove: () => calls.push("remove"),
        querySelector: () => loading,
        querySelectorAll: () => []
    };
    const document = {
        baseURI: "https://stikling.app/",
        hidden: false,
        documentElement: {
            dataset: { bsTheme: "light" },
            classList: {
                contains: name => classes.has(name),
                add(...names) { names.forEach(name => classes.add(name)); }
            }
        },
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
    const matchMedia = query => ({ matches: standalone && query === "(display-mode: standalone)" });
    const window = {
        addEventListener() {},
        matchMedia,
        stiklingLanguage: { opening: () => calls.push("opening"), stripAddress: () => calls.push("strip") }
    };
    const navigator = {
        serviceWorker: {
            controller: controlled ? {} : null,
            register: (url, options) => calls.push([url, options.updateViaCache])
        }
    };
    function store(values) {
        return {
            getItem: key => values.get(key) ?? null,
            setItem: (key, value) => values.set(key, value),
            removeItem: key => values.delete(key)
        };
    }
    const opened = new Map(returning ? [["stikling-opened", "1"]] : []);
    const blocked = () => { throw new Error("storage is blocked"); };
    const localStorage = storage ? store(opened) : { getItem: blocked, setItem: blocked };
    const sessionStorage = store(new Map());
    const history = {
        state: { entry: 7 },
        urls: [],
        replaceState(state, title, url) {
            this.state = state;
            this.urls.push(url);
            calls.push("replace");
        }
    };
    const location = new URL(path, document.baseURI);
    location.reload = () => calls.push("reload");
    let startOptions = null;
    const Blazor = {
        start(options) {
            calls.push("start");
            startOptions = options;
            if (start === "fails") return Promise.reject(new Error("Failed to start platform."));
            return start === "hangs" ? new Promise(() => {}) : Promise.resolve();
        }
    };
    const context = vm.createContext({
        window, document, navigator, location, history, localStorage, sessionStorage,
        Blazor, URL, matchMedia, MutationObserver: class { observe() {} }, setTimeout: handler => { handler(); return 0; }, fetch
    });
    vm.runInContext(visitMode, context);
    vm.runInContext(appStart, context);
    return { calls, button, loading, history, opened, startOptions: () => startOptions };
}

const bootBeforeStart = ["opening", "download", "strip", "start"];
const boot = [...bootBeforeStart, ["service-worker.js", "none"]];

test("the front page stays put until Open starts the download", async () => {
    for (const path of ["/", "/da/?from=search"]) {
        const { calls, button, loading, opened } = visit(path, { front: true });
        assert.deepEqual(calls, []);
        assert.equal(loading.hidden, true);
        assert.equal(opened.size, 0);

        button.click();
        assert.equal(button.hidden, true);
        assert.equal(loading.hidden, false);
        assert.equal(loading.focusCalls.length, 1);
        assert.equal(loading.focusCalls[0].preventScroll, true);
        assert.deepEqual(calls, bootBeforeStart);

        await Promise.resolve();
        assert.deepEqual(calls, boot);
        assert.equal(opened.get("stikling-opened"), "1");
    }
});

test("a page the worker controls, an installed app or the stored flag all open at once", async () => {
    for (const signals of [{ controlled: true }, { standalone: true }, { returning: true }]) {
        const reading = visit("/da/help", { reading: true, ...signals });
        const front = visit("/", { front: true, ...signals });
        await Promise.resolve();
        assert.deepEqual(reading.calls, boot);
        assert.deepEqual(front.calls, ["remove", ...boot]);
    }
});

test("reading pages and the front page stay static on a first visit, even with no usable storage", async () => {
    assert.deepEqual(visit("/da/help", { reading: true }).calls, []);
    assert.deepEqual(visit("/da/help", { reading: true, storage: false }).calls, []);
    assert.deepEqual(visit("/", { front: true, storage: false }).calls, []);
    // The flag can't be read, but the worker still says the app has been opened here
    const controlled = visit("/da/help", { reading: true, controlled: true, storage: false });
    await Promise.resolve();
    assert.deepEqual(controlled.calls, boot);
});

test("the app shell, cached front page and deep links open immediately", async () => {
    for (const path of ["/", "/plants", "/da/settings"]) {
        const run = visit(path);
        await Promise.resolve();
        assert.deepEqual(run.calls, boot);
    }
    for (const path of ["/l/ABC", "/received/abc", "/plants"]) {
        const run = visit(path, { front: true });
        await Promise.resolve();
        assert.deepEqual(run.calls, ["remove", ...boot]);
    }
});

test("#open opens the app at once, even on a first visit with no stored flag", async () => {
    for (const path of ["/#open", "/da/#open"]) {
        const { calls, opened } = visit(path, { front: true });
        assert.deepEqual(calls, ["remove", ...bootBeforeStart]);
        assert.equal(opened.size, 0);

        await Promise.resolve();
        assert.deepEqual(calls, ["remove", ...boot]);
        assert.equal(opened.get("stikling-opened"), "1");
    }
});

test("the flag and service worker registration wait until the app has started", async () => {
    const { calls, button, opened } = visit("/", { front: true, start: "hangs" });
    button.click();
    await Promise.resolve();
    assert.deepEqual(calls, bootBeforeStart);
    assert.equal(opened.size, 0);
});

test("a failed boot reloads the front page into #open, and a deep link keeps its own address", async () => {
    const front = visit("/", { front: true, start: "fails" });
    front.button.click();
    await Promise.resolve();
    // Open is marked in the address first, so the reload goes straight into the app
    assert.deepEqual(front.history.urls, ["/#open"]);
    assert.deepEqual(front.calls.slice(-2), ["replace", "reload"]);
    assert.equal(front.opened.size, 0);

    const danish = visit("/da/?from=search#open", { front: true, start: "fails" });
    await Promise.resolve();
    assert.deepEqual(danish.history.urls, ["/da/?from=search#open"]);

    for (const path of ["/l/ABC", "/da/settings"]) {
        const deep = visit(path, { start: "fails" });
        await Promise.resolve();
        assert.deepEqual(deep.history.urls, []);
        assert.equal(deep.calls.at(-1), "reload");
    }
});

test("a framework file that fails to download is fetched once more, with its integrity check", async () => {
    const seen = [];
    const answers = [{ ok: false, status: 503 }, { ok: true, status: 200 }];
    const fetch = (uri, options) => { seen.push([uri, options]); return Promise.resolve(answers.shift()); };
    const { startOptions } = visit("/", { fetch });
    const load = startOptions().loadBootResource;

    const response = await load("dotnetwasm", "dotnet.native.wasm", "_framework/dotnet.native.wasm", "sha256-abc");
    assert.equal(response.status, 200);
    assert.equal(seen.length, 2);
    assert.equal(seen[1][1].integrity, "sha256-abc");
    assert.equal(seen[1][1].cache, "no-cache");
    assert.equal(load("dotnetjs", "dotnet.js", "_framework/dotnet.js", ""), undefined);
});

test("a framework file that fails twice is handed back, so the start still fails", async () => {
    let count = 0;
    const fetch = () => { count++; return Promise.resolve({ ok: false, status: 503 }); };
    const { startOptions } = visit("/", { fetch });

    const response = await startOptions().loadBootResource("assembly", "A.dll", "_framework/A.dll", "sha256-abc");
    assert.equal(response.status, 503);
    assert.equal(count, 2);

    const broken = visit("/", { fetch: () => Promise.reject(new TypeError("offline")) });
    await assert.rejects(broken.startOptions().loadBootResource("pdb", "A.pdb", "_framework/A.pdb", ""), /offline/);
});

test("fingerprinted framework files use the browser cache on the first try and bypass it on retry", async () => {
    const seen = [];
    const answers = [
        { ok: true, status: 200 },
        { ok: false, status: 503 },
        { ok: true, status: 200 },
        { ok: true, status: 200 }
    ];
    const fetch = (uri, options) => { seen.push([uri, options]); return Promise.resolve(answers.shift()); };
    const { startOptions } = visit("/", { fetch });
    const load = startOptions().loadBootResource;

    await load("dotnetwasm", "dotnet.native.brtyf2p7t5.wasm", "_framework/dotnet.native.brtyf2p7t5.wasm", "sha256-abc");
    await load("assembly", "Stikling.Web.abc1234567.wasm", "_framework/Stikling.Web.abc1234567.wasm", "sha256-def");
    await load("assembly", "Stikling.Core.wasm", "_framework/Stikling.Core.wasm", "sha256-ghi");

    assert.equal(seen[0][1].cache, "default");
    assert.equal(seen[0][1].integrity, "sha256-abc");
    assert.equal(seen[1][1].cache, "default");
    assert.equal(seen[2][1].cache, "no-cache");
    assert.equal(seen[3][1].cache, "no-cache");
});
