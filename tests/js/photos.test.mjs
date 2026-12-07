import test from "node:test";
import assert from "node:assert/strict";

import { install } from "./helpers.mjs";

const DB = "../../src/Stikling.Web/wwwroot/js/db.js";
const PHOTOS = "../../src/Stikling.Web/wwwroot/js/photos.js";

test("saveFile rethrows QuotaExceededError and still closes the bitmap", async () => {
    const fake = install();
    const db = await import(DB);
    const photos = await import(PHOTOS);

    await db.get("plants", "x"); // open the database so the failure can be armed on it
    fake.indexedDB.dbs.get("stikling").failMode = "quota";

    const file = fake.makeFile("photo.jpg", [0xFF, 0xD8, 0xFF, 0xE0]);
    await assert.rejects(photos.saveFile(file), error => error.name === "QuotaExceededError");
    assert.equal(fake.lastBitmap.closed, true);
});

test("saveFile returns null for a file that isn't a readable image", async () => {
    const fake = install();
    await import(DB);
    const photos = await import(PHOTOS);

    fake.bitmapError = new Error("not an image");
    const file = fake.makeFile("notes.txt", [1, 2, 3], "text/plain");

    assert.equal(await photos.saveFile(file), null);
});

test("saveFile stores the images and queues the upload by default", async () => {
    const fake = install();
    const db = await import(DB);
    const photos = await import(PHOTOS);

    const file = fake.makeFile("photo.jpg", [0xFF, 0xD8, 0xFF, 0xE0]);
    const saved = await photos.saveFile(file);

    assert.equal(await db.hasBlob(saved.id), true);
    assert.equal(await db.hasBlob(`${saved.id}:thumb`), true);
    assert.equal(await db.countPhotoUploads(), 1);
    assert.equal(saved.fileName, "photo.jpg");
});

test("getUrl keeps every object URL, however many photos a page shows", async () => {
    const fake = install();
    const db = await import(DB);
    const photos = await import(PHOTOS);

    const first = [];
    for (let i = 0; i < 205; i++) {
        const id = `id-${String(i).padStart(4, "0")}`;
        await db.putPhotoImages(id, new Blob(["x"]), null, false);
        first.push(await photos.getUrl(id));
    }

    assert.deepEqual(fake.urls.revoked, []);
    assert.equal(await photos.getUrl("id-0000"), first[0]);

    // A photo that isn't here gives null
    assert.equal(await photos.getUrl("missing"), null);
});

test("switching collection and removing the data revoke the cached URLs", async () => {
    const fake = install();
    const db = await import(DB);
    const photos = await import(PHOTOS);

    await db.putPhotoImages("switch", new Blob(["x"]), null, false);
    const before = await photos.getUrl("switch");
    await db.openCollection("11111111-2222-3333-4444-555555555555");
    assert.ok(fake.urls.revoked.includes(before));

    await db.openCollection(null);
    await db.putPhotoImages("clear", new Blob(["x"]), null, false);
    const cleared = await photos.getUrl("clear");
    await db.clearAll();
    assert.ok(fake.urls.revoked.includes(cleared));
});

test("remove revokes the cached URLs of the photo", async () => {
    const fake = install();
    const db = await import(DB);
    const photos = await import(PHOTOS);

    await db.putPhotoImages("gone", new Blob(["x"]), new Blob(["t"]), false);
    const full = await photos.getUrl("gone");
    const thumb = await photos.getUrl("gone", true);

    await photos.remove("gone");

    assert.ok(fake.urls.revoked.includes(full));
    assert.ok(fake.urls.revoked.includes(thumb));
    assert.equal(await db.hasBlob("gone"), false);
});
