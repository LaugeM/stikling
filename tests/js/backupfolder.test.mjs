import test from "node:test";
import assert from "node:assert/strict";

import { install, importFresh } from "./helpers.mjs";

const FOLDER = "../../src/Stikling.Web/wwwroot/js/backupfolder.js";

async function withFolder(fake, tag) {
    const folder = fake.makeFolder();
    fake.window.showDirectoryPicker = async () => folder;
    const mod = await importFresh(FOLDER, tag);
    await mod.choose();
    return { mod, folder, backup: await mod.destination() };
}

test("write closes the writable when the file was written", async () => {
    const fake = install();
    const { backup, folder } = await withFolder(fake, "writeok");

    const name = await backup.write("backup.zip", new Uint8Array([1, 2, 3]));

    assert.equal(name, "backup.zip");
    assert.equal(folder.records.length, 1);
    assert.equal(folder.records[0].closed, 1);
    assert.equal(folder.records[0].aborted, 0);
    assert.equal(await backup.matches(name, new Uint8Array([1, 2, 3])), true);
    assert.equal(await backup.matches(name, new Uint8Array([1, 2, 4])), false);
});

test("write aborts the writable when writing fails, and reports null", async () => {
    const fake = install();
    const { backup, folder } = await withFolder(fake, "writefail");
    folder.failOnWrite = true;

    const name = await backup.write("backup.zip", new Uint8Array([1, 2, 3]));

    assert.equal(name, null);
    assert.equal(folder.records[0].closed, 0);
    assert.equal(folder.records[0].aborted, 1);
});

test("write picks a name that isn't taken", async () => {
    const fake = install();
    const { backup, folder } = await withFolder(fake, "taken");
    await folder.getFileHandle("backup.zip", { create: true });

    const name = await backup.write("backup.zip", new Uint8Array([1]));

    assert.equal(name, "backup (2).zip");
});

test("there is no destination when no folder was chosen", async () => {
    const fake = install();
    fake.window.showDirectoryPicker = async () => fake.makeFolder();
    const mod = await importFresh(FOLDER, "nofolder");

    assert.equal(await mod.destination(), null);
});

test("matching a missing saved file returns false", async () => {
    const fake = install();
    const { backup } = await withFolder(fake, "readmissing");

    assert.equal(await backup.matches("missing.zip", new Uint8Array([1])), false);
});

test("two tabs cannot claim the same free name, and a busy folder falls back to a download", async () => {
    const fake = install();
    const { backup, folder } = await withFolder(fake, "folder-first");
    const other = await (await importFresh(FOLDER, "folder-second")).destination();
    const bytes = new Uint8Array([1]);
    const [first, second] = await Promise.all([backup.write("backup.zip", bytes), other.write("backup.zip", new Uint8Array([2]))]);
    assert.equal(first, "backup.zip");
    assert.equal(second, null);
    assert.equal(await backup.matches(first, bytes), true);
    assert.equal(await other.write("backup.zip", bytes), "backup (2).zip");
    Object.defineProperty(navigator, "locks", { value: undefined, configurable: true });
    assert.equal(await backup.write("backup.zip", bytes), null);
    assert.equal(folder.records.length, 2);
});

test("permission, all parts and readback use the same folder even if another tab changes it", async () => {
    const fake = install();
    const { mod, backup, folder } = await withFolder(fake, "folder-pinned");
    const replacement = fake.makeFolder("New folder");
    fake.window.showDirectoryPicker = async () => replacement;
    await mod.choose();
    let asked = false;
    folder.queryPermission = async () => { asked = true; return "granted"; };
    assert.equal(await backup.requestPermission(), true);
    assert.equal(asked, true);
    assert.equal(backup.getName(), folder.name);
    const bytes = new Uint8Array([5, 6]);
    assert.equal(await backup.write("one.zip", bytes), "one.zip");
    await mod.forget();
    assert.equal(await backup.matches("one.zip", bytes), true);
    assert.equal(await backup.write("two.zip", bytes), "two.zip");
    assert.equal(await backup.matches("two.zip", bytes), true);
    assert.equal(folder.records.length, 2);
    assert.equal(replacement.records.length, 0);
});
