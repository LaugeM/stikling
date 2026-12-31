import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const at = name => new URL(`../../src/Stikling.Web/wwwroot/js/cabinet/${name}.js`, import.meta.url);
const { ceilingOver, lampLine, shelfOf, tidyDesign } = await import(at("model"));
const { readCatalogue } = await import(at("catalogue"));
const { update } = await import(at("edit"));
const { check } = await import(at("checks"));
const { DAY_STARTS, lightAt, lightField } = await import(at("light"));
const { fromLink, keep, kept, placeOf, toLink } = await import(at("share"));
const { drawFront } = await import(at("view-front"));
const {
    BACKS, CORNERS, FAN_SPOTS, FINISHES, LAMPS, SHELF_KINDS, addFan, addLamp, addShelf, chooseCabinet, chooseLamp, fanSpot, finishOf, firstDesign,
    lampOf, lampOnEachShelf, lampReach, lampsInCorners, levels, moveShelf, plantRoom, putFan, putLamp, resize, resizeInside, setLampLength, shelfRange,
    shelfSuits, spotOf, spreadShelves
} = await import(at("planner"));
const catalogue = readCatalogue(JSON.parse(readFileSync(new URL("../../src/Stikling.Web/wwwroot/data/cabinets.json", import.meta.url), "utf8")));
const codes = design => check(design).map(line => line.code);

test("the first cabinet is tidy, complete and without plants", () => {
    const design = firstDesign();
    assert.deepEqual(tidyDesign(design), design);
    assert.deepEqual([design.shelves.length, design.lights.length, design.fans.length, design.plants.length], [3, 4, 1, 0]);
    assert.equal(finishOf(design.cabinet), "teak");
    assert.ok(!codes(design).some(code => /outside|overlaps|tooLong/.test(code)));
    // Something that gives every shelf too little light is a poor example
    const field = lightField(design);
    assert.ok(levels(design).every(id => shelfSuits(field, design, id).most > 0));
});

test("an empty cabinet gets the advice that isn't about a plant", () => {
    const design = tidyDesign({ cabinet: { material: "wood", outside: { w: 80, d: 40, h: 160 } }, shelves: [{ z: 60 }] });
    for (const code of ["light.none", "air.noFan", "air.shelfShutsOff", "cabinet.dampWood", "cabinet.fixToWall", "cabinet.notMeasured"])
        assert.ok(codes(design).includes(code), code);
    const open = codes({ ...design, cabinet: { ...design.cabinet, doors: 0 } });
    assert.ok(!open.includes("air.noFan") && !open.includes("air.shelfShutsOff"));
});

test("every cabinet in the catalogue can be chosen, with the lamps and the fan kept inside it", () => {
    for (const model of catalogue.cabinets.values()) {
        const design = chooseCabinet(lampsInCorners(firstDesign()), model), { w, h } = design.cabinet.inside;
        assert.equal(design.cabinet.model, model.id);
        assert.equal(design.lights.length, 2);
        for (const light of design.lights) {
            const { from, to } = lampLine(design, light);
            assert.ok(from[0] >= 0 && to[0] <= w && from[2] >= 0 && (to[2] <= h || light.length > h), model.id);
        }
        assert.ok(finishOf(design.cabinet) !== null);
    }
});

test("a new outside keeps the walls as thick as they were, and is a cabinet of your own", () => {
    const design = resize(chooseCabinet(firstDesign(), null), { w: 100 });
    assert.deepEqual([design.cabinet.outside.w, design.cabinet.inside.w, design.cabinet.model], [100, 96, null]);
    assert.equal(resizeInside(design, { w: 90 }).cabinet.inside.w, 90);
    const low = resize(design, { h: 90 });
    assert.ok(low.shelves.every(shelf => shelf.z <= low.cabinet.inside.h));
});

test("lamps and fans keep their places when the size changes", () => {
    const corners = resize(lampsInCorners(firstDesign()), { w: 120, h: 110 }), { w } = corners.cabinet.inside;
    assert.deepEqual(corners.lights.map(light => [spotOf(corners, light), light.length]), [["front-left", 90], ["front-right", 90]]);
    assert.ok(Math.abs(corners.lights[0].x + corners.lights[1].x - w) < 0.01, "both are as close to their side");
    assert.equal(corners.fans[0].x, w / 2);
    const over = resize(lampOnEachShelf(firstDesign()), { w: 40 });
    assert.ok(over.lights.every(light => light.length === 30 && light.x === over.cabinet.inside.w / 2));
    assert.ok(resize(over, { w: 130 }).lights.every(light => light.length === 120));
    // One that was moved by hand stays there
    const moved = update(lampsInCorners(firstDesign()), "light", "l1", { x: 12 });
    assert.equal(resize(moved, { w: 120 }).lights[0].x, 12);
    // A model has the length it has
    const model = chooseLamp(lampsInCorners(firstDesign()), "l1", [...catalogue.lamps.values()].find(lamp => lamp.length > 50).id, catalogue.lamps);
    assert.equal(resize(model, { h: 60 }).lights[0].length, model.lights[0].length);
});

test("a cabinet with other shelves has a lamp over each when the first had", () => {
    for (const model of catalogue.cabinets.values()) {
        const design = chooseCabinet(lampOnEachShelf(firstDesign()), model), { w } = design.cabinet.inside;
        assert.equal(design.lights.length, design.shelves.length + 1, model.id);
        assert.equal(new Set(design.lights.map(light => light.shelf)).size, design.lights.length, model.id);
        assert.ok(design.lights.every(light => light.length <= w), model.id);
    }
});

test("shelves can be added, spread out and moved without passing each other", () => {
    let design = firstDesign();
    design = addShelf(design).design;
    assert.equal(design.shelves.length, 4);
    design = spreadShelves(design);
    const rooms = levels(design).map(id => ceilingOver(design, id) - (shelfOf(design, id)?.z ?? 0));
    assert.ok(Math.max(...rooms) - Math.min(...rooms) < 2);
    const middle = design.shelves[1].id, [low, high] = shelfRange(design, middle);
    assert.equal(shelfOf(moveShelf(design, middle, 400), middle).z, high);
    assert.equal(shelfOf(moveShelf(design, middle, 0), middle).z, low);
    assert.deepEqual(moveShelf(design, middle, 400).shelves.map(shelf => shelf.id), design.shelves.map(shelf => shelf.id));
});

test("a lamp and a fan are where they were put", () => {
    const design = firstDesign(), { id } = design.lights[0];
    for (const spot of ["top", design.shelves[1].id, ...CORNERS]) {
        const put = putLamp(design, id, spot);
        assert.equal(spotOf(put, put.lights[0]), spot);
    }
    for (const spot of FAN_SPOTS)
        assert.equal(fanSpot(design, putFan(design, design.fans[0].id, spot).fans[0]), spot);
    // A lamp in a corner shines into the cabinet
    const { aim } = putLamp(design, id, "back-right").lights[0];
    assert.ok(aim[0] < 0 && aim[1] < 0 && Math.abs(aim[2]) < 1e-9);
    assert.equal(lampOnEachShelf(design).lights.length, 4);
    assert.equal(lampsInCorners(lampOnEachShelf(design)).lights.length, 2);
    assert.equal(addFan(design, "top").design.fans.length, 2);
});

test("a new lamp fits where it is put", () => {
    const narrow = resize(firstDesign(), { w: 32 }), { design, id } = addLamp(narrow, "top"), lamp = design.lights.find(light => light.id === id);
    assert.ok(lamp.length <= design.cabinet.inside.w);
});

test("a lamp under a shelf gives the shelf below it light, and the bands follow the hours", () => {
    const design = lampOnEachShelf(firstDesign()), field = lightField(design), [top] = levels(design);
    const suits = shelfSuits(field, design, top);
    assert.equal(suits.bands.length, suits.columns * suits.rows);
    assert.ok(Math.abs(suits.share.reduce((a, b) => a + b) - 1) < 1e-9);
    const long = { ...design, lights: design.lights.map(light => ({ ...light, hours: 16 })) }, short = { ...design, lights: design.lights.map(light => ({ ...light, hours: 4 })) };
    assert.ok(shelfSuits(lightField(long), long, top).most > shelfSuits(lightField(short), short, top).most);
    const dark = { ...design, lights: [] };
    assert.equal(shelfSuits(lightField(dark), dark, null).most, 0);
});

test("another lamp stays in the same place and fits there", () => {
    const start = addLamp({ ...firstDesign(), lights: [] }, "front-left").design, { id } = start.lights[0], { lamps: lights } = catalogue;
    for (const choice of [...Object.keys(LAMPS), ...lights.keys()]) {
        const design = chooseLamp(start, id, choice, lights), [light] = design.lights;
        assert.equal(spotOf(design, light), "front-left", choice);
        assert.equal(lampOf(light, lights), choice);
        assert.ok(light.watts > 0, choice);
        assert.deepEqual(tidyDesign(design), design, choice);
    }
    assert.equal(chooseLamp(start, id, "nothing", lights), start);
    assert.equal(chooseLamp(start, "l99", "bar", lights), start);
});

test("a longer lamp has more watts, and is no longer the model it was", () => {
    const start = addLamp({ ...firstDesign(), lights: [] }, "top").design, { id } = start.lights[0];
    const model = chooseLamp(start, id, [...catalogue.lamps.keys()][0], catalogue.lamps), [before] = model.lights;
    const longer = setLampLength(model, id, before.length * 2), [light] = longer.lights;
    assert.equal(light.length, before.length * 2);
    assert.equal(light.watts, Math.round(before.watts * 2));
    assert.deepEqual([light.model, light.ppf], [null, null]);
    assert.equal(spotOf(longer, light), "top");
});

test("a lamp over a shelf takes some of the room for plants", () => {
    const bare = { ...firstDesign(), lights: [] }, lit = lampOnEachShelf(bare), [lowest] = bare.shelves;
    assert.ok(plantRoom(lit, null) < plantRoom(bare, null));
    assert.ok(plantRoom(lit, lowest.id) < plantRoom(bare, lowest.id));
    assert.equal(plantRoom(lampsInCorners(bare), null), plantRoom(bare, null));
});

test("the light is drawn finer than it is worked out, without new extremes", () => {
    const design = firstDesign(), field = lightField(design), rough = shelfSuits(field, design, null, { finer: 1 }), fine = shelfSuits(field, design, null);
    assert.equal(fine.bands.length, rough.bands.length * 16);
    assert.ok(Math.max(...fine.bands) <= Math.max(...rough.bands) && Math.min(...fine.bands) >= Math.min(...rough.bands));
    assert.ok(Math.abs(fine.mean - rough.mean) < rough.mean * 0.05);
    const single = shelfSuits(field, design, null, { columns: 1, rows: 1 });
    assert.ok(single.bands.every(band => band === single.bands[0]));
});

test("the choices are kinds the rest knows", () => {
    for (const { id, material, color } of FINISHES)
        assert.equal(finishOf(tidyDesign({ cabinet: { material, color } }).cabinet), id);
    assert.equal(finishOf(tidyDesign({ cabinet: { material: "wood", color: "#123456" } }).cabinet), null);
    assert.equal(tidyDesign({ cabinet: { color: "red" } }).cabinet.color, null);
    assert.ok(BACKS.length && Object.values(SHELF_KINDS).every(thick => thick > 0));
});

test("a link opens the same design, and a broken one opens none", async () => {
    const design = { ...firstDesign(), name: "Mit skab æøå 🌿" }, link = await toLink(design), opened = await fromLink(`#${link}`);
    assert.ok(link.length < 1200, String(link.length));
    assert.equal(opened.name, design.name);
    assert.deepEqual(opened.shelves, design.shelves);
    assert.deepEqual(opened.cabinet, design.cabinet);
    assert.equal(await toLink(opened), link);
    for (const bad of ["", "#", "#cabinet=", "#cabinet=!!", "#cabinet=AAAA", "#plain=bm9wZQ", "#plain=W10", "#guides", `#cabinet=${"A".repeat(50000)}`])
        assert.equal(await fromLink(bad), null, bad.slice(0, 20));
});

test("a link that unpacks to far more than a design is turned down", async () => {
    const bytes = new TextEncoder().encode(JSON.stringify({ name: "a".repeat(2_000_000) }));
    const packed = new Uint8Array(await new Response(new Blob([bytes]).stream().pipeThrough(new CompressionStream("deflate-raw"))).arrayBuffer());
    assert.equal(await fromLink(`#cabinet=${Buffer.from(packed).toString("base64url")}`), null);
});

test("the measured drawing has every part, and nobody else's markup", () => {
    const design = { ...lampOnEachShelf(firstDesign()) }, field = lightField(design);
    const words = { length: cm => `${cm} cm`, number: String, name: () => `<b>"x"`, light: () => ["<i>", "Room"] };
    const { markup, box } = drawFront(design, { suits: levels(design).map(id => shelfSuits(field, design, id)), selected: "s2", words });
    for (const part of [...design.shelves, ...design.lights, ...design.fans])
        assert.ok(markup.includes(`data-id="${part.id}"`));
    assert.ok(!markup.includes("<b>") && !markup.includes("<i>") && !/NaN|undefined/.test(markup));
    assert.ok(box.every(Number.isFinite));
});

test("the letters on the measured drawing are as large as asked", () => {
    const words = { length: String, number: String, name: () => "Part", light: () => ["Low light"] };
    const small = drawFront(firstDesign(), { words }), large = drawFront(firstDesign(), { words, least: 8 });
    assert.ok(large.markup.includes("8") && large.box[2] > small.box[2], "larger letters get more room around the cabinet");
});

test("a shelf with no room over or under it stays where it is", () => {
    let design = { ...firstDesign(), shelves: [] };
    for (let i = 0; i < 12; i++)
        design = addShelf(design).design;
    design = resize(design, { h: 30 });
    for (const { id, z } of design.shelves)
        for (const to of [z - 5, z + 5]) {
            const heights = moveShelf(design, id, to).shelves;
            assert.deepEqual(heights.map(shelf => shelf.id), design.shelves.map(shelf => shelf.id), `${id} to ${to}`);
        }
});

test("a link someone wrote by hand gives a cabinet with everything inside it", async () => {
    const { w, d, h } = firstDesign().cabinet.inside, design = firstDesign();
    design.shelves[2] = { ...design.shelves[2], z: 390 };
    design.lights[0] = { ...design.lights[0], x: 390, y: 390, z: 390 };
    design.fans[0] = { ...design.fans[0], x: 390, y: 390, z: 390 };
    const read = await fromLink(await toLink(design));
    assert.ok(read.shelves.every(shelf => shelf.z <= h));
    for (const thing of [...read.lights, ...read.fans])
        assert.ok(thing.x <= w && thing.y <= d && thing.z <= h, thing.id);
});

test("a lamp says how close each kind of plants must be, and when it is too weak", () => {
    const design = firstDesign(), id = design.lights[0].id, reach = more => lampReach(update(design, "light", id, more), id);
    const [low, medium, bright] = reach({ watts: 20, hours: 12 });
    assert.ok(low > medium && medium > bright && bright >= 5, `${low} ${medium} ${bright}`);
    assert.deepEqual(reach({ watts: 1, hours: 6 }), [null, null, null, null]);
    assert.ok(reach({ watts: 20, hours: 16 })[1] > medium);
    assert.deepEqual(reach({ watts: 1000 }), [Infinity, Infinity, Infinity, Infinity]);
    // It is about the lamp, so neither a shelf in the way nor the other lamps change it
    assert.deepEqual(lampReach({ ...design, lights: [design.lights[0]], shelves: design.shelves.map(shelf => ({ ...shelf, kind: "wood" })) }, id), lampReach(design, id));
    assert.equal(lampReach(design, "none"), null);
});

test("the light at the distance a lamp is given is enough", () => {
    for (const design of [firstDesign(), lampsInCorners(firstDesign())]) {
        const [lamp] = design.lights, alone = { ...design, lights: [lamp] }, field = { ...lightField(alone), shelves: [] }, { from, to, aim } = lampLine(alone, lamp);
        const day = far => lightAt(field, from.map((value, i) => (value + to[i]) / 2 + aim[i] * far)).day;
        lampReach(design, lamp.id).forEach((far, i) => {
            if (far === null || far === Infinity)
                return;
            assert.ok(day(far) >= DAY_STARTS[i] && day(far + 1) < DAY_STARTS[i], `${far} cm`);
        });
    }
});

test("lamps with far too many points don't hold the page up", () => {
    const { lights } = firstDesign(), huge = { ...lights[0], length: 400, width: 100 };
    const field = lightField(tidyDesign({ ...firstDesign(), lights: Array.from({ length: 40 }, (_, i) => ({ ...huge, id: `l${i + 1}` })) }));
    const plain = lightField(tidyDesign({ ...firstDesign(), lights: Array.from({ length: 40 }, (_, i) => ({ ...huge, length: 1, width: 1, id: `l${i + 1}` })) }));
    const points = ({ sources }) => sources.reduce((sum, source) => sum + source.points.length, 0);
    assert.ok(points(field) <= points(plain) * 600 / 40);
});

test("changes to a cabinet from a link never take the place of someone's own", () => {
    assert.equal(placeOf("#cabinet=a", { own: null }), "own");
    assert.equal(placeOf("#cabinet=a", { own: "cabinet=a" }), "own");
    assert.equal(placeOf("#cabinet=b", { own: "cabinet=a" }), "copy");
});

test("the browser keeps the last cabinet, and goes on when it can't", () => {
    const had = Object.getOwnPropertyDescriptor(globalThis, "localStorage"), set = value => Object.defineProperty(globalThis, "localStorage", { value, configurable: true });
    try {
        const store = new Map();
        set({ getItem: key => store.get(key) ?? null, setItem: (key, value) => store.set(key, value) });
        const none = { own: null, copy: null, last: "own" };
        assert.deepEqual(kept(), none);
        keep("own", "cabinet=a");
        assert.deepEqual(kept(), { own: "cabinet=a", copy: null, last: "own" });
        keep("copy", "cabinet=b");
        keep("copy", "cabinet=c");
        assert.deepEqual(kept(), { own: "cabinet=a", copy: "cabinet=c", last: "copy" });
        keep("own", "cabinet=d");
        assert.deepEqual(kept(), { own: "cabinet=d", copy: "cabinet=c", last: "own" });
        for (const bad of ["{", "null", "7", '{"own":{"a":1},"copy":3,"last":"copy"}']) {
            store.set("stikling-cabinet", bad);
            assert.deepEqual(kept(), none, bad);
        }
        const refuse = () => { throw new Error("Not allowed"); };
        set({ getItem: refuse, setItem: refuse });
        keep("own", "cabinet=a");
        assert.deepEqual(kept(), none);
    } finally {
        if (had)
            Object.defineProperty(globalThis, "localStorage", had);
        else
            delete globalThis.localStorage;
    }
});
