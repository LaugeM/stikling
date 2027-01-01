import test from "node:test";
import assert from "node:assert/strict";

import {
    LIMITS, VERSION, ceilingOver, emptyDesign, isNewer, lampLine, plantHeights, shelfBox, tidyDesign
} from "../../src/Stikling.Web/wwwroot/js/cabinet/model.js";
import {
    add, duplicate, find, move, record, redo, remove, setCabinet, setGlass, settle, startHistory, turn, undo, update
} from "../../src/Stikling.Web/wwwroot/js/cabinet/edit.js";

const cabinet = { outside: { w: 80, d: 40, h: 120 }, inside: { w: 76, d: 36, h: 110 } };
const design = more => tidyDesign({
    cabinet,
    shelves: [{ id: "low", z: 40, kind: "glass" }, { id: "high", z: 80, kind: "glass" }],
    ...more
});
const frozen = value => {
    if (typeof value === "object" && value !== null) {
        Object.values(value).forEach(frozen);
        Object.freeze(value);
    }
    return value;
};

test("nothing at all becomes an ordinary empty cabinet", () => {
    for (const raw of [undefined, null, 4, "x", [], {}]) {
        const made = tidyDesign(raw);
        assert.equal(made.v, VERSION);
        assert.deepEqual([made.shelves, made.lights, made.fans, made.plants], [[], [], [], []]);
        assert.ok(made.cabinet.inside.w > 0);
    }
    assert.deepEqual(emptyDesign(), tidyDesign({}));
});

test("odd values are replaced, and nothing is left that isn't a number", () => {
    const made = tidyDesign({
        cabinet: { outside: { w: "80", d: NaN, h: 1e9 }, glass: "front", doors: -4 },
        shelves: [null, 7, { z: Infinity, thick: "thin", maxKg: "many" }],
        lights: [{ aim: [0, 0, 0], length: -3, watts: null }, { aim: "down", hours: 99, along: "sideways" }],
        plants: [{ name: 12, pot: -1, shelf: "nowhere" }, { name: "x".repeat(500), x: -5 }]
    });
    const numbers = [];
    JSON.stringify(made, (_, value) => (typeof value === "number" && numbers.push(value), value));
    assert.ok(numbers.every(Number.isFinite));
    assert.equal(made.cabinet.outside.h, LIMITS.size);
    assert.equal(made.shelves.length, 1);
    assert.equal(made.shelves[0].maxKg, null);
    assert.deepEqual(made.lights.map(light => light.aim), [[0, 0, -1], [0, 0, -1]]);
    assert.equal(made.lights[1].hours, 24);
    assert.equal(made.plants[0].shelf, null);
    assert.equal(made.plants[1].name.length, LIMITS.name);
});

test("tidying twice changes nothing more", () => {
    const once = tidyDesign({
        cabinet: { outside: { w: 80, d: 40, h: 120 } },
        shelves: [{ z: 70 }, { z: 30, id: "s1" }],
        lights: [{ aim: [1, 1, 0], mount: "upright" }, { aim: [3, -2, 0.7] }],
        fans: [{ aim: [0.1, 0.2, 0.3] }],
        plants: [{ pot: 13.7, shelf: "s1" }]
    });
    assert.deepEqual(tidyDesign(once), once);
    assert.deepEqual(tidyDesign(JSON.parse(JSON.stringify(once))), once);
});

test("fields and kinds from a newer version are kept", () => {
    const made = tidyDesign({
        v: 7, mood: "jungle", cabinet: { ...cabinet, lock: true, material: "bamboo" },
        lights: [{ id: "l1", kind: "laser", mount: "magnet", colour: "pink" }],
        plants: [{ id: "p1", likes: "moonlight", mist: { every: 2 } }]
    });
    assert.ok(isNewer(made));
    assert.equal(made.v, 7);
    assert.equal(made.mood, "jungle");
    assert.equal(made.cabinet.lock, true);
    assert.equal(made.cabinet.material, "bamboo");
    assert.deepEqual([made.lights[0].kind, made.lights[0].mount, made.lights[0].colour], ["laser", "magnet", "pink"]);
    assert.deepEqual([made.plants[0].likes, made.plants[0].mist], ["moonlight", { every: 2 }]);
    // Also after it was changed here
    const moved = move(made, "plant", "p1", { dx: 3 });
    assert.deepEqual([moved.v, moved.mood, moved.plants[0].mist], [7, "jungle", { every: 2 }]);
});

test("every thing gets an id of its own, and good ones are kept", () => {
    const made = tidyDesign({ plants: [{}, { id: "p1" }, { id: "p1" }, { id: "<b>" }, { id: "rose" }] });
    const ids = made.plants.map(plant => plant.id);
    assert.equal(new Set(ids).size, 5);
    assert.equal(ids[1], "p1");
    assert.equal(ids[4], "rose");
});

test("a link can't reach what every object has", () => {
    tidyDesign(JSON.parse('{"__proto__": {"bad": 1}, "cabinet": {"__proto__": {"bad": 1}}, "plants": [{"__proto__": {"bad": 1}}]}'));
    assert.equal({}.bad, undefined);
});

test("no more than a design can hold", () => {
    const made = tidyDesign({ plants: Array.from({ length: 500 }, () => ({})) });
    assert.equal(made.plants.length, LIMITS.plants);
    const full = add(made, "plant", { name: "One more" });
    assert.equal(full.id, null);
    assert.equal(full.design, made);
});

test("the inside is never larger than the outside, and says whether it was measured", () => {
    const made = tidyDesign({ cabinet: { outside: { w: 80, d: 40, h: 120 }, inside: { w: 90, d: 30, h: 100 } } });
    assert.deepEqual(made.cabinet.inside, { w: 80, d: 30, h: 100 });
    assert.equal(made.cabinet.measured, true);
    assert.equal(tidyDesign({ cabinet: { outside: { w: 80, d: 40, h: 120 } } }).cabinet.measured, false);
});

test("shelves are kept from the lowest up, and the free space ends under the next one", () => {
    const made = tidyDesign({ cabinet, shelves: [{ id: "b", z: 80, thick: 2 }, { id: "a", z: 40, thick: 1 }] });
    assert.deepEqual(made.shelves.map(shelf => shelf.id), ["a", "b"]);
    assert.equal(ceilingOver(made, null), 39);
    assert.equal(ceilingOver(made, "a"), 78);
    assert.equal(ceilingOver(made, "b"), 110);
    const box = shelfBox(made, { ...made.shelves[0], gapBack: 3 });
    assert.deepEqual(box, { x0: 0, x1: 76, y0: 0, y1: 33, z0: 39, z1: 40 });
});

test("a lamp under a shelf follows it, and an upright one stands on its end", () => {
    const made = design({
        lights: [
            { id: "under", shelf: "high", length: 60, x: 38, y: 18, drop: 2 },
            { id: "corner", mount: "upright", x: 2, y: 2, z: 10, length: 50 }
        ]
    });
    const [under, corner] = made.lights.map(light => lampLine(made, light));
    assert.deepEqual([under.from, under.to], [[8, 18, 77.5], [68, 18, 77.5]]);
    assert.deepEqual([corner.from, corner.to], [[2, 2, 10], [2, 2, 60]]);
    const moved = move(made, "shelf", "high", { dz: 10 });
    assert.equal(lampLine(moved, moved.lights[0]).from[2], 87.5);
});

test("a plant's heights count its pot, and a trailing one hangs from the rim", () => {
    const made = design({ plants: [{ id: "p", shelf: "low", pot: 10, height: 25, trail: 30 }] });
    assert.deepEqual(plantHeights(made, made.plants[0]), { base: 40, rim: 49, top: 74, low: 19 });
});

// --- Changes ---

test("a change never touches the design it started from", () => {
    const before = frozen(design({ plants: [{ id: "p", shelf: "low" }], lights: [{ id: "l", shelf: "low" }], fans: [{ id: "f" }] }));
    add(before, "plant", { x: 5 });
    move(before, "plant", "p", { dx: 5, dy: 5 });
    turn(before, "light", "l");
    remove(before, "shelf", "low");
    duplicate(before, "fan", "f");
    setCabinet(before, { outside: { w: 40, d: 30, h: 60 } });
    setGlass(before, "left", true);
});

test("things stay inside the cabinet", () => {
    let made = design({ plants: [{ id: "p", pot: 12, x: 10, y: 10 }], lights: [{ id: "l", length: 60, width: 2, shelf: "low" }] });
    made = move(made, "plant", "p", { dx: 500, dy: -500 });
    assert.deepEqual([find(made, "plant", "p").x, find(made, "plant", "p").y], [70, 6]);
    made = move(made, "light", "l", { dx: 500 });
    assert.equal(find(made, "light", "l").x, 46);
    // One that is longer than the cabinet is put in the middle, and keeps its length
    made = update(made, "light", "l", { length: 120 });
    assert.deepEqual([find(made, "light", "l").x, find(made, "light", "l").length], [38, 120]);
    made = move(made, "shelf", "high", { dz: 999 });
    assert.equal(find(made, "shelf", "high").z, 110);
});

test("moving snaps only the way it moves", () => {
    const made = move(design({ plants: [{ id: "p", x: 20.3, y: 11.3 }] }), "plant", "p", { dx: 1 }, 0.5);
    assert.deepEqual([made.plants[0].x, made.plants[0].y], [21.5, 11.3]);
});

test("turning four times comes back to the start", () => {
    const start = design({ lights: [{ id: "l", mount: "upright", aim: [1, 1, 0] }, { id: "flat", length: 20 }] });
    let made = turn(start, "light", "flat");
    assert.equal(find(made, "light", "flat").along, "y");
    made = start;
    for (let i = 0; i < 4; i++)
        made = turn(made, "light", "l");
    assert.deepEqual(made, start);
});

test("taking a shelf away keeps its plants and its lamp", () => {
    const made = remove(design({
        plants: [{ id: "a", shelf: "high" }, { id: "b", shelf: "low" }],
        lights: [{ id: "l", shelf: "low" }, { id: "top", shelf: "high" }]
    }), "shelf", "low");
    assert.deepEqual(made.plants.map(plant => plant.shelf), ["high", null]);
    assert.deepEqual(made.lights.map(light => light.shelf), ["high", "high"]);
    const last = remove(made, "shelf", "high");
    assert.deepEqual(last.plants.map(plant => plant.shelf), [null, null]);
    assert.deepEqual(last.lights.map(light => light.shelf), [null, null]);
});

test("another cabinet keeps everything, and moves shelves only when they no longer fit", () => {
    const start = design({ plants: [{ id: "p", x: 70, y: 30, shelf: "high" }] });
    const taller = setCabinet(start, { outside: { w: 80, d: 40, h: 180 } });
    assert.deepEqual(taller.shelves.map(shelf => shelf.z), [40, 80]);
    const small = setCabinet(start, { outside: { w: 40, d: 30, h: 55 } });
    assert.deepEqual(small.shelves.map(shelf => shelf.z), [20, 40]);
    assert.deepEqual([small.plants[0].x, small.plants[0].y, small.plants[0].shelf], [34, 24, "high"]);
});

test("a copy stands beside the first", () => {
    const { design: made, id } = duplicate(design({ plants: [{ id: "p", name: "Hoya", x: 20, width: 20 }] }), "plant", "p");
    assert.notEqual(id, "p");
    assert.deepEqual([find(made, "plant", id).name, find(made, "plant", id).x], ["Hoya", 40]);
});

test("undo and redo, with a drag as one change", () => {
    const start = design({ plants: [{ id: "p", x: 20 }] });
    let history = startHistory(start);
    for (let i = 0; i < 5; i++)
        history = record(history, move(history.now, "plant", "p", { dx: 1 }), "drag p");
    history = settle(history);
    history = record(history, move(history.now, "plant", "p", { dx: 1 }), "drag p");
    assert.equal(history.now.plants[0].x, 26);
    history = undo(history);
    assert.equal(history.now.plants[0].x, 25);
    history = undo(history);
    assert.equal(history.now, start);
    assert.equal(undo(history), history);
    history = redo(redo(history));
    assert.equal(history.now.plants[0].x, 26);
    history = record(undo(history), setGlass(start, "left", true));
    assert.equal(redo(history), history);
});
