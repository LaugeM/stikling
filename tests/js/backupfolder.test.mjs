import test from "node:test";
import assert from "node:assert/strict";

import { install, importFresh } from "./helpers.mjs";

const FOLDER = "../../src/Stikling.Web/wwwroot/js/backupfolder.js";

async function withFolder(fake, tag) {
    const folder = fake.makeFolder();
    fake.window.showDirectoryPicker = async () => folder;
    const mod = await importFresh(FOLDER, tag);
    await mod.choose();
    return { mod, folder };
}

test("write closes the writable when the file was written", async () => {
    const fake = install();
    const { mod, folder } = await withFolder(fake, "writeok");

    const name = await mod.write("backup.zip", new Uint8Array([1, 2, 3]));

    assert.equal(name, "backup.zip");
    assert.equal(folder.records.length, 1);
    assert.equal(folder.records[0].closed, 1);
    assert.equal(folder.records[0].aborted, 0);
    assert.equal(await mod.matches(name, new Uint8Array([1, 2, 3])), true);
    assert.equal(await mod.matches(name, new Uint8Array([1, 2, 4])), false);
});

test("write aborts the writable when writing fails, and reports null", async () => {
    const fake = install();
    const { mod, folder } = await withFolder(fake, "writefail");
    folder.failOnWrite = true;

    const name = await mod.write("backup.zip", new Uint8Array([1, 2, 3]));

    assert.equal(name, null);
    assert.equal(folder.records[0].closed, 0);
    assert.equal(folder.records[0].aborted, 1);
});

test("write picks a name that isn't taken", async () => {
    const fake = install();
    const { mod, folder } = await withFolder(fake, "taken");
    await folder.getFileHandle("backup.zip", { create: true });

    const name = await mod.write("backup.zip", new Uint8Array([1]));

    assert.equal(name, "backup (2).zip");
});

test("write returns null when there is no folder", async () => {
    const fake = install();
    fake.window.showDirectoryPicker = async () => fake.makeFolder();
    const mod = await importFresh(FOLDER, "nofolder");

    assert.equal(await mod.write("backup.zip", new Uint8Array([1])), null);
});

test("matching a missing saved file returns false", async () => {
    const fake = install();
    const { mod } = await withFolder(fake, "readmissing");

    assert.equal(await mod.matches("missing.zip", new Uint8Array([1])), false);
});

test("two tabs cannot claim the same free name, and a busy folder falls back to a download", async () => {
    const fake = install();
    const { mod, folder } = await withFolder(fake, "folder-first");
    const other = await importFresh(FOLDER, "folder-second");
    const bytes = new Uint8Array([1]);
    const [first, second] = await Promise.all([mod.write("backup.zip", bytes), other.write("backup.zip", new Uint8Array([2]))]);
    assert.equal(first, "backup.zip");
    assert.equal(second, null);
    assert.equal(await mod.matches(first, bytes), true);
    assert.equal(await other.write("backup.zip", bytes), "backup (2).zip");
    Object.defineProperty(navigator, "locks", { value: undefined, configurable: true });
    assert.equal(await mod.write("backup.zip", bytes), null);
    assert.equal(folder.records.length, 2);
});
