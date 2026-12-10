import test from "node:test";
import assert from "node:assert/strict";

import { install, importFresh } from "./helpers.mjs";

const FILES = "../../src/Stikling.Web/wwwroot/js/files.js";

test("downloadStream saves the bytes behind Blazor's stream reference", async () => {
    install();
    const saved = [];
    const create = URL.createObjectURL;
    URL.createObjectURL = blob => {
        saved.push(blob);
        return create(blob);
    };
    const files = await importFresh(FILES, "stream");

    const bytes = new Uint8Array([0x50, 0x4B, 3, 4, 0, 255]);
    // What a DotNetStreamReference looks like in JavaScript: not a stream itself
    const reference = {
        stream: async () => new Blob([bytes]).stream(),
        arrayBuffer: async () => bytes.buffer
    };
    // The real one revokes after a minute, which would keep the test run waiting
    const timeout = globalThis.setTimeout;
    globalThis.setTimeout = () => 0;
    try {
        await files.downloadStream("backup.zip", reference);
    } finally {
        globalThis.setTimeout = timeout;
    }

    assert.equal(saved.length, 1);
    assert.equal(saved[0].type, "application/zip");
    assert.deepEqual(new Uint8Array(await saved[0].arrayBuffer()), bytes);
});
