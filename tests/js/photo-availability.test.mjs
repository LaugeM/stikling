import test from "node:test";
import assert from "node:assert/strict";

import { install } from "./helpers.mjs";

test("time lapses and year cards each check all photos in one read without loading the images", async t => {
    const fake = install();
    const db = await import("../../src/Stikling.Web/wwwroot/js/db.js");
    const timelapse = await import("../../src/Stikling.Web/wwwroot/js/timelapse.js");
    const yearcards = await import("../../src/Stikling.Web/wwwroot/js/yearcards.js");
    const blob = new Blob(["image"]);
    await db.putPhotoImages("both", blob, blob, false);
    await db.putPhotoImages("full", blob, null, false);
    await db.putPhotoImages("small", null, blob, false);
    const transaction = t.mock.method(fake.indexedDB.dbs.get("stikling"), "transaction");
    const read = t.mock.method(fake.storeData("stikling", "photoBlobs"), "get");

    for (const { check } of [timelapse, yearcards]) {
        transaction.mock.resetCalls();
        assert.deepEqual(await check([]), { small: [], missing: [] });
        assert.deepEqual(await check(["z", "small", "full", "both", "a", "small"]),
            { small: ["small", "small"], missing: ["z", "a"] });
        assert.deepEqual(transaction.mock.calls.map(call => call.arguments), [["photoBlobs", "readonly"]]);
        assert.equal(read.mock.callCount(), 0);
    }
});
