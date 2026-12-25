import test from "node:test";
import assert from "node:assert/strict";

import { install, importFresh } from "./helpers.mjs";

const DB = "../../src/Stikling.Web/wwwroot/js/db.js";
const PHOTOS = "../../src/Stikling.Web/wwwroot/js/photos.js";
const GPHOTOS = "../../src/Stikling.Web/wwwroot/js/googlephotos.js";

test("saveFile scales the thumbnail from the full canvas, closes the bitmap and zeroes both canvases", async () => {
    const fake = install();
    const drawSources = [];
    const createdCanvases = [];
    let bitmapClosedBeforeThumb = false;

    globalThis.createImageBitmap = async () => {
        const bitmap = {
            kind: "source-bitmap",
            width: 4000,
            height: 3000,
            closed: false,
            close() { this.closed = true; }
        };
        fake.lastBitmap = bitmap;
        return bitmap;
    };

    globalThis.document = {
        createElement(tag) {
            if (tag === "canvas") {
                const canvas = {
                    kind: "canvas",
                    width: 0,
                    height: 0,
                    getContext: () => ({
                        imageSmoothingQuality: "",
                        drawImage(src) {
                            drawSources.push({ kind: src.kind, width: src.width, height: src.height });
                            if (src.kind === "canvas")
                                bitmapClosedBeforeThumb = fake.lastBitmap.closed;
                        }
                    }),
                    toBlob(cb, type) {
                        queueMicrotask(() => cb(new Blob(["img"], { type })));
                    }
                };
                createdCanvases.push(canvas);
                return canvas;
            }
            return {};
        },
        body: { appendChild() {} }
    };

    const photos = await importFresh(PHOTOS, "thumb-from-full");
    const file = fake.makeFile("cam.jpg", [0xff, 0xd8, 0xff, 0xe0]);
    const saved = await photos.saveFile(file);

    assert.equal(saved.width, 1600);
    assert.equal(saved.height, 1200);
    assert.equal(drawSources.length, 2);
    assert.deepEqual(drawSources[0], { kind: "source-bitmap", width: 4000, height: 3000 });
    assert.deepEqual(drawSources[1], { kind: "canvas", width: 1600, height: 1200 });
    assert.equal(bitmapClosedBeforeThumb, true);
    assert.equal(createdCanvases.length, 2);
    assert.ok(createdCanvases.every(c => c.width === 0 && c.height === 0), "every canvas backing store is released");
});

test("resize releases canvas memory even when encoding throws", async () => {
    install();
    const created = [];
    globalThis.document = {
        createElement() {
            const c = {
                width: 0,
                height: 0,
                getContext: () => ({ imageSmoothingQuality: "", drawImage() {} }),
                toBlob() { throw new Error("encode failed"); }
            };
            created.push(c);
            return c;
        }
    };

    const photos = await importFresh(PHOTOS, "resize-finally");
    await assert.rejects(photos.resize({ width: 2000, height: 1500 }, 1600), /encode failed/);
    assert.equal(created.length, 1);
    assert.equal(created[0].width, 0);
    assert.equal(created[0].height, 0);
});

test("queueUploads queues multiple stored photos in one call", async () => {
    install();
    const db = await import(DB);
    const photos = await import(PHOTOS);

    await db.putPhotoImages("batch-a", new Blob(["a"]), null, false);
    await db.putPhotoImages("batch-b", null, new Blob(["b"]), false);
    const before = await db.countPhotoUploads();

    await photos.queueUploads(["batch-a", "batch-b", "batch-missing"]);
    assert.equal(await db.countPhotoUploads(), before + 2);
});

test("googlephotos downloads in parallel with bounded concurrency, keeps order and survives dropped items", async () => {
    install();
    globalThis.document.addEventListener = () => {};
    globalThis.document.removeEventListener = () => {};
    globalThis.google = globalThis.window.google = {
        accounts: {
            oauth2: {
                initTokenClient(cfg) {
                    return { requestAccessToken() { cfg.callback({ access_token: "tok", expires_in: 3600 }); } };
                }
            }
        }
    };

    const gphotos = await importFresh(GPHOTOS, "parallel");
    const items = Array.from({ length: 12 }, (_, i) => ({
        type: "PHOTO",
        createTime: "2026-06-01T12:00:00Z",
        mediaFile: {
            baseUrl: `https://lh3.googleusercontent.com/p-${i}`,
            filename: `p-${String(i).padStart(2, "0")}.jpg`,
            mimeType: "image/jpeg"
        }
    }));

    let inFlight = 0;
    let peakInFlight = 0;
    globalThis.fetch = async (url, init) => {
        if (url.includes("/sessions") && init?.method === "POST")
            return new Response(JSON.stringify({ id: "s1", pickerUri: "https://p/s1", pollingConfig: { pollInterval: "0.001s", timeoutIn: "60s" } }), { status: 200 });
        if (url.endsWith("/sessions/s1") && (!init?.method || init.method === "GET"))
            return new Response(JSON.stringify({ mediaItemsSet: true, pollingConfig: { pollInterval: "0.001s", timeoutIn: "60s" } }), { status: 200 });
        if (url.includes("mediaItems?"))
            return new Response(JSON.stringify({ mediaItems: items }), { status: 200 });
        if (init?.method === "DELETE")
            return new Response("", { status: 200 });

        const idx = Number(url.match(/p-(\d+)/)[1]);
        inFlight++;
        if (inFlight > peakInFlight) peakInFlight = inFlight;
        // Reverse delays so later photos finish first, proving order is preserved
        await new Promise(r => setTimeout(r, (12 - idx) * 6));
        inFlight--;
        if (idx === 3 || idx === 8) throw new TypeError("connection dropped");
        return new Response(new Uint8Array([0xff, 0xd8, 0xff, 0xe0]), { status: 200, headers: { "Content-Type": "image/jpeg" } });
    };

    const progress = [];
    const dotnetRef = { async invokeMethodAsync(m, n, total) { progress.push([m, n, total]); } };
    const started = await gphotos.start("cid", 50);
    assert.equal(started.status, "ready");
    const result = await gphotos.wait(dotnetRef);

    assert.equal(result.status, "done");
    assert.equal(result.failed, 2);
    assert.equal(result.saved.length, 10);
    assert.ok(peakInFlight > 1 && peakInFlight <= 5, `expected bounded concurrency 2..5, got ${peakInFlight}`);
    assert.deepEqual(
        result.saved.map(s => s.fileName),
        items.filter((_, i) => i !== 3 && i !== 8).map(x => x.mediaFile.filename)
    );
    assert.equal(progress[0][1], 1);
    assert.equal(progress[0][2], 12);
});

// Runs one Google Photos import of `count` photos, counting the bitmaps saveFile has open at once.
// decode(n, gphotos) runs inside the n-th decode, to fail it or cancel the import there.
async function importPicked(tag, count, decode = () => {}) {
    install();
    globalThis.document.addEventListener = () => {};
    globalThis.document.removeEventListener = () => {};
    globalThis.google = globalThis.window.google = {
        accounts: {
            oauth2: {
                initTokenClient(cfg) {
                    return { requestAccessToken() { cfg.callback({ access_token: "tok", expires_in: 3600 }); } };
                }
            }
        }
    };

    const gphotos = await importFresh(GPHOTOS, tag);
    const stats = { decoded: 0, open: 0, peakOpen: 0, inFlight: 0, peakInFlight: 0 };
    globalThis.createImageBitmap = async () => {
        const n = ++stats.decoded;
        stats.peakOpen = Math.max(stats.peakOpen, ++stats.open);
        await new Promise(r => setTimeout(r, 5));
        try {
            decode(n, gphotos);
        } catch (error) {
            stats.open--;
            throw error;
        }
        return { width: 4000, height: 3000, close() { stats.open--; } };
    };

    const mediaItems = Array.from({ length: count }, (_, i) => ({
        type: "PHOTO",
        mediaFile: { baseUrl: `https://lh3.googleusercontent.com/p-${i}`, filename: `p-${i}.jpg`, mimeType: "image/jpeg" }
    }));
    const polling = { pollInterval: "0.001s", timeoutIn: "60s" };
    globalThis.fetch = async (url, init) => {
        if (url.includes("mediaItems?")) return new Response(JSON.stringify({ mediaItems }));
        if (init?.method === "DELETE") return new Response("");
        if (url.includes("/sessions"))
            return new Response(JSON.stringify({ id: "s1", pickerUri: "https://p/s1", mediaItemsSet: true, pollingConfig: polling }));

        stats.peakInFlight = Math.max(stats.peakInFlight, ++stats.inFlight);
        await new Promise(r => setTimeout(r, 2));
        stats.inFlight--;
        return new Response(new Uint8Array([0xff, 0xd8, 0xff, 0xe0]), { headers: { "Content-Type": "image/jpeg" } });
    };

    assert.equal((await gphotos.start("cid", 50)).status, "ready");
    const result = await gphotos.wait({ async invokeMethodAsync() {} });
    return { result, stats };
}

test("googlephotos decodes one photo at a time while downloads stay parallel", async () => {
    const { result, stats } = await importPicked("serial", 12);
    assert.equal(result.saved.length, 12);
    assert.equal(stats.peakOpen, 1);
    assert.equal(stats.peakInFlight, 5);
});

test("a photo that can't be saved doesn't stop the ones queued behind it", async () => {
    const { result, stats } = await importPicked("save-error", 8, n => {
        if (n === 2) throw new Error("decode failed");
    });
    assert.equal(result.status, "done");
    assert.equal(result.saved.length, 7);
    assert.equal(result.failed, 1);
    assert.equal(stats.peakOpen, 1);
});

test("cancelling keeps the saved photos and starts no further saves", async () => {
    const { result, stats } = await importPicked("cancel-save", 12, (n, gphotos) => {
        if (n === 2) gphotos.cancel();
    });
    assert.equal(result.status, "done");
    assert.equal(result.saved.length, 2);
    assert.equal(result.failed, 0);
    assert.equal(stats.decoded, 2);
});
