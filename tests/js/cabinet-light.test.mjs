import test from "node:test";
import assert from "node:assert/strict";

import { tidyDesign } from "../../src/Stikling.Web/wwwroot/js/cabinet/model.js";
import {
    PPFD_STARTS, levelOf, lightAt, lightField, plantLight, shelfLight, spread
} from "../../src/Stikling.Web/wwwroot/js/cabinet/light.js";

const near = (actual, expected, part = 0.02) =>
    assert.ok(Math.abs(actual - expected) <= Math.abs(expected) * part, `${actual} is not close to ${expected}`);

// A large room with walls that throw nothing back, so only the lamp counts
const open = { outside: { w: 400, d: 400, h: 400 }, inside: { w: 400, d: 400, h: 400 } };
const dark = field => ({ ...field, sources: field.sources.filter(source => source.mirror === null) });
const lamp = more => ({ id: "l", mount: "free", x: 200, y: 200, z: 300, length: 1, width: 1, beam: 120, ppf: 20, hours: 10, ...more });
const fieldOf = more => dark(lightField(tidyDesign({ cabinet: open, lights: [lamp(more)] })));

test("all the light of a lamp is somewhere around it", () => {
    for (const beam of [30, 60, 120, 180, 270, 360]) {
        const shine = spread(beam);
        const steps = 20000;
        let sum = 0;
        for (let i = 0; i < steps; i++) {
            const angle = (i + 0.5) * Math.PI / steps;
            sum += shine(Math.cos(angle)) * 2 * Math.PI * Math.sin(angle) * Math.PI / steps;
        }
        near(sum, 1, 0.001);
    }
});

test("the light is half at the edge of the beam", () => {
    for (const beam of [30, 60, 120])
        near(spread(beam)(Math.cos(beam / 2 * Math.PI / 180)) / spread(beam)(1), 0.5, 1e-9);
});

test("a small lamp gives the light the formula says, and a quarter at twice the distance", () => {
    const field = fieldOf();
    // Straight under a lamp with a 120 degree beam: output / (pi * distance squared)
    near(lightAt(field, [200, 200, 200]).flat, 20 / Math.PI);
    near(lightAt(field, [200, 200, 100]).flat, 20 / Math.PI / 4);
    // 45 degrees out it is a quarter of that, which is cos to the fourth
    near(lightAt(field, [300, 200, 200]).flat, 20 / Math.PI / 4);
});

test("a floor under a lamp gets all its light", () => {
    const field = fieldOf({ z: 20, length: 40 });
    let sum = 0;
    for (let x = 2.5; x < 400; x += 5)
        for (let y = 2.5; y < 400; y += 5)
            sum += lightAt(field, [x, y, 0]).flat * 0.05 * 0.05;
    near(sum, 20, 0.03);
});

test("a leaf at the side of an upright lamp gets more when it leans", () => {
    const field = fieldOf({ mount: "upright", length: 60, z: 150, aim: [0, 1, 0] });
    const beside = lightAt(field, [200, 230, 180]);
    assert.ok(beside.turned > beside.flat * 2);
    assert.ok(beside.from[1] < -0.9);
    // Behind it there is nothing
    assert.equal(lightAt(field, [200, 170, 180]).turned, 0);
    // Under a lamp that shines down there is nothing to lean for
    const under = lightAt(fieldOf(), [200, 200, 200]);
    near(under.turned, under.flat, 0.001);
});

test("the light of a day follows the hours", () => {
    const light = lightAt(fieldOf({ hours: 12 }), [200, 200, 250]);
    near(light.day, light.turned * 12 * 3600 / 1e6, 1e-6);
    assert.equal(lightAt(fieldOf({ hours: 0 }), [200, 200, 250]).turned, 0);
});

const small = more => tidyDesign({
    cabinet: { outside: { w: 80, d: 40, h: 120 }, inside: { w: 80, d: 40, h: 120 }, material: "metal", back: "metal", glass: ["front", "left", "right"], ...more?.cabinet },
    shelves: more?.shelves ?? [], lights: more?.lights ?? [{ length: 60, ppf: 30 }], plants: more?.plants ?? []
});
const under = design => lightAt(lightField(design), [40, 20, 20]).flat;

test("shelves stop light by what they are made of, and so does a plant on one", () => {
    const none = under(small());
    const through = kind => under(small({ shelves: [{ id: "s", z: 60, kind }] }));
    assert.equal(through("wood"), 0);
    near(through("glass"), none * 0.9, 0.01);
    assert.ok(through("wire") < through("glass"));
    const shaded = under(small({ shelves: [{ id: "s", z: 60, kind: "glass" }], plants: [{ shelf: "s", x: 40, y: 20, width: 30 }] }));
    assert.ok(shaded < through("glass") * 0.6);
    // Light comes through the gap at the back of a wooden shelf
    assert.ok(under(small({ shelves: [{ id: "s", z: 60, kind: "wood", gapBack: 10 }] })) > 0);
});

test("a wooden shelf also stops the light the walls throw back", () => {
    const design = small({ cabinet: { material: "white", back: "white", glass: [] }, shelves: [{ id: "s", z: 60, kind: "wood" }] });
    assert.equal(under(design), 0);
});

test("white walls give more light than dark ones, but never more than twice the lamp", () => {
    const metal = under(small());
    const white = under(small({ cabinet: { material: "white", back: "white", glass: [] } }));
    assert.ok(white > metal * 1.1);
    // The floor can't get more than the lamp gives
    const field = lightField(small({ cabinet: { material: "white", back: "white", glass: [] } }));
    let sum = 0;
    for (let x = 1; x < 80; x += 2)
        for (let y = 1; y < 40; y += 2)
            sum += lightAt(field, [x, y, 0]).flat * 0.02 * 0.02;
    assert.ok(sum < 30, `${sum} is more than the lamp gives`);
});

test("a lamp nobody knows the output of is left out and named, and a guess is marked", () => {
    const field = lightField(small({ lights: [{ id: "a", watts: null }, { id: "b", watts: 10 }] }));
    assert.deepEqual(field.unknown, ["a"]);
    assert.equal(field.guess, true);
    assert.equal(lightField(small()).guess, false);
});

test("two upright lamps in the front corners leave the middle darker than the corners", () => {
    const upright = x => ({ mount: "upright", x, y: 2, z: 0, length: 100, watts: 20, ppf: 40, aim: [0, 1, 0] });
    const field = lightField(small({ lights: [upright(2), upright(78)] }));
    const corner = lightAt(field, [8, 14, 50]).turned;
    const middle = lightAt(field, [40, 6, 50]).turned;
    assert.ok(middle < corner / 2, `${middle} is not under half of ${corner}`);
});

test("a plant's light lies between its darkest and brightest edge", () => {
    const design = small({ plants: [{ id: "p", x: 20, y: 20, width: 30, height: 40 }] });
    const light = plantLight(lightField(design), design, design.plants[0]);
    assert.ok(light.low <= light.ppfd && light.ppfd <= light.high && light.low > 0);
});

test("the light over a shelf is a grid from the front to the back, under what is above", () => {
    const design = small({ shelves: [{ id: "s", z: 100, kind: "glass" }, { id: "t", z: 110, kind: "glass" }] });
    const map = shelfLight(lightField(design), design, "s", { columns: 4, rows: 2 });
    assert.deepEqual([map.cells.length, map.cells[0].length], [2, 4]);
    assert.ok(map.z > 100 && map.z < 109.5);
    assert.ok(map.low <= map.mean && map.mean <= map.high);
});

test("the words follow the limits in LightGuess", () => {
    assert.equal(levelOf(0), "low");
    assert.equal(levelOf(PPFD_STARTS.medium), "medium");
    assert.equal(levelOf(PPFD_STARTS.bright), "bright");
    assert.equal(levelOf(PPFD_STARTS.sun), "sun");
});

test("a full cabinet is worked out quickly enough to follow a drag", () => {
    const design = small({
        shelves: [20, 45, 70, 95].map(z => ({ z, kind: "glass" })),
        lights: [20, 45, 70, 95].map(() => ({ length: 60, ppf: 30 })),
        plants: Array.from({ length: 30 }, (_, i) => ({ x: 5 + i * 2.4, y: 20 }))
    });
    const start = performance.now();
    const field = lightField(design);
    design.plants.forEach(plant => plantLight(field, design, plant));
    const took = performance.now() - start;
    console.log(`  ${field.sources.length} lamps and mirrors, 30 plants: ${took.toFixed(0)} ms`);
    assert.ok(took < 1500);
});

// The makers' own figures straight under one lamp. The sum may run low, never far above, so that nobody is told
// a plant gets enough when it doesn't. docs/dev/cabinet.md has where the figures are from.
test("the light under a real lamp is near what its maker says, and never far above it", () => {
    const under = (lamp, below, stated) => {
        const { flat } = lightAt(fieldOf({ length: 57, width: 2.5, ...lamp }), [200, 200, 300 - below]);
        assert.ok(flat > stated * 0.6 && flat < stated * 1.1, `${Math.round(flat)} at ${below} cm against ${stated}`);
    };
    under({ ppf: 24 }, 10, 215.6);
    under({ ppf: 24 }, 30.5, 84);
    under({ ppf: 38 }, 30.5, 120);
});

test("the light in a tent with mirror walls is near the map its maker measured", () => {
    const tent = { w: 122, d: 61, h: 200 };
    const field = lightField(tidyDesign({
        cabinet: { outside: tent, inside: tent, material: "mirror", back: "mirror", glass: [] },
        lights: [{ mount: "free", x: 61, y: 30, z: 40.6, length: 60, width: 25, beam: 120, ppf: 608.5 }]
    }));
    const map = [[3, 58, 371], [30, 58, 733], [61, 58, 792], [3, 30, 413], [30, 30, 902], [61, 30, 959]];
    for (const [x, y, stated] of map)
        near(lightAt(field, [x, y, 0]).flat, stated, 0.3);
});
