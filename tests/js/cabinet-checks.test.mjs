import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";

import { tidyDesign } from "../../src/Stikling.Web/wwwroot/js/cabinet/model.js";
import {
    LIGHTS, SHELVES, WALLS, catalogueErrors, designFrom, lightKind, outputOf, readCatalogue, shelfKind, wallKind
} from "../../src/Stikling.Web/wwwroot/js/cabinet/catalogue.js";
import { levelOf, lightField, plantLight } from "../../src/Stikling.Web/wwwroot/js/cabinet/light.js";
import { check, plantKg, power, shelfKg } from "../../src/Stikling.Web/wwwroot/js/cabinet/checks.js";

const cabinet = {
    outside: { w: 80, d: 40, h: 50 }, inside: { w: 76, d: 36, h: 48 }, material: "metal", back: "metal", glass: ["front", "left", "right"]
};
const design = more => tidyDesign({ cabinet, ...more });
const codes = made => check(made).map(line => line.code);
const line = (made, code) => check(made).find(one => one.code === code);
const has = (made, code) => assert.ok(codes(made).includes(code), `${code} is missing from ${codes(made)}`);
const hasNot = (made, code) => assert.ok(!codes(made).includes(code), `${code} is there`);
const fine = { pot: 10, height: 15, width: 15 };

test("an empty cabinet that was measured has nothing to say", () => assert.deepEqual(codes(design()), []));

test("the most important lines come first", () => {
    const ranks = check(design({
        cabinet: { ...cabinet, outside: { w: 80, d: 40, h: 160 }, inside: { w: 76, d: 36, h: 150 }, material: "wood" },
        shelves: [{ id: "s", z: 100, maxKg: 1 }],
        lights: [{ watts: 10, hours: 20 }],
        plants: [{ shelf: "s", pot: 25, height: 90 }, { shelf: "s", pot: 25 }]
    })).map(one => ["stop", "look", "tip"].indexOf(one.level));
    assert.ok(ranks.length > 5);
    assert.deepEqual(ranks, [...ranks].sort());
});

test("a tall and shallow cabinet has to be fixed to the wall, and a low one doesn't", () => {
    has(design({ cabinet: { ...cabinet, outside: { w: 80, d: 40, h: 160 } } }), "cabinet.fixToWall");
    hasNot(design(), "cabinet.fixToWall");
});

test("an inside nobody measured is said out loud", () =>
    has(design({ cabinet: { outside: cabinet.outside } }), "cabinet.notMeasured"));

test("wood gets a line about damp once there are plants in it", () => {
    const wood = { ...cabinet, material: "wood", back: "wood" };
    hasNot(design({ cabinet: wood }), "cabinet.dampWood");
    has(design({ cabinet: wood, plants: [fine] }), "cabinet.dampWood");
    has(design({ shelves: [{ kind: "wood", z: 20 }], plants: [fine] }), "cabinet.dampWood");
    hasNot(design({ plants: [fine] }), "cabinet.dampWood");
});

test("lamps and fans bring the line about cords", () => {
    has(design({ fans: [{}] }), "cabinet.cords");
    hasNot(design({ plants: [fine] }), "cabinet.cords");
});

test("the load of a shelf is counted from the pots that stand on it", () => {
    const on = (pots, maxKg) => design({
        shelves: [{ id: "s", z: 20, maxKg }],
        plants: Array.from({ length: pots }, (_, i) => ({ ...fine, pot: 15, shelf: "s", x: 10 + i * 18 }))
    });
    const one = shelfKg(on(1, 9), "s");
    assert.ok(one > 1 && one < 3, `a 15 cm pot is ${one} kg`);
    assert.equal(shelfKg(on(3, 9), "s"), one * 3);
    hasNot(on(3, 9), "shelf.tooHeavy");
    has(on(4, one * 3.5), "shelf.tooHeavy");
    has(on(3, one * 3.2), "shelf.nearlyFull");
    // A shelf without a known limit never looks safe
    has(on(1, null), "shelf.loadUnknown");
    hasNot(on(0, null), "shelf.loadUnknown");
    // One that hangs doesn't weigh on it
    assert.equal(shelfKg(design({ shelves: [{ id: "s", z: 20 }], plants: [{ shelf: "s", z: 40 }] }), "s"), 0);
    assert.ok(plantKg({ pot: 20, potHeight: 18 }) > plantKg({ pot: 10, potHeight: 9 }) * 7);
});

test("a plant that is too tall says by how much", () => {
    const made = height => design({ shelves: [{ id: "s", z: 30, thick: 1 }], plants: [{ ...fine, height }] });
    hasNot(made(20), "plant.tooTall");
    assert.deepEqual(line(made(24), "plant.tooTall").values, { over: 4 });
    has(design({ shelves: [{ z: 5 }], plants: [fine] }), "plant.potTooTall");
});

test("plants that are too wide, too close or on top of each other", () => {
    has(design({ plants: [{ ...fine, pot: 40 }] }), "plant.potTooWide");
    has(design({ plants: [{ ...fine, width: 30, x: 8 }] }), "plant.touchesGlass");
    const two = apart => design({ plants: [{ ...fine, width: 20, x: 20 }, { ...fine, width: 20, x: 20 + apart }] });
    has(two(5), "plant.potsOverlap");
    has(two(12), "plant.crowded");
    hasNot(two(16), "plant.crowded");
    // On two shelves they aren't in each other's way
    hasNot(design({ shelves: [{ id: "s", z: 25 }], plants: [{ ...fine, x: 20 }, { ...fine, x: 20, shelf: "s" }] }), "plant.potsOverlap");
});

test("a trailing plant that reaches further than the bottom", () => {
    has(design({ shelves: [{ id: "s", z: 25 }], plants: [{ ...fine, shelf: "s", trail: 50 }] }), "plant.hangsTooFar");
    hasNot(design({ shelves: [{ id: "s", z: 25 }], plants: [{ ...fine, shelf: "s", trail: 20 }] }), "plant.hangsTooFar");
});

test("a plant is told when it gets less or more light than it likes", () => {
    const made = (ppf, likes) => design({ lights: [{ length: 60, ppf }], plants: [{ ...fine, x: 38, y: 18, likes }] });
    assert.equal(line(made(1, "bright"), "plant.tooDark").values.level, "low");
    has(made(200, "low"), "plant.tooBright");
    assert.equal(line(made(200, "low"), "plant.tooBright").level, "look");
    // Medium light for a plant that likes low is no more than growers advise under lamps
    const medium = made(20, "low");
    assert.equal(levelOf(plantLight(lightField(medium), medium, medium.plants[0]).ppfd), "medium");
    hasNot(medium, "plant.tooBright");
    // Nothing is said about a plant nobody knows the wishes of, or one a newer version knows
    for (const likes of [undefined, "moonlight"])
        assert.ok(!codes(made(1, likes)).some(code => code.startsWith("plant.too")));
});

test("without a known output there is no word about the light", () => {
    const made = design({ lights: [{ watts: null }], plants: [{ ...fine, likes: "bright" }] });
    has(made, "light.outputUnknown");
    hasNot(made, "plant.tooDark");
    has(design({ lights: [{ watts: 10 }] }), "light.outputGuessed");
    hasNot(design({ lights: [{ watts: 10, ppf: 20 }] }), "light.outputGuessed");
});

test("lamps that are too long, too close or on too long", () => {
    has(design({ lights: [{ length: 90 }] }), "light.tooLong");
    has(design({ lights: [{ length: 60, mount: "upright" }] }), "light.tooLong");
    has(design({ lights: [{ hours: 18 }] }), "light.longDay");
    has(design({ lights: [{}], plants: [{ ...fine, height: 36 }] }), "plant.closeToLamp");
    hasNot(design({ lights: [{}], plants: [fine] }), "plant.closeToLamp");
    has(design({ plants: [fine] }), "light.none");
});

test("still air is noticed once there are plants", () => {
    has(design({ plants: [fine] }), "air.noFan");
    hasNot(design({ plants: [fine], fans: [{}] }), "air.noFan");
    has(design({ shelves: [{ z: 25 }], plants: [fine] }), "air.shelfShutsOff");
    hasNot(design({ shelves: [{ z: 25, gapBack: 3 }], plants: [fine] }), "air.shelfShutsOff");
    hasNot(design({ shelves: [{ z: 25, kind: "wire" }], plants: [fine] }), "air.shelfShutsOff");
});

test("the power counts watts and hours, and says what is missing", () => {
    const made = design({ lights: [{ watts: 20, hours: 12 }, { watts: null }], fans: [{ watts: 2, hours: 24 }] });
    const sum = power(made, 2.5);
    assert.equal(sum.watts, 22);
    assert.ok(Math.abs(sum.kwhDay - 0.288) < 1e-9);
    assert.ok(Math.abs(sum.costMonth - 0.288 * 30 * 2.5) < 1e-9);
    assert.equal(sum.unknown, 1);
    assert.equal(power(made).costMonth, null);
});

// --- The kinds and the catalogue ---

test("a kind nobody knows falls back, and never to one that lets more through", () => {
    assert.equal(shelfKind("cloud").passes, 0);
    assert.equal(wallKind("constructor"), WALLS.other);
    assert.equal(lightKind(undefined), LIGHTS.bar);
    assert.ok(Object.values(SHELVES).every(shelf => shelf.passes >= 0 && shelf.passes <= 1));
    assert.ok(Object.values(WALLS).every(wall => wall.back >= 0 && wall.back < 1));
});

test("a lamp's stated output is used before a guess from its watts", () => {
    assert.deepEqual(outputOf({ kind: "bar", ppf: 30, watts: 10 }), { ppf: 30, guess: false });
    assert.equal(outputOf({ kind: "bar", ppf: null, watts: 10 }).guess, true);
    assert.equal(outputOf({ kind: "bar", ppf: null, watts: null }), null);
});

const file = new URL("../../src/Stikling.Web/wwwroot/data/cabinets.json", import.meta.url);

test("everything in the catalogue is whole and has a source", async () =>
    assert.deepEqual(catalogueErrors(JSON.parse(await readFile(file, "utf8"))), []));

test("every cabinet in the catalogue makes a design with nothing wrong in it", async () => {
    const { cabinets } = readCatalogue(JSON.parse(await readFile(file, "utf8")));
    for (const one of cabinets.values()) {
        const made = designFrom(one, "Test");
        assert.equal(made.cabinet.model, one.id);
        assert.deepEqual(tidyDesign(made), made);
        for (const code of ["shelf.overlaps", "shelf.outside"])
            hasNot(made, code);
    }
});

test("mistakes in the catalogue are found", () => {
    const bad = {
        cabinets: [{ id: "A b", name: "", sources: ["http://x"], checked: "today", outside: { w: 1 }, inside: {}, glass: ["under"], material: "x", back: "x", shelf: {} }],
        lamps: [{ id: "l", name: "L", sources: ["https://x.example/a"], checked: "2026-12-31", kind: "torch", length: 0, watts: 1, ppf: 0 }]
    };
    const errors = catalogueErrors(bad);
    assert.ok(errors.length >= 11, errors.join("\n"));
    assert.ok(errors.includes("plants is missing"));
});
