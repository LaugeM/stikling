import test from "node:test";
import assert from "node:assert/strict";
import { tidyDesign } from "../../src/Stikling.Web/wwwroot/js/cabinet/model.js";
import { cabinetParts, shadeBox } from "../../src/Stikling.Web/wwwroot/js/cabinet/view-3d-parts.js";

test("the shelf, its shade and a lamp underneath follow a move", () => {
    const design = tidyDesign({
        shelves: [{ id: "s", z: 62, thick: 2, gapFront: 3, gapBack: 7 }],
        lights: [{ id: "l", shelf: "s", drop: 4, along: "y", length: 20 }]
    });
    for (const z of [62, 47]) {
        design.shelves[0].z = z;
        const parts = cabinetParts(design);
        const shelf = parts.find(p => p.id === "s");
        assert.deepEqual(shelf.position, [40, 18, z - 1]);
        assert.deepEqual(shelf.size, [80, 30, 2]);
        assert.deepEqual(shadeBox(design, "s"), { x0: 0, x1: 80, y0: 3, y1: 33, z0: z - 2, z1: z });
        const lamp = parts.find(p => p.id === "l");
        assert.deepEqual(lamp.position, [40, 20, z - 6]);
        assert.equal(lamp.along, "y");
    }
    assert.deepEqual(shadeBox(design, null), { x0: 0, x1: 80, y0: 0, y1: 40, z1: 0 });
    assert.equal(shadeBox(design, "missing"), undefined);
});

test("unknown kinds draw like the catalogue defaults without changing the design", () => {
    const sample = (material, kind, lamp) => tidyDesign({
        cabinet: { material, back: material }, shelves: [{ kind }], lights: [{ kind: lamp }]
    });
    const future = sample("future", "constructor", "later");
    const before = structuredClone(future);
    assert.deepEqual(cabinetParts(future), cabinetParts(sample("other", "metal", "bar")));
    assert.deepEqual(future, before);
});

test("each door swings out while the glass walls and legs stay put", () => {
    for (let doors = 0; doors <= 8; doors++) {
        const design = tidyDesign({ cabinet: { doors, legs: 10, glass: ["front", "left", "top"], back: "mirror" } });
        const shut = cabinetParts(design);
        const open = cabinetParts(design, true);
        const panels = parts => parts.filter(p => p.material === "glass" && p.angle !== undefined);
        assert.equal(panels(open).length, doors);
        assert.ok(panels(open).every(p => p.position[1] < -4));
        assert.ok(panels(shut).every(p => p.angle === 0));
        const fixed = parts => parts.filter(p => p.angle === undefined);
        assert.deepEqual(fixed(open), fixed(shut));
        assert.equal(fixed(open).filter(p => p.material === "glass").length, 2);
        assert.equal(open.filter(p => p.material === "mirror").length, 1);
        assert.equal(Math.min(...open.map(p => p.position[2] - p.size[2] / 2)), -10);
    }
});

test("upright bars start at the lower end and fans keep their direction", () => {
    const parts = cabinetParts(tidyDesign({
        lights: [{ id: "bar", mount: "upright", x: 4, y: 3, z: 7, length: 100 }],
        fans: [{ id: "fan", x: 8, y: 10, z: 90, aim: [0, -1, 0] }]
    }));
    const bar = parts.find(p => p.id === "bar");
    assert.deepEqual(bar.position, [4, 3, 57]);
    assert.deepEqual(bar.aim, [0, 1, 0]);
    assert.equal(bar.along, "z");
    const fan = parts.find(p => p.id === "fan");
    assert.deepEqual(fan.position, [8, 10, 90]);
    assert.deepEqual(fan.aim, [0, -1, 0]);
});

test("wire shelves have separate rods and a shelf with no depth is skipped", () => {
    const parts = cabinetParts(tidyDesign({ shelves: [
        { id: "rack", kind: "wire" }, { id: "empty", gapFront: 22, gapBack: 20 }
    ] }));
    assert.ok(parts.filter(p => p.id === "rack" && p.size[1] === 40).length > 10);
    assert.ok(!parts.some(p => p.id === "empty"));
});
