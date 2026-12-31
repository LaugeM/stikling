// How much light reaches a leaf. Each lamp is a row of points, and the light from every point is added up.
//
// The number is PPFD: the light a plant can use, in µmol on each square metre each second. The light from a lamp
// is strongest straight ahead and falls away to the sides, so that it is half at the edge of the lamp's beam. Walls
// throw light back once, as if there was a weaker lamp behind them. Shelves stop some of it or all of it, and so
// does a plant standing on a shelf the light has to pass.
//
// What it leaves out: light thrown back more than once, plants on the same shelf shading each other, and lamps
// that have lost light with age. docs/dev/cabinet.md says how close it comes to makers' own light maps.

import { ceilingOver, floorOf, lampLine, plantHeights, shelfBox, unit } from "./model.js";
import { outputOf, shelfKind, sideOf } from "./catalogue.js";

const UP = [0, 0, 1];
// Points on a lamp are this far apart. A leaf closer than NEAR gets the light it would at that distance.
const APART = 2;
const NEAR = 2;

const dot = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
const cross = (a, b) => [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]];

/** How strong a lamp shines at an angle from straight ahead, for 1 µmol each second in all directions together. */
export function spread(beam) {
    const half = beam / 2 * Math.PI / 180;
    // A bulb that shines backwards too gives the same in every direction inside its beam
    if (beam >= 180) {
        const strength = 1 / (2 * Math.PI * (1 - Math.cos(half)));
        const edge = Math.cos(half) - 1e-9;
        return cos => cos >= edge ? strength : 0;
    }
    const power = Math.log(0.5) / Math.log(Math.cos(half));
    const strength = (power + 1) / (2 * Math.PI);
    return cos => cos > 0 ? strength * cos ** power : 0;
}

// The points of one lamp, spread over its length and its width
function pointsOf(line, width) {
    const along = [0, 1, 2].map(i => line.to[i] - line.from[i]);
    const length = Math.hypot(...along);
    const side = unit(cross(along, line.aim), [0, 0, 0]);
    const across = Math.max(1, Math.round(width / (2 * APART)));
    const many = Math.max(1, Math.ceil(length / APART));
    const points = [];
    for (let a = 0; a < many; a++) {
        for (let b = 0; b < across; b++) {
            const out = ((b + 0.5) / across - 0.5) * width;
            points.push([0, 1, 2].map(i => line.from[i] + along[i] * (a + 0.5) / many + side[i] * out));
        }
    }
    return points;
}

/**
 * The lamps of a design made ready to be asked about, with the ones thrown back by the walls. Make it once for
 * each change of the design, since it is the slow part.
 *
 * Only counts light from lamps with a known or guessed output. unknown holds the ids of the others.
 */
export function lightField(design) {
    const { w, d, h } = design.cabinet.inside;
    const sources = [];
    const unknown = [];
    let guess = false;
    const mirrors = [
        { side: "left", axis: 0, at: 0 }, { side: "right", axis: 0, at: w },
        { side: "front", axis: 1, at: 0 }, { side: "back", axis: 1, at: d },
        { side: "top", axis: 2, at: h }
    ].map(mirror => ({ ...mirror, back: sideOf(design.cabinet, mirror.side).back })).filter(mirror => mirror.back > 0);

    for (const light of design.lights) {
        const output = outputOf(light);
        if (output === null) {
            unknown.push(light.id);
            continue;
        }
        if (output.ppf === 0 || light.hours === 0)
            continue;
        guess ||= output.guess;
        const line = lampLine(design, light);
        const points = pointsOf(line, light.width);
        const shine = spread(light.beam);
        // Centimetres are turned into metres once, here
        const each = output.ppf / points.length * 10000;
        sources.push({ light: light.id, points, aim: line.aim, shine, each, hours: light.hours, mirror: null });
        for (const { axis, at, back } of mirrors) {
            const flip = point => point.map((value, i) => i === axis ? 2 * at - value : value);
            sources.push({
                light: light.id, points: points.map(flip), aim: line.aim.map((value, i) => i === axis ? -value : value),
                shine, each: each * back, hours: light.hours, mirror: { axis, at }
            });
        }
    }

    const shelves = design.shelves.map(shelf => ({
        ...shelfBox(design, shelf),
        id: shelf.id,
        passes: shelfKind(shelf.kind).passes,
        // The plants on it, each as the round shadow of the wider of its leaves and its pot
        plants: design.plants.filter(plant => plant.shelf === shelf.id && plant.z === null)
            .map(plant => ({ id: plant.id, x: plant.x, y: plant.y, r2: (Math.max(plant.pot, plant.width) / 2) ** 2 }))
    }));
    return { sources, shelves, unknown, guess };
}

// How much of the light from one point gets past the shelves on its way to the leaf
function passing(shelves, from, to) {
    let left = 1;
    const rise = to[2] - from[2];
    if (Math.abs(rise) < 1e-9)
        return left;
    for (const shelf of shelves) {
        const z = (shelf.z0 + shelf.z1) / 2;
        const part = (z - from[2]) / rise;
        if (part <= 1e-6 || part >= 1 - 1e-6)
            continue;
        const x = from[0] + (to[0] - from[0]) * part;
        const y = from[1] + (to[1] - from[1]) * part;
        if (x < shelf.x0 || x > shelf.x1 || y < shelf.y0 || y > shelf.y1)
            continue;
        left *= shelf.passes;
        if (left === 0 || shelf.plants.some(plant => (x - plant.x) ** 2 + (y - plant.y) ** 2 < plant.r2))
            return 0;
    }
    return left;
}

/**
 * The light at a point: flat is on a leaf that faces up, which is how makers measure it. turned is on a leaf that
 * has leaned halfway towards the light, as leaves do with a lamp at their side. from is the way the light comes.
 */
export function lightAt(field, point) {
    // Light added up as an arrow, so a leaf that faces any way can be worked out without going through it all again
    const arrow = [0, 0, 0];
    const rays = [];
    for (const source of field.sources) {
        for (const lamp of source.points) {
            const way = [lamp[0] - point[0], lamp[1] - point[1], lamp[2] - point[2]];
            const far = Math.hypot(...way);
            if (far < 1e-9)
                continue;
            const to = [way[0] / far, way[1] / far, way[2] / far];
            const strength = source.shine(-dot(source.aim, to)) * source.each / Math.max(far, NEAR) ** 2;
            if (strength <= 0)
                continue;
            const light = strength * reaching(field.shelves, lamp, point, source.mirror);
            if (light <= 0)
                continue;
            rays.push([to, light, source.hours]);
            for (let i = 0; i < 3; i++)
                arrow[i] += to[i] * light;
        }
    }

    const from = unit(arrow, UP);
    const lean = unit([from[0], from[1], from[2] + 1], from);
    const add = (leaf, by) => rays.reduce((sum, [to, light, hours]) => sum + Math.max(0, dot(leaf, to)) * light * by(hours), 0);
    return {
        flat: add(UP, () => 1),
        turned: add(lean, () => 1),
        // The light of a whole day, in mol on each square metre, counted for the leaf that leans
        day: add(lean, hours => hours * 0.0036),
        from
    };
}

// Light thrown back by a wall goes from the lamp to the wall and on to the leaf, and a shelf can stop it on both
// parts of the way. A mirrored lamp stands behind the wall, as far from it as the real one is in front.
function reaching(shelves, lamp, point, mirror) {
    if (mirror === null)
        return passing(shelves, lamp, point);
    const { axis, at } = mirror;
    const real = lamp.map((value, i) => i === axis ? 2 * at - value : value);
    const apart = lamp[axis] - point[axis];
    if (Math.abs(apart) < 1e-9)
        return passing(shelves, real, point);
    const part = (at - point[axis]) / apart;
    const wall = lamp.map((value, i) => point[i] + (value - point[i]) * part);
    return passing(shelves, real, wall) * passing(shelves, wall, point);
}

/** The light on a plant: the middle of its leaves near the top, and the darkest and brightest edge of them. */
export function plantLight(field, design, plant) {
    const { rim, top } = plantHeights(design, plant);
    const { w, d } = design.cabinet.inside;
    // Most leaves sit in the upper part of a plant, and half its width out is the edge
    const z = rim + (top - rim) * 0.75;
    const out = plant.width / 4;
    const places = [[0, 0], [-out, 0], [out, 0], [0, -out], [0, out]]
        .map(([x, y]) => [Math.max(0, Math.min(w, plant.x + x)), Math.max(0, Math.min(d, plant.y + y)), z]);
    const found = places.map(place => lightAt(field, place));
    const mean = part => found.reduce((sum, light) => sum + light[part], 0) / found.length;
    return {
        ppfd: mean("turned"), flat: mean("flat"), day: mean("day"),
        low: Math.min(...found.map(light => light.turned)), high: Math.max(...found.map(light => light.turned))
    };
}

/**
 * The light over a shelf, or over the bottom when the id is null, seen from above: rows from the front to the back.
 * It is measured this high over the shelf, where the leaves are, but always under what is above it.
 */
export function shelfLight(field, design, id, { over = 15, columns = 16, rows = 8 } = {}) {
    const { w, d } = design.cabinet.inside;
    const floor = floorOf(design, id);
    const z = Math.min(floor + over, (floor + ceilingOver(design, id)) / 2);
    const cells = Array.from({ length: rows }, (_, row) => Array.from({ length: columns }, (_, column) => {
        const light = lightAt(field, [(column + 0.5) * w / columns, (row + 0.5) * d / rows, z]);
        return { flat: light.flat, turned: light.turned };
    }));
    const all = cells.flat().map(cell => cell.turned);
    return { z, cells, low: Math.min(...all), high: Math.max(...all), mean: all.reduce((sum, one) => sum + one, 0) / all.length };
}

// --- From numbers to words ---

/** Lux for each µmol of light, for a white LED. See docs/dev/cabinet.md. */
export const LUX_FOR_WHITE_LED = 67;
const LUX_PER_FOOT_CANDLE = 10.764;
// The same limits as LightGuess in Core, in foot-candles
const STARTS = { medium: 200, bright: 500, sun: 1000 };
export const PPFD_STARTS = Object.fromEntries(Object.entries(STARTS)
    .map(([level, footCandles]) => [level, footCandles * LUX_PER_FOOT_CANDLE / LUX_FOR_WHITE_LED]));

/** The light in a word: low, medium, bright or sun. */
export const levelOf = ppfd => ppfd < PPFD_STARTS.medium ? "low"
    : ppfd < PPFD_STARTS.bright ? "medium"
    : ppfd < PPFD_STARTS.sun ? "bright" : "sun";

/**
 * The light of a whole day in mol where low, medium, bright and very bright start. Under the first there is too little.
 * From Iowa State University, whose table is for plants under lamps. See docs/dev/light-map.md.
 */
export const DAY_STARTS = [3, 6, 11, 17];

/** The band a day's light is in, from 0 (too little) to 4 (very bright). */
export function bandOf(mol) {
    let band = 0;
    while (band < DAY_STARTS.length && mol >= DAY_STARTS[band])
        band++;
    return band;
}
