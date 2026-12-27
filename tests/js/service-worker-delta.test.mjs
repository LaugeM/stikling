import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import vm from "node:vm";
import crypto from "node:crypto";

const swSource = readFileSync(new URL("../../src/Stikling.Web/wwwroot/service-worker.published.js", import.meta.url), "utf8");
const SCOPE = "https://stikling.app/";

function sri(textOrBuf) {
    const buf = Buffer.isBuffer(textOrBuf) ? textOrBuf : Buffer.from(textOrBuf);
    return "sha256-" + crypto.createHash("sha256").update(buf).digest("base64");
}

class FakeCache {
    constructor() {
        this.map = new Map();
        this._fetch = null;
    }
    _key(req) {
        return typeof req === "string" ? new URL(req, SCOPE).href : req.url;
    }
    async match(req) {
        const r = this.map.get(this._key(req));
        return r ? r.clone() : undefined;
    }
    async put(req, resp) {
        this.map.set(this._key(req), resp.clone());
    }
    async keys() {
        return [...this.map.keys()].map(u => new Request(u));
    }
    async add(req) {
        const r = typeof req === "string" ? new Request(new URL(req, SCOPE).href) : req;
        const resp = await this._fetch(r);
        if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
        await this.put(r, resp);
    }
    async addAll(reqs) {
        await Promise.all(reqs.map(r => this.add(r)));
    }
}

function makeCacheStorage() {
    const stores = new Map();
    return {
        stores,
        async open(name) {
            if (!stores.has(name)) stores.set(name, new FakeCache());
            return stores.get(name);
        },
        async keys() { return [...stores.keys()]; },
        async delete(name) { return stores.delete(name); }
    };
}

function loadWorker(manifest, storage, fetchImpl) {
    const listeners = {};
    const sandbox = {
        URL,
        Response,
        Headers,
        crypto: globalThis.crypto,
        btoa: globalThis.btoa,
        console: { info() {}, warn() {}, error() {} },
        caches: {
            async open(name) {
                const c = await storage.open(name);
                c._fetch = fetchImpl;
                return c;
            },
            keys: () => storage.keys(),
            delete: name => storage.delete(name)
        },
        fetch: fetchImpl,
        Request: class extends Request {
            constructor(input, init) {
                const resolved = typeof input === "string" ? new URL(input, SCOPE).href : input;
                super(resolved, init);
                this._integrity = init?.integrity ?? "";
                this._cacheMode = init?.cache ?? "default";
            }
        },
        self: null
    };
    sandbox.self = sandbox;
    sandbox.importScripts = () => {};
    sandbox.assetsManifest = manifest;
    sandbox.registration = { scope: SCOPE };
    sandbox.addEventListener = (type, fn) => { (listeners[type] ??= []).push(fn); };
    sandbox.skipWaiting = () => {};

    vm.runInNewContext(swSource, sandbox);

    return {
        async install() {
            let p;
            for (const fn of listeners.install || []) fn({ waitUntil(promise) { p = promise; } });
            await p;
        },
        async fetchEvent(url, { mode = "cors", method = "GET" } = {}) {
            let responded = null;
            const req = new sandbox.Request(url, { method });
            Object.defineProperty(req, "mode", { value: mode });
            for (const fn of listeners.fetch || []) {
                fn({ request: req, respondWith(promise) { responded = promise; } });
            }
            return responded ? await responded : null;
        }
    };
}

function makeServer(files, log, { failOn = null } = {}) {
    return async (input, init) => {
        const url = typeof input === "string" ? new URL(input, SCOPE).href : input.url;
        const rel = url.replace(SCOPE, "");
        const cacheMode = input?._cacheMode ?? init?.cache ?? "default";
        const integrity = input?._integrity ?? init?.integrity ?? "";
        log.push({ rel, cacheMode, integrity });
        if (failOn && failOn(rel)) throw new TypeError(`Network dropped on ${rel}`);
        const body = files[rel];
        if (body === undefined) return new Response("missing", { status: 404 });
        if (integrity && integrity !== sri(body)) throw new TypeError(`SRI mismatch on ${rel}`);
        return new Response(body, { status: 200 });
    };
}

const INDEX_V1 = '<!doctype html><script src="_framework/dotnet.aaaa111111.js"></script>';
const INDEX_V2 = '<!doctype html><meta name="v" content="2"><script src="_framework/dotnet.bbbb222222.js"></script>';

function manifestOf(version, files) {
    return {
        version,
        assets: Object.entries(files).map(([url, body]) => ({ url, hash: sri(body) }))
    };
}

test("deploy upgrade reuses unchanged assets from the prior cache and only fetches changed ones", async () => {
    const storage = makeCacheStorage();
    const filesV1 = {
        "index.html": INDEX_V1,
        "_framework/dotnet.aaaa111111.js": "runtime v1",
        "_framework/System.Core.1111111111.wasm": "unchanged wasm",
        "css/app.css": "body{color:green}",
        "data/plant-names.json": '{"genera":[]}'
    };
    const logV1 = [];
    await loadWorker(manifestOf("v1", filesV1), storage, makeServer(filesV1, logV1)).install();
    assert.equal(logV1.length, 5);
    // Fingerprinted _framework files use 'default' cache on initial install; unhashed files use 'no-cache'
    assert.equal(logV1.find(x => x.rel === "_framework/System.Core.1111111111.wasm").cacheMode, "default");
    assert.equal(logV1.find(x => x.rel === "css/app.css").cacheMode, "no-cache");

    const filesV2 = {
        "index.html": INDEX_V2,
        "_framework/dotnet.bbbb222222.js": "runtime v2",
        "_framework/System.Core.1111111111.wasm": "unchanged wasm",
        "css/app.css": "body{color:moss}",
        "data/plant-names.json": '{"genera":[]}'
    };
    const logV2 = [];
    const w2 = loadWorker(manifestOf("v2", filesV2), storage, makeServer(filesV2, logV2));
    await w2.install();

    // Only index.html, dotnet.bbbb222222.js, and changed css/app.css should hit the network
    assert.deepEqual(logV2.map(x => x.rel).sort(), [
        "_framework/dotnet.bbbb222222.js",
        "css/app.css",
        "index.html"
    ]);
    assert.equal(logV2.find(x => x.rel === "css/app.css").cacheMode, "no-cache");

    const v2Cache = storage.stores.get("offline-cache-v2");
    for (const [rel, expected] of Object.entries(filesV2)) {
        const cached = await v2Cache.match(new URL(rel, SCOPE).href);
        assert.ok(cached, `cached ${rel}`);
        assert.equal(await cached.text(), expected);
    }

    // Internal SRI manifest must never be served to non-navigation GET requests
    const manifestFetchLog = [];
    const w2Fetch = loadWorker(manifestOf("v2", filesV2), storage, makeServer(filesV2, manifestFetchLog));
    const resp = await w2Fetch.fetchEvent(`${SCOPE}__stikling-sri-manifest__`);
    assert.equal(resp.status, 404);
});

test("upgrading from a legacy or corrupted prior cache verifies bytes and falls back cleanly", async () => {
    const storage = makeCacheStorage();
    const oldCache = await storage.open("offline-cache-legacy");
    // Legacy cache with no __stikling-sri-manifest__: one intact file, one corrupted file
    await oldCache.put(`${SCOPE}data/plant-names.json`, new Response('{"genera":["Monstera"]}', { status: 200 }));
    await oldCache.put(`${SCOPE}css/app.css`, new Response("corrupted bytes", { status: 200 }));
    await oldCache.put(`${SCOPE}__stikling-sri-manifest__`, new Response("{not valid json", { status: 200 }));

    const filesV2 = {
        "index.html": INDEX_V2,
        "_framework/dotnet.bbbb222222.js": "runtime v2",
        "data/plant-names.json": '{"genera":["Monstera"]}',
        "css/app.css": "body{color:green}"
    };
    const logV2 = [];
    await loadWorker(manifestOf("v2", filesV2), storage, makeServer(filesV2, logV2)).install();

    // data/plant-names.json verified via SHA-256 and reused; corrupted css/app.css re-fetched
    assert.ok(!logV2.some(x => x.rel === "data/plant-names.json"));
    assert.ok(logV2.some(x => x.rel === "css/app.css"));

    const v2Cache = storage.stores.get("offline-cache-v2");
    assert.equal(await (await v2Cache.match(`${SCOPE}css/app.css`)).text(), "body{color:green}");
    assert.equal(await (await v2Cache.match(`${SCOPE}data/plant-names.json`)).text(), '{"genera":["Monstera"]}');
});

test("dropped connection mid-upgrade aborts install without harming the prior cache or writing a hash manifest", async () => {
    const storage = makeCacheStorage();
    const filesV1 = {
        "index.html": INDEX_V1,
        "_framework/dotnet.aaaa111111.js": "runtime v1",
        "css/app.css": "v1"
    };
    await loadWorker(manifestOf("v1", filesV1), storage, makeServer(filesV1, [])).install();

    const filesV2 = {
        "index.html": INDEX_V2,
        "_framework/dotnet.bbbb222222.js": "runtime v2",
        "css/app.css": "v2"
    };
    const w2 = loadWorker(
        manifestOf("v2", filesV2),
        storage,
        makeServer(filesV2, [], { failOn: rel => rel === "css/app.css" })
    );
    await assert.rejects(w2.install(), /Network dropped/);

    // Prior cache is untouched and the aborted v2 cache has no __stikling-sri-manifest__
    const v1Cache = storage.stores.get("offline-cache-v1");
    assert.equal(await (await v1Cache.match(`${SCOPE}css/app.css`)).text(), "v1");
    const v2Cache = storage.stores.get("offline-cache-v2");
    assert.equal(await v2Cache?.match(`${SCOPE}__stikling-sri-manifest__`), undefined);
});

test("a damaged body in a cache with a matching hash manifest is fetched again, not copied", async () => {
    const storage = makeCacheStorage();
    const filesV1 = { "index.html": INDEX_V1, "css/app.css": "body{color:green}" };
    await loadWorker(manifestOf("v1", filesV1), storage, makeServer(filesV1, [])).install();
    await storage.stores.get("offline-cache-v1").put(`${SCOPE}css/app.css`, new Response("damaged", { status: 200 }));

    const filesV2 = { "index.html": INDEX_V2, "css/app.css": "body{color:green}" };
    const log = [];
    await loadWorker(manifestOf("v2", filesV2), storage, makeServer(filesV2, log)).install();

    assert.ok(log.some(x => x.rel === "css/app.css"));
    const cached = await storage.stores.get("offline-cache-v2").match(`${SCOPE}css/app.css`);
    assert.equal(await cached.text(), "body{color:green}");
});

test("a fingerprinted file that fails from the browser cache is asked for again with no-cache", async () => {
    const storage = makeCacheStorage();
    const wasm = "_framework/System.Core.1111111111.wasm";
    const files = { "index.html": INDEX_V1, [wasm]: "wasm" };
    const log = [];
    let failures = 1;
    await loadWorker(manifestOf("v1", files), storage,
        makeServer(files, log, { failOn: rel => rel === wasm && failures-- > 0 })).install();

    assert.deepEqual(log.filter(x => x.rel === wasm).map(x => x.cacheMode), ["default", "no-cache"]);
    assert.ok(await storage.stores.get("offline-cache-v1").match(`${SCOPE}${wasm}`));
});

test("first root estimates are cached only after a detail page requests them", async () => {
    const path = "data/first-roots.json";
    const files = { "index.html": INDEX_V1, [path]: "[]" };
    const log = [];
    const worker = loadWorker(manifestOf("v1", files), makeCacheStorage(), makeServer(files, log));
    await worker.install();
    assert.equal(log.some(entry => entry.rel === path), false);
    assert.equal(await (await worker.fetchEvent(SCOPE + path)).text(), "[]");
    assert.equal(await (await worker.fetchEvent(SCOPE + path)).text(), "[]");
    assert.equal(log.filter(entry => entry.rel === path).length, 1);
});
