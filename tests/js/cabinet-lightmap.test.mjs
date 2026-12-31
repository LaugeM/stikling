import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

import { tidyDesign } from "../../src/Stikling.Web/wwwroot/js/cabinet/model.js";
import { DAY_STARTS, bandOf, lightAt, lightField } from "../../src/Stikling.Web/wwwroot/js/cabinet/light.js";
import { wordPlaces } from "../../src/Stikling.Web/wwwroot/js/cabinet/contours.js";
import {
    LIMITS, PLAIN, START, best, correction, facing, fromLink, lampOf, lampsFrom, lightOver, luxAt, measured, seat, spreadOut, tidyMap, toLink, verdict
} from "../../src/Stikling.Web/wwwroot/js/cabinet/lightmap.js";

const models = JSON.parse(readFileSync(new URL("../../src/Stikling.Web/wwwroot/data/cabinets.json", import.meta.url), "utf8")).lamps;
const lamps = lampsFrom(models);
const mapOf = more => tidyMap({ ...START, ...more }, lamps);
const lightOf = (map, x, y, z = 0) => lightOver(map, lampOf(map, lamps), 1, 1, () => [x, y, z])[0];

test("the map gives the same light as the cabinet planner", () => {
    for (const lamp of ["bar-60", "panel-30", "bulb"]) for (const side of [false, true]) {
        const map = mapOf({ lamp, W: 80, D: 40, watts: PLAIN[lamp].watts, side, height: side ? 22 : 18, places: side ? [[0, 0], [80, 12]] : [[25, 12], [55, 28]] });
        const { kind, length, width, watts, beam } = lampOf(map, lamps);
        const design = tidyDesign({
            cabinet: { outside: { w: 82, d: 42, h: 142 }, inside: { w: 80, d: 40, h: 140 } },
            lights: map.places.map(place => {
                const [x, y] = side ? seat(map, { length, width }, place) : place;
                return {
                    kind, mount: "free", along: side ? "z" : "x", x, y, z: 40 + map.height - (side ? length / 2 : 0),
                    length, width, watts, ppf: null, beam, aim: side ? [...facing(map, place), 0] : [0, 0, -1], hours: 12
                };
            })
        });
        const field = lightField(design);
        field.sources = field.sources.filter(source => source.mirror === null);
        const off = [];
        for (let x = 5; x < 80; x += 10) for (let y = 5; y < 40; y += 10) {
            const there = lightAt(field, [x, y, 40]), planner = (side ? there.turned : there.flat) * 0.0036 * 12;
            off.push(Math.abs(planner - lightOf(map, x, y)) / planner);
        }
        const average = off.reduce((sum, part) => sum + part) / off.length;
        assert.ok(average < 0.04 && Math.max(...off) < 0.12, `${lamp} ${side ? "at the side" : "over"}: ${average} on average, ${Math.max(...off)} at most`);
    }
});

test("walls throw light back, and a white one more than wood", () => {
    const at = around => lightOf(mapOf({ around, side: true, height: 22, places: [[0, 20]] }), 70, 20);
    assert.ok(at("wood") > at("open"));
    assert.ok(at("white") > at("wood"));
});

test("a lamp at the side shines straight out from its wall, and at the middle from a corner", () => {
    const shelf = { W: 80, D: 40 };
    assert.deepEqual(facing(shelf, [0, 20]), [1, 0]);
    assert.deepEqual(facing(shelf, [80, 20]), [-1, 0]);
    assert.deepEqual(facing(shelf, [40, 40]), [0, -1]);
    const [x, y] = facing(shelf, [80, 0]);
    assert.ok(x < 0 && y > 0);
});

test("a wide lamp in a corner keeps both its ends on the shelf", () => {
    const map = mapOf({ lamp: "panel-30", side: true, places: [[0, 0]] }), lamp = lamps.get("panel-30");
    const [x, y] = seat(map, lamp, [0, 0]), [ax, ay] = facing(map, [0, 0]);
    assert.ok(x - Math.abs(ay) * lamp.width / 2 >= -1e-9);
    assert.ok(y - Math.abs(ax) * lamp.width / 2 >= -1e-9);
});

test("lamps start spread out, on the shelf, and at the side they start at an edge", () => {
    for (const lamp of lamps.keys()) for (const side of [false, true]) for (const [W, D] of [[80, 40], [30, 60], [200, 120], [20, 15]]) for (let many = 1; many <= 4; many++) {
        const places = spreadOut(mapOf({ lamp, side, W, D }), lamps, many);
        assert.equal(places.length, many);
        for (const [x, y] of places) {
            assert.ok(x >= 0 && x <= W && y >= 0 && y <= D);
            if (side)
                assert.ok(x === 0 || x === W || y === 0 || y === D);
        }
    }
});

test("a link gives the same map back", () => {
    for (const more of [
        {}, { side: true, around: "white", height: 25, places: [[0, 0], [80, 0]] },
        { lamp: models[0].id, watts: 33, across: true, W: 60, D: 45.5, hours: 9, places: [[10, 20], [30, 22.5], [50, 1]] },
        { lux: 4200, pin: [12, 30] }, { lux: 4200, pin: [12, 30], gives: 1.37 }
    ]) {
        const map = mapOf(more);
        assert.deepEqual(fromLink(`#${toLink(map)}`, lamps), map);
    }
    assert.equal(fromLink("", lamps), null);
    assert.equal(fromLink("#open", lamps), null);
});

test("a link with nonsense in it still opens a map that can be drawn", () => {
    for (const link of [
        "#lamp=no-such", "#lamp=bar-60&watt=1e9&size=0x-4&up=NaN&hours=99&at=axb_1x2x3_&around=constructor&lux=-1&pin=x",
        "#lamp=__proto__&at=" + "1x1_".repeat(500), "#lamp=bar-60&at=-50x900&side=1", "#lamp=bulb&watt=&size=&up=&hours="
    ]) {
        const map = fromLink(link, lamps);
        assert.ok(lamps.has(map.lamp));
        assert.ok(map.places.length >= 1 && map.places.length <= LIMITS.many[1]);
        for (const [name, value] of Object.entries({ W: map.W, D: map.D, watts: map.watts, hours: map.hours, [map.side ? "side" : "over"]: map.height }))
            assert.ok(value >= LIMITS[name][0] && value <= LIMITS[name][1], `${name} ${value} in ${link}`);
        assert.ok(Number.isFinite(lightOf(map, map.W / 2, map.D / 2)));
        assert.deepEqual(tidyMap(map, lamps), map);
    }
});

test("the bands start where the light of a day says", () => {
    assert.equal(bandOf(0), 0);
    DAY_STARTS.forEach((start, i) => {
        assert.equal(bandOf(start - 0.001), i);
        assert.equal(bandOf(start), i + 1);
    });
});

test("the shares add up, and a lamp that hangs lower gives more light in the middle", () => {
    const { share } = verdict(mapOf(), lampOf(mapOf(), lamps), lamps, 1);
    assert.ok(Math.abs(share.reduce((sum, part) => sum + part) - 1) < 1e-9);
    assert.ok(lightOf(mapOf({ height: 10 }), 40, 20) > lightOf(mapOf({ height: 30 }), 40, 20));
});

test("the best distance is the one that gives most of the shelf that light", () => {
    const map = mapOf(), lamp = lampOf(map, lamps), heights = Array.from({ length: 53 }, (_, i) => 60 - i);
    const found = best(map, lamp, "height", heights, 1);
    const shareAt = (height, band) => verdict({ ...map, height }, lamp, lamps, 1).share[band];
    for (let band = 1; band < 5; band++) if (found[band] !== null)
        assert.ok(shareAt(found[band], band) >= Math.max(...heights.map(height => shareAt(height, band))) - 0.05);
    // More light means closer
    const known = [1, 2, 3, 4].map(band => found[band]).filter(height => height !== null);
    assert.deepEqual(known, [...known].sort((a, b) => b - a));
});

test("plants that need less light are never told to have the lamp on for longer", () => {
    const hours = Array.from({ length: 11 }, (_, i) => 6 + i);
    for (const lux of [null, 1500, 3000, 6000]) for (const around of ["open", "wood"]) {
        const map = mapOf({ side: true, around, height: 22, lux }), lamp = lampOf(map, lamps);
        const known = best(map, lamp, "hours", hours, correction(map, lamp).factor).slice(1).filter(value => value !== null);
        assert.deepEqual(known, [...known].sort((a, b) => a - b));
    }
});

test("a weak lamp says how much more light it takes", () => {
    const map = mapOf({ watts: 5 }), lamp = lampOf(map, lamps), { more } = verdict(map, lamp, lamps, 1);
    assert.ok(more > 1);
    const stronger = { ...map, watts: 5 * more * 1.05 };
    assert.equal(verdict(stronger, lampOf(stronger, lamps), lamps, 1).more, null);
});

test("two bars at the side reach less far than the same bars over the shelf", () => {
    const map = mapOf({ side: true, height: 22, places: [[0, 0], [80, 0]] });
    assert.equal(verdict(map, lampOf(map, lamps), lamps, 1).aboveIsBetter, true);
});

test("a reading makes the map give what was measured, and one that is far off is said to be odd", () => {
    const map = mapOf(), lamp = lampOf(map, lamps), lux = luxAt(map, lamp, map.pin, 1);
    const measured = { ...map, lux: lux * 1.4 }, { factor, odd } = correction(measured, lamp);
    assert.ok(Math.abs(luxAt(measured, lamp, map.pin, factor) - lux * 1.4) < 1);
    assert.equal(odd, false);
    assert.equal(correction({ ...map, lux: lux * 40 }, lamp).odd, true);
});

test("the words are written in their own band and clear of the lamp", () => {
    const columns = 40, rows = 20, width = 400, height = 200;
    const grid = Float32Array.from({ length: columns * rows }, (_, i) => i % columns < 20 ? 1 : 8);
    const found = wordPlaces(grid, columns, rows, width, height, [40, 40, 40, 40, 40], [[300, 100, 60, 30]]);
    assert.deepEqual(found.map(([band]) => band), [0, 2]);
    for (const [band, x, y] of found) {
        assert.equal(band === 0, x < 200);
        assert.ok(Math.abs(x - 300) >= 60 || Math.abs(y - 100) >= 30);
    }
});

test("a reading stays with the lamp, so hanging it higher gives less light at the cross", () => {
    const map = mapOf({ lux: 8000, height: 18 }), lamp = lampOf(map, lamps), read = measured(map, lamp);
    const at = height => { const moved = { ...read, height }; return luxAt(moved, lamp, moved.pin, correction(moved, lamp).factor); };
    assert.ok(Math.abs(at(18) - 8000) < 10);
    assert.ok(at(30) < 6500 && at(50) < at(30) && at(10) > 8000);
    const linked = fromLink(`#${toLink({ ...read, height: 40 })}`, lamps);
    assert.ok(Math.abs(luxAt(linked, lamp, linked.pin, correction(linked, lamp).factor) - at(40)) < at(40) * 0.01);
});

test("a link with empty values gives the ordinary ones", () => {
    const map = fromLink("#lamp=bar-60&watt=&up=&hours=&size=", lamps);
    assert.deepEqual([map.watts, map.height, map.hours, map.W], [PLAIN["bar-60"].watts, START.height, START.hours, START.W]);
});
