import test from "node:test";
import assert from "node:assert/strict";

import { install } from "./helpers.mjs";

const DB = "../../src/Stikling.Web/wwwroot/js/db.js";
const ATTACHMENTS = "../../src/Stikling.Web/wwwroot/js/attachments.js";

test("prepare rethrows QuotaExceededError instead of counting it as an unreadable file", async () => {
    const fake = install();
    const db = await import(DB);
    const attachments = await import(ATTACHMENTS);

    await db.get("plants", "x"); // open the database so the failure can be armed on it
    fake.indexedDB.dbs.get("stikling").failMode = "quota";

    const file = fake.makeFile("tag.jpg", [0xFF, 0xD8, 0xFF, 0xE0]);
    await assert.rejects(attachments.prepare(file), error => error.name === "QuotaExceededError");
});

test("prepare keeps a PDF as it is", async () => {
    const fake = install();
    const db = await import(DB);
    const attachments = await import(ATTACHMENTS);

    const pdf = new TextEncoder().encode("%PDF-1.4 fake");
    const result = await attachments.prepare(fake.makeFile("receipt.pdf", pdf, "application/pdf"));

    assert.equal(result.ok, true);
    assert.equal(result.contentType, "application/pdf");
    assert.equal(await db.hasFileBlob(result.id), true);
});

test("open keeps the URL of a file until it is removed or another collection is opened", async () => {
    const fake = install();
    const db = await import(DB);
    const attachments = await import(ATTACHMENTS);

    for (let i = 0; i < 205; i++) {
        const id = `file-${String(i).padStart(4, "0")}`;
        await db.putFileBytes(id, new Blob(["x"]));
        assert.equal(await attachments.open(id), true);
    }

    assert.equal(fake.openedTabs, 205);
    assert.deepEqual(fake.urls.revoked, []);

    // Opening one again reuses its URL
    await attachments.open("file-0000");
    assert.equal(fake.urls.created.length, 205);

    await attachments.remove("file-0000");
    assert.deepEqual(fake.urls.revoked, [fake.urls.created[0]]);

    await db.openCollection("11111111-2222-3333-4444-555555555555");
    assert.equal(fake.urls.revoked.length, 205);

    // A file that isn't here opens nothing
    assert.equal(await attachments.open("missing"), false);
});

test("concurrent opens of the same file create and cache only one object URL", async () => {
    const fake = install();
    const db = await import(DB);
    const attachments = await import(ATTACHMENTS);

    const tabs = [];
    fake.window.open = () => {
        fake.openedTabs++;
        const tab = { location: { href: "" }, close() { fake.closedTabs++; } };
        tabs.push(tab);
        return tab;
    };

    const id = "concurrent-file";
    await db.putFileBytes(id, new Blob(["pdf"]));

    const [first, second] = await Promise.all([attachments.open(id), attachments.open(id)]);

    assert.equal(first, true);
    assert.equal(second, true);
    assert.equal(fake.urls.created.length, 1);
    assert.equal(tabs.length, 2);
    assert.equal(tabs[0].location.href, fake.urls.created[0]);
    assert.equal(tabs[1].location.href, fake.urls.created[0]);

    await attachments.remove(id);
    assert.deepEqual(fake.urls.revoked, [fake.urls.created[0]]);
});
