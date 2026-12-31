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
// A design with more points than this on its lamps, which is far more lamps than a cabinet has, gets them further apart
const MOST_POINTS = 600;
const NEAR = 2;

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

const pointsAlong = (length, apart) => Math.max(1, Math.ceil(length / apart));
const pointsAcross = (width, apart) => Math.max(1, Math.round(width / (2 * apart)));

// The points of one lamp, spread over its length and its width
function pointsOf(line, width, apart) {
    const along = [0, 1, 2].map(i => line.to[i] - line.from[i]);
    const length = Math.hypot(...along);
    const side = unit(cross(along, line.aim), [0, 0, 0]);
    const across = pointsAcross(width, apart), many = pointsAlong(length, apart);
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
 * Only counts light from lamps with a known or guessed output. unknown holds the ids of the others. apart is how far
 * the points on a lamp are from each other. Fewer points are quicker, for while something moves.
 */
export function lightField(design, { apart = APART } = {}) {
    const { w, d, h } = design.cabinet.inside;
    const sources = [];
    const unknown = [];
    let guess = false;
    while (design.lights.length < MOST_POINTS && design.lights.reduce((sum, { length, width }) => sum + pointsAlong(length, apart) * pointsAcross(width, apart), 0) > MOST_POINTS)
        apart *= 1.25;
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
        const points = pointsOf(line, light.width, apart);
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

// How much of the light from one point gets past the shelves on its way to the leaf. It is asked several hundred thousand
// times for each change, so this and lightAt keep to plain numbers and make no new lists.
function passing(shelves, fromX, fromY, fromZ, toX, toY, toZ) {
    const rise = toZ - fromZ;
    let left = 1;
    if (Math.abs(rise) < 1e-9)
        return left;
    for (const { x0, x1, y0, y1, z0, z1, passes, plants } of shelves) {
        const part = ((z0 + z1) / 2 - fromZ) / rise;
        if (part <= 1e-6 || part >= 1 - 1e-6)
            continue;
        const x = fromX + (toX - fromX) * part, y = fromY + (toY - fromY) * part;
        if (x < x0 || x > x1 || y < y0 || y > y1)
            continue;
        left *= passes;
        if (left === 0 || (plants.length > 0 && plants.some(plant => (x - plant.x) ** 2 + (y - plant.y) ** 2 < plant.r2)))
            return 0;
    }
    return left;
}

// The light that reaches a point, five numbers for each ray: the way to the lamp, the light and the hours. It is used
// again for every point, and grows when a design has more lamps.
let rays = new Float64Array(5 * 1024);

/**
 * The light at a point: flat is on a leaf that faces up, which is how makers measure it. turned is on a leaf that
 * has leaned halfway towards the light, as leaves do with a lamp at their side. from is the way the light comes.
 */
export function lightAt(field, point) {
    const [px, py, pz] = point, { shelves } = field;
    // Light added up as an arrow, so a leaf that faces any way can be worked out without going through it all again
    let ax = 0, ay = 0, az = 0, used = 0;
    for (const { points, aim: [aimX, aimY, aimZ], shine, each, hours, mirror } of field.sources) {
        for (const [lx, ly, lz] of points) {
            let x = lx - px, y = ly - py, z = lz - pz;
            const far = Math.sqrt(x * x + y * y + z * z);
            if (far < 1e-9)
                continue;
            x /= far;
            y /= far;
            z /= far;
            const strength = shine(-(aimX * x + aimY * y + aimZ * z)) * each / Math.max(far, NEAR) ** 2;
            if (strength <= 0)
                continue;
            const light = strength * (mirror === null ? passing(shelves, lx, ly, lz, px, py, pz) : thrownBack(shelves, lx, ly, lz, px, py, pz, mirror));
            if (light <= 0)
                continue;
            if (used + 5 > rays.length) {
                const more = new Float64Array(rays.length * 2);
                more.set(rays);
                rays = more;
            }
            rays[used++] = x;
            rays[used++] = y;
            rays[used++] = z;
            rays[used++] = light;
            rays[used++] = hours;
            ax += x * light;
            ay += y * light;
            az += z * light;
        }
    }

    const from = unit([ax, ay, az], UP), [leanX, leanY, leanZ] = unit([from[0], from[1], from[2] + 1], from);
    let flat = 0, turned = 0, day = 0;
    for (let i = 0; i < used; i += 5) {
        const light = rays[i + 3], leaning = Math.max(0, leanX * rays[i] + leanY * rays[i + 1] + leanZ * rays[i + 2]) * light;
        flat += Math.max(0, rays[i + 2]) * light;
        turned += leaning;
        // The light of a whole day, in mol on each square metre, counted for the leaf that leans
        day += leaning * rays[i + 4] * 0.0036;
    }
    return { flat, turned, day, from };
}

// Light thrown back by a wall goes from the lamp to the wall and on to the leaf, and a shelf can stop it on both
// parts of the way. A mirrored lamp stands behind the wall, as far from it as the real one is in front.
function thrownBack(shelves, lx, ly, lz, px, py, pz, { axis, at }) {
    const realX = axis === 0 ? 2 * at - lx : lx, realY = axis === 1 ? 2 * at - ly : ly, realZ = axis === 2 ? 2 * at - lz : lz;
    const lamp = axis === 0 ? lx : axis === 1 ? ly : lz, leaf = axis === 0 ? px : axis === 1 ? py : pz;
    if (Math.abs(lamp - leaf) < 1e-9)
        return passing(shelves, realX, realY, realZ, px, py, pz);
    const part = (at - leaf) / (lamp - leaf), wallX = px + (lx - px) * part, wallY = py + (ly - py) * part, wallZ = pz + (lz - pz) * part;
    return passing(shelves, realX, realY, realZ, wallX, wallY, wallZ) * passing(shelves, wallX, wallY, wallZ, px, py, pz);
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
        return { flat: light.flat, turned: light.turned, day: light.day };
    }));
    const all = cells.flat().map(cell => cell.turned);
    return { z, cells, low: Math.min(...all), high: Math.max(...all), mean: all.reduce((sum, one) => sum + one, 0) / all.length };
}

// --- From numbers to words ---

/** Lux for each µmol of light, for a white LED. See docs/dev/cabinet.md. */
export const LUX_FOR_WHITE_LED = 67;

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
