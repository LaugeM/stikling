// Minimal fakes of the browser APIs the app's JS modules use: IndexedDB, localStorage,
// IDBKeyRange, object URLs, canvas, createImageBitmap, window and navigator.storage.
// install() puts them on globalThis before the module under test is imported.

class FakeRequest {
    constructor() {
        this.onsuccess = null;
        this.onerror = null;
        this.onblocked = null;
        this.onupgradeneeded = null;
        this.result = undefined;
        this.error = null;
    }
}

const cmpKeys = (a, b) => (a < b ? -1 : a > b ? 1 : 0);

const quotaError = () => {
    const e = new Error("The storage quota was exceeded");
    e.name = "QuotaExceededError";
    return e;
};

class FakeStore {
    constructor(tx, data) {
        this.tx = tx;
        this.data = data;
    }

    _req(fn) {
        const req = new FakeRequest();
        const tx = this.tx;
        tx._pending++;
        queueMicrotask(() => {
            // Once the transaction has aborted, queued requests never run
            if (tx._aborted) {
                tx._pending--;
                return;
            }
            if (tx.db.failMode === "abortNull") {
                tx.db.failMode = null;
                tx._pending--;
                tx._abort(null);
                return;
            }
            try {
                if (tx.db.failMode === "quota") {
                    tx.db.failMode = null;
                    throw quotaError();
                }
                req.result = fn();
            } catch (e) {
                req.error = e;
                tx._pending--;
                if (req.onerror) req.onerror();
                tx._abort(e);
                return;
            }
            tx._pending--;
            if (req.onsuccess) req.onsuccess();
            tx._maybeComplete();
        });
        return req;
    }

    keyOf(value, key) {
        return this.data.keyPath ? value[this.data.keyPath] : key;
    }

    put(value, key) {
        return this._req(() => {
            const k = this.keyOf(value, key);
            if (this.tx.db.failPutKey === k && k !== undefined) throw quotaError();
            this.data.map.set(k, value);
            return k;
        });
    }

    get(key) {
        return this._req(() => this.data.map.get(key));
    }

    keys(range, count) {
        let keys = [...this.data.map.keys()].sort(cmpKeys);
        if (range && range.lower !== undefined)
            keys = keys.filter(k => (range.lowerOpen ? k > range.lower : k >= range.lower));
        return count !== undefined ? keys.slice(0, count) : keys;
    }

    getAll(range, count) {
        return this._req(() => this.keys(range, count).map(key => this.data.map.get(key)));
    }

    getAllKeys(range, count) {
        return this._req(() => this.keys(range, count));
    }

    delete(key) {
        return this._req(() => {
            this.data.map.delete(key);
        });
    }

    count(key) {
        return this._req(() => (key === undefined ? this.data.map.size : this.data.map.has(key) ? 1 : 0));
    }

    clear() {
        return this._req(() => {
            this.data.map.clear();
        });
    }

    openCursor() {
        const req = new FakeRequest();
        const tx = this.tx;
        let list = [...this.data.map.keys()].sort(cmpKeys);
        let i = 0;
        const fire = () => {
            tx._pending++;
            queueMicrotask(() => {
                if (i < list.length) {
                    const key = list[i];
                    req.result = { key, value: this.data.map.get(key), continue: () => { i++; list = [...this.data.map.keys()].sort(cmpKeys); fire(); } };
                } else {
                    req.result = null;
                }
                tx._pending--;
                if (req.onsuccess) req.onsuccess();
                tx._maybeComplete();
            });
        };
        fire();
        return req;
    }
}

class FakeTransaction {
    constructor(db, storeNames, mode) {
        this.db = db;
        this.error = null;
        this.oncomplete = null;
        this.onerror = null;
        this.onabort = null;
        this._pending = 0;
        this._aborted = false;
        this.names = new Set(Array.isArray(storeNames) ? storeNames : [storeNames]);
        for (const name of this.names) db._store(name);
        // Roll back even requests that succeeded before a later request failed.
        this.before = mode === "readwrite"
            ? new Map([...this.names].map(name => [name, new Map(db._store(name).map)]))
            : new Map();
    }

    objectStore(name) {
        if (!this.names.has(name)) throw new Error(`Store ${name} is outside this transaction`);
        return new FakeStore(this, this.db._store(name));
    }

    abort() { this._abort(null); }

    _maybeComplete() {
        if (this._pending === 0 && !this._aborted)
            queueMicrotask(() => {
                if (this._pending === 0 && !this._aborted && this.oncomplete) this.oncomplete();
            });
    }

    _abort(e) {
        if (this._aborted) return;
        this._aborted = true;
        for (const [name, rows] of this.before) this.db._store(name).map = rows;
        if (e && this.error === null) this.error = e;
        queueMicrotask(() => {
            // A real abort without an error only fires abort, and tx.error stays null
            if (e && this.onerror) this.onerror();
            if (this.onabort) this.onabort();
        });
    }
}

class FakeDB {
    constructor(name, version) {
        this.name = name;
        this.version = version;
        this._stores = new Map();
        this.objectStoreNames = [];
        this.onversionchange = null;
        this.onclose = null;
        this.closeCount = 0;
        this.failMode = null;
        this.blockedByOtherTab = false;
    }

    createObjectStore(name, opts) {
        // Like a real database, a store can only be made once, so an upgrade block that runs twice fails
        if (this._stores.has(name)) {
            const e = new Error(`The object store "${name}" already exists`);
            e.name = "ConstraintError";
            throw e;
        }
        this._stores.set(name, { keyPath: opts?.keyPath ?? null, map: new Map() });
        this.objectStoreNames = [...this._stores.keys()];
        return {};
    }

    _store(name) {
        if (!this._stores.has(name))
            this._stores.set(name, { keyPath: null, map: new Map() });
        return this._stores.get(name);
    }

    transaction(storeNames, mode) {
        return new FakeTransaction(this, storeNames, mode);
    }

    close() {
        this.closeCount++;
        if (this.onclose) this.onclose();
    }

    // Test hook: another tab asks for an upgrade while this connection is open
    triggerVersionChange() {
        if (this.onversionchange) this.onversionchange();
    }
}

class FakeIndexedDB {
    constructor() {
        this.dbs = new Map();
        this.openCount = new Map();
        this.failDelete = new Set();
    }

    open(name, version) {
        this.openCount.set(name, (this.openCount.get(name) ?? 0) + 1);
        const req = new FakeRequest();
        queueMicrotask(() => {
            let db = this.dbs.get(name);
            const oldVersion = db?.version ?? 0;
            if (db && version > oldVersion && db.blockedByOtherTab) {
                if (req.onblocked) req.onblocked();
                return;
            }
            if (!db && version === undefined) {
                // Opened without a version, a new database starts as version 1, and the upgrade can still be called off
                db = new FakeDB(name, 1);
                let aborted = false;
                req.result = db;
                req.transaction = { abort: () => { aborted = true; } };
                if (req.onupgradeneeded) req.onupgradeneeded({ oldVersion: 0 });
                if (aborted) {
                    req.error = Object.assign(new Error("The upgrade was aborted"), { name: "AbortError" });
                    req.onerror?.();
                    return;
                }
                this.dbs.set(name, db);
            }
            if (!db) {
                db = new FakeDB(name, version);
                this.dbs.set(name, db);
            }
            req.result = db;
            if (version > oldVersion) {
                db.version = version;
                if (req.onupgradeneeded) req.onupgradeneeded({ oldVersion });
            }
            if (req.onsuccess) req.onsuccess();
        });
        return req;
    }

    deleteDatabase(name) {
        const req = new FakeRequest();
        queueMicrotask(() => {
            if (this.failDelete.has(name)) {
                req.error = new Error(`Could not delete ${name}`);
                if (req.onerror) req.onerror();
                return;
            }
            this.dbs.delete(name);
            if (req.onsuccess) req.onsuccess();
        });
        return req;
    }
}

class FakeIDBKeyRange {
    constructor(lower, lowerOpen) {
        this.lower = lower;
        this.lowerOpen = lowerOpen;
    }

    static lowerBound(lower, open = false) {
        return new FakeIDBKeyRange(lower, open);
    }
}

class FakeLocalStorage {
    constructor() {
        this.map = new Map();
    }

    get length() {
        return this.map.size;
    }

    key(index) {
        return [...this.map.keys()][index] ?? null;
    }

    getItem(key) {
        return this.map.has(key) ? this.map.get(key) : null;
    }

    setItem(key, value) {
        this.map.set(key, String(value));
    }

    removeItem(key) {
        this.map.delete(key);
    }

    clear() {
        this.map.clear();
    }
}

export function install() {
    const fake = {
        indexedDB: new FakeIndexedDB(),
        localStorage: new FakeLocalStorage(),
        urls: { created: [], revoked: [], n: 0 },
        storage: {
            persistCalls: 0,
            persistedValue: false,
            persist() {
                this.persistCalls++;
                this.persistedValue = true;
                return Promise.resolve(true);
            },
            persisted() {
                return Promise.resolve(this.persistedValue);
            }
        },
        bitmapError: null,
        lastBitmap: null,
        openedTabs: 0,
        closedTabs: 0,
        window: null
    };

    fake.seed = (name, version, blocked = false) => {
        const db = new FakeDB(name, version);
        db.blockedByOtherTab = blocked;
        fake.indexedDB.dbs.set(name, db);
        return db;
    };

    // The records one store of a fake database holds, for asserting on directly
    fake.storeData = (dbName, storeName) => fake.indexedDB.dbs.get(dbName)?._store(storeName)?.map;

    fake.makeFile = (name, bytes, type = "image/jpeg") => ({
        name,
        size: bytes.length,
        lastModified: 0,
        slice(start, end, sliceType) {
            return new Blob([bytes.slice(start, end)], { type: sliceType ?? type });
        }
    });

    fake.makeFolder = (name = "Backups") => {
        const files = new Map();
        const folder = {
            name,
            files,
            failOnWrite: false,
            records: [],
            async getFileHandle(n, opts) {
                if (files.has(n)) return files.get(n).handle;
                if (opts?.create) {
                    const record = { name: n, closed: 0, aborted: 0 };
                    const handle = {
                        name: n,
                        async getFile() {
                            return {
                                size: record.written?.length ?? 0,
                                stream() {
                                    const bytes = record.written.slice();
                                    return new ReadableStream({
                                        start(controller) {
                                            controller.enqueue(bytes);
                                            controller.close();
                                        }
                                    });
                                }
                            };
                        },
                        async createWritable() {
                            return {
                                async write(bytes) {
                                    if (folder.failOnWrite) throw new Error("disk full");
                                    record.written = bytes;
                                },
                                async close() {
                                    record.closed++;
                                },
                                async abort() {
                                    record.aborted++;
                                }
                            };
                        }
                    };
                    files.set(n, { handle, record });
                    folder.records.push(record);
                    return handle;
                }
                const e = new Error("not found");
                e.name = "NotFoundError";
                throw e;
            },
            async queryPermission() {
                return "granted";
            },
            async requestPermission() {
                return "granted";
            }
        };
        return folder;
    };

    Object.defineProperty(globalThis, "indexedDB", { value: fake.indexedDB, configurable: true, writable: true });
    Object.defineProperty(globalThis, "IDBKeyRange", { value: FakeIDBKeyRange, configurable: true, writable: true });
    Object.defineProperty(globalThis, "localStorage", { value: fake.localStorage, configurable: true, writable: true });

    URL.createObjectURL = () => {
        const url = `blob:fake-${++fake.urls.n}`;
        fake.urls.created.push(url);
        return url;
    };
    URL.revokeObjectURL = url => {
        fake.urls.revoked.push(url);
    };

    try {
        Object.defineProperty(globalThis.navigator, "storage", { value: fake.storage, configurable: true });
    } catch {
        Object.defineProperty(globalThis, "navigator", { value: { storage: fake.storage }, configurable: true, writable: true });
    }

    // A restore or folder write asks once. A busy lock calls back with null.
    const held = new Set();
    Object.defineProperty(globalThis.navigator, "locks", {
        configurable: true,
        value: {
            async request(name, options, work) {
                if (held.has(name)) {
                    if (!options.ifAvailable) throw new Error("Unexpected lock wait");
                    return work(null);
                }
                held.add(name);
                try { return await work({ name }); }
                finally { held.delete(name); }
            }
        }
    });

    globalThis.createImageBitmap = async () => {
        if (fake.bitmapError) throw fake.bitmapError;
        const bitmap = {
            width: 4000,
            height: 3000,
            closed: false,
            close() {
                this.closed = true;
            }
        };
        fake.lastBitmap = bitmap;
        return bitmap;
    };

    globalThis.document = {
        createElement(tag) {
            if (tag === "canvas")
                return {
                    width: 0,
                    height: 0,
                    getContext: () => ({ imageSmoothingQuality: "", drawImage() {} }),
                    toBlob(cb, type) {
                        queueMicrotask(() => cb(new Blob(["img"], { type })));
                    }
                };
            return { href: "", target: "", rel: "", click() {}, remove() {} };
        },
        body: { appendChild() {} }
    };

    fake.window = {
        open() {
            fake.openedTabs++;
            return { location: { href: "" }, close() { fake.closedTabs++; } };
        }
    };
    Object.defineProperty(globalThis, "window", { value: fake.window, configurable: true, writable: true });

    return fake;
}

// Imports the same module again under a fresh URL, so each test gets its own module state
export async function importFresh(path, tag) {
    return import(`${path}?fresh=${tag}-${Math.random().toString(36).slice(2)}`);
}
