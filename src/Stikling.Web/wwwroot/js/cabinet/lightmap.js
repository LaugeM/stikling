// The light over one shelf, for the light map at /light-map. The same sums as light.js, made for a whole picture at a
// time so the map can follow a finger: one shelf, one kind of lamp, and the walls around it if there are any.
//
// X goes from the left, Y from the front and Z up from the top of the leaves, in centimetres. The light is counted
// for a whole day, in mol on each square metre, since a weak lamp that is on for long can do the same as a strong one.
//
// docs/dev/light-map.md says how close it is and where the limits are from.

import { DAY_STARTS, LUX_FOR_WHITE_LED, bandOf, spread } from "./light.js";
import { LIGHTS, WALLS } from "./catalogue.js";

const NEAR = 2;
/** The light of an hour in mol, for each µmol a second. */
const HOUR = 0.0036;
// A lamp at the side this close to two walls stands in the corner and shines at the middle of the shelf
const CORNER = 6;

export const LIMITS = {
    W: [20, 200], D: [15, 120], watts: [1, 500], hours: [6, 16], many: [1, 4], over: [5, 60], side: [0, 45], lux: [1, 200000]
};

/** Lamps without a model, by what people call them. */
export const PLAIN = {
    "bar-30": { kind: "bar", length: 30, width: 3, watts: 10 },
    "bar-60": { kind: "bar", length: 60, width: 3, watts: 20 },
    "bar-90": { kind: "bar", length: 90, width: 3, watts: 30 },
    "bar-120": { kind: "bar", length: 120, width: 3, watts: 40 },
    "panel-30": { kind: "panel", length: 30, width: 30, watts: 45 },
    "panel-60": { kind: "panel", length: 60, width: 30, watts: 90 },
    "bulb": { kind: "bulb", length: 7, width: 7, watts: 15 }
};

/** What stands around the shelf, and how much light it throws back. The front is glass or open. */
export const AROUND = { open: null, glass: WALLS.glass.back, wood: WALLS.wood.back, white: WALLS.white.back };

const clamp = (value, [low, high]) => Math.max(low, Math.min(high, value));
const number = (value, limits, fallback) => Number.isFinite(value) ? clamp(value, limits) : fallback;

/** The lamps people can choose from: the plain ones, and the models in cabinets.json. */
export function lampsFrom(models = []) {
    const lamps = new Map();
    const add = (id, lamp) => lamps.set(id, { id, ppf: null, ...lamp, beam: lamp.beam ?? LIGHTS[lamp.kind].beam, width: lamp.width ?? LIGHTS[lamp.kind].width });
    for (const [id, lamp] of Object.entries(PLAIN))
        add(id, lamp);
    for (const { id, name, kind, length, width, watts, ppf, beam } of models)
        add(id, { name, kind, length, width, watts, ppf, beam });
    return lamps;
}

export const START = {
    lamp: "bar-60", watts: 20, across: false, side: false, around: "open", W: 80, D: 40, height: 18, hours: 12,
    places: null, many: 2, pin: null, lux: null, gives: null
};

/** A map from a link or from before, with anything missing or impossible replaced. */
export function tidyMap(raw, lamps) {
    const lamp = lamps.get(raw.lamp) ?? lamps.get(START.lamp);
    const side = raw.side === true;
    const W = number(raw.W, LIMITS.W, START.W), D = number(raw.D, LIMITS.D, START.D);
    const inside = place => Array.isArray(place) && place.length === 2 && place.every(Number.isFinite)
        ? [clamp(place[0], [0, W]), clamp(place[1], [0, D])] : null;
    const map = {
        lamp: lamp.id, watts: number(raw.watts, LIMITS.watts, lamp.watts), across: raw.across === true, side,
        around: Object.hasOwn(AROUND, raw.around ?? "") ? raw.around : "open", W, D,
        height: number(raw.height, side ? LIMITS.side : LIMITS.over, START.height),
        hours: Math.round(number(raw.hours, LIMITS.hours, START.hours)),
        pin: inside(raw.pin) ?? [W / 2, D / 2], lux: Number.isFinite(raw.lux) ? clamp(raw.lux, LIMITS.lux) : null
    };
    // What the lamp gives against the sums, from when the reading was made. It stays when the lamp is moved after that.
    map.gives = map.lux !== null && raw.gives > 0 && raw.gives < Infinity ? raw.gives : null;
    const places = Array.isArray(raw.places) ? raw.places.map(inside).filter(place => place !== null).slice(0, LIMITS.many[1]) : [];
    const many = Math.round(number(raw.many, LIMITS.many, START.many));
    map.places = places.length ? places.map(place => side ? toEdge(place, W, D) : place) : spreadOut(map, lamps, many);
    return map;
}

/** The lamp of a map as the sums need it: its size, how it shines and the light it gives in all. */
export function lampOf(map, lamps) {
    const lamp = lamps.get(map.lamp);
    const ppf = lamp.ppf === null ? map.watts * LIGHTS[lamp.kind].perWatt : lamp.ppf * map.watts / lamp.watts;
    return { ...lamp, watts: map.watts, ppf, across: map.across };
}

// --- Where the lamps are ---

/** The way a lamp at the side shines: straight out from its wall, or at the middle of the shelf from a corner. */
export function facing({ W, D }, [x, y]) {
    const gaps = [x, W - x, y, D - y];
    if (Math.min(gaps[0], gaps[1]) > CORNER || Math.min(gaps[2], gaps[3]) > CORNER)
        return [[1, 0], [-1, 0], [0, 1], [0, -1]][gaps.indexOf(Math.min(...gaps))];
    const far = Math.hypot(W / 2 - x, D / 2 - y);
    return [(W / 2 - x) / far, (D / 2 - y) / far];
}

/** Where the middle of a lamp at the side ends up. A wide one in a corner stands across it, with both ends on the shelf. */
export function seat(map, lamp, [x, y]) {
    const [ax, ay] = facing(map, [x, y]);
    const half = (map.across ? lamp.length : lamp.width) / 2;
    const fit = (value, gap, size) => gap * 2 > size ? size / 2 : clamp(value, [gap, size - gap]);
    return [fit(x, Math.abs(ay) * half, map.W), fit(y, Math.abs(ax) * half, map.D)];
}

/** The place at the edge of the shelf nearest to a place on it. */
export function toEdge([x, y], W, D) {
    const gaps = [x, W - x, y, D - y];
    return [[0, y], [W, y], [x, 0], [x, D]][gaps.indexOf(Math.min(...gaps))];
}

/** Lamps spread evenly over the shelf, or at its sides: first in the front corners and then in the back ones. */
export function spreadOut(map, lamps, many) {
    const { W, D, across, side } = map, lamp = lamps.get(map.lamp);
    if (side) {
        // Wide lamps would meet in the corners, so they hang on the walls
        const wide = (across ? lamp.length : lamp.width) > D / 3;
        return (wide ? [[0, D / 2], [W, D / 2], [W * 0.3, D], [W * 0.7, D]] : [[0, 0], [W, 0], [0, D], [W, D]]).slice(0, many);
    }
    const length = across ? lamp.width : lamp.length;
    const columns = across || lamp.length < 40
        ? (W >= D ? many : 1)
        : Math.min(many, Math.max(1, Math.floor(W / length)));
    const rows = Math.ceil(many / columns);
    return Array.from({ length: many }, (_, i) => {
        const row = Math.floor(i / columns), here = Math.min(columns, many - row * columns);
        return [(i % columns + 0.5) * W / here, (row + 0.5) * D / rows];
    });
}

// --- The light ---

// The points of one lamp and the way it shines. Over the shelf it lies flat and shines down. At the side it stands up,
// or lies down when it is turned.
function pointsOf(map, lamp, place, apart) {
    let [x, y] = place;
    let aim = [0, 0, -1], along = map.across ? [0, 1, 0] : [1, 0, 0], over = map.across ? [1, 0, 0] : [0, 1, 0];
    if (map.side) {
        aim = [...facing(map, place), 0];
        const flat = [-aim[1], aim[0], 0], up = [0, 0, 1];
        [along, over] = map.across ? [flat, up] : [up, flat];
        [x, y] = seat(map, lamp, place);
    }
    const long = Math.max(1, Math.ceil(lamp.length / apart)), wide = Math.max(1, Math.round(lamp.width / (apart * 2.5)));
    const points = new Float32Array(long * wide * 3);
    for (let a = 0, i = 0; a < long; a++) for (let b = 0; b < wide; b++) {
        const l = ((a + 0.5) / long - 0.5) * lamp.length, w = ((b + 0.5) / wide - 0.5) * lamp.width;
        points[i++] = x + along[0] * l + over[0] * w;
        points[i++] = y + along[1] * l + over[1] * w;
        points[i++] = map.height + along[2] * l + over[2] * w;
    }
    return { points, aim };
}

// Every lamp, and the ones the walls make of it: a weaker lamp as far behind the wall as the real one is in front
function sourcesOf(map, lamp) {
    const sources = [];
    const add = ({ points, aim }, share) => sources.push({ points, aim, each: lamp.ppf * share / (points.length / 3) * 10000 });
    const back = AROUND[map.around];
    for (const place of map.places) {
        add(pointsOf(map, lamp, place, 2), 1);
        if (back === null)
            continue;
        // Fewer points are enough for light that comes from further away
        const far = pointsOf(map, lamp, place, 6);
        for (const [axis, at, share] of [[0, 0, back], [0, map.W, back], [1, map.D, back], [1, 0, WALLS.glass.back]]) {
            const aim = [...far.aim];
            aim[axis] = -aim[axis];
            add({ points: far.points.map((value, i) => i % 3 === axis ? 2 * at - value : value), aim }, share);
        }
    }
    return sources;
}

/**
 * The light of a day in mol at each cell, where at gives the place of a cell as [x, y, z]. From a lamp above, a leaf
 * faces up. From one at the side it has turned halfway to the light, as leaves do.
 */
export function lightOver(map, lamp, columns, rows, at, factor = 1, out = new Float32Array(columns * rows)) {
    const shine = spread(lamp.beam);
    // How strong it shines at each angle, looked up instead of worked out for every point
    const table = new Float32Array(1026);
    for (let i = 0; i <= 1024; i++)
        table[i] = shine(i / 512 - 1);
    const sources = sourcesOf(map, lamp), day = map.hours * HOUR * factor;
    for (let r = 0, i = 0; r < rows; r++) for (let c = 0; c < columns; c++, i++) {
        const [x, y, z] = at(c, r);
        let sx = 0, sy = 0, sz = 0;
        for (const { points, aim: [ax, ay, az], each } of sources) for (let p = 0; p < points.length; p += 3) {
            const dx = points[p] - x, dy = points[p + 1] - y, dz = points[p + 2] - z;
            const far = Math.sqrt(dx * dx + dy * dy + dz * dz) || 1e-6, near = far < NEAR ? NEAR : far;
            const much = each * table[(1 - (ax * dx + ay * dy + az * dz) / far) * 512 + 0.5 | 0] / (near * near * far);
            sx += dx * much; sy += dy * much; sz += dz * much;
        }
        if (!map.side) {
            out[i] = Math.max(0, sz) * day;
            continue;
        }
        const long = Math.hypot(sx, sy, sz) || 1, up = sz / long + 1, lean = Math.hypot(sx / long, sy / long, up) || 1;
        out[i] = Math.max(0, (sx * sx + sy * sy) / long + sz * up) / lean * day;
    }
    return out;
}

/** The light in the middle of each cell of the shelf, seen from above. */
export const lightOnShelf = (map, lamp, columns, rows, factor = 1) => lightOver(map, lamp, columns, rows,
    (c, r) => [(c + 0.5) * map.W / columns, (r + 0.5) * map.D / rows, 0], factor);

function readNow(map, lamp) {
    const expected = luxAt(map, lamp, map.pin);
    return expected > 0 ? map.lux / expected : Infinity;
}

/** The same map with its reading made now, with the lamps where they are. Moving them later changes the light at the cross. */
export function measured(map, lamp) {
    const gives = map.lux === null ? null : readNow(map, lamp);
    return { ...map, gives: Number.isFinite(gives) ? gives : null };
}

/** How much more or less light there is than the sums say, from the person's own reading. */
export function correction(map, lamp) {
    if (map.lux === null)
        return { factor: 1, odd: false };
    const factor = map.gives ?? readNow(map, lamp);
    return { factor: clamp(factor, [0.2, 4]), odd: factor > 4 || factor < 0.2 };
}
export const luxAt = (map, lamp, [x, y], factor = 1) =>
    lightOver(map, lamp, 1, 1, () => [x, y, 0], factor)[0] / (map.hours * HOUR) * LUX_FOR_WHITE_LED;

/** The share of the shelf in each band, from too little to very bright. */
export function shares(map, lamp, factor = 1, columns = 24, rows = 12) {
    const found = [0, 0, 0, 0, 0], cells = lightOnShelf(map, lamp, columns, rows, factor);
    for (const mol of cells)
        found[bandOf(mol)] += 1 / cells.length;
    return found;
}

/**
 * For each band the value of one thing that gives most of the shelf that light, or null when it reaches almost none.
 * The values start with the one that gives the least light. A weaker band never gets a later one than a brighter band,
 * since a sliver more of the shelf would otherwise ask for longer hours for plants that need less.
 */
export function best(map, lamp, name, values, factor = 1) {
    const tried = values.map(value => shares({ ...map, [name]: value }, lamp, factor, 16, 8)), at = Array(5).fill(null);
    let last = values.length - 1;
    for (let band = 4; band >= 0; band--) {
        const most = Math.max(...tried.map(share => share[band]));
        if (most <= 0.1)
            continue;
        last = Math.min(last, tried.findIndex(share => share[band] >= most * 0.97));
        at[band] = values[last];
    }
    return at;
}

/** What to say about the shelf in all. */
export function verdict(map, lamp, lamps, factor = 1) {
    const share = shares(map, lamp, factor, 40, 20), top = share.indexOf(Math.max(...share));
    const cells = lightOnShelf(map, lamp, 40, 20, factor).sort(), low = cells[0], high = cells[cells.length - 1];
    const result = { share, top, times: low > 0 ? high / low : Infinity, more: null, aboveIsBetter: false };
    if (share[0] > 0.5) {
        // Three fifths of the shelf get at least this much
        const mostOf = (some, light) => lightOnShelf(some, light, 16, 8, factor).sort()[51];
        const here = mostOf(map, lamp);
        result.more = here > 0 ? DAY_STARTS[0] / here : Infinity;
        if (map.side) {
            const above = { ...map, side: false, height: 20 };
            above.places = spreadOut(above, lamps, map.places.length);
            result.aboveIsBetter = mostOf(above, lamp) > here * 1.3;
        }
    }
    return result;
}

// --- The link ---

const short = value => String(Math.round(value * 10) / 10);

/** The map as the part of an address after the #, short and readable. */
export function toLink(map) {
    const parts = {
        lamp: map.lamp, watt: short(map.watts), size: `${short(map.W)}x${short(map.D)}`, up: short(map.height), hours: map.hours,
        at: map.places.map(place => place.map(short).join("x")).join("_")
    };
    if (map.side) parts.side = 1;
    if (map.across) parts.turned = 1;
    if (map.around !== "open") parts.around = map.around;
    if (map.lux !== null) { parts.lux = short(map.lux); parts.pin = map.pin.map(short).join("x"); }
    if (map.lux !== null && map.gives !== null) parts.gives = String(Number(map.gives.toPrecision(3)));
    return new URLSearchParams(parts).toString();
}

/** The map in a link, or null when the link has none. */
export function fromLink(hash, lamps) {
    const parts = new URLSearchParams(hash.replace(/^#/, ""));
    if (!parts.has("lamp"))
        return null;
    const pair = text => (text ?? "").split("x").map(part => part === "" ? NaN : Number(part));
    const value = name => parts.get(name) ? Number(parts.get(name)) : NaN;
    const [W, D] = pair(parts.get("size"));
    return tidyMap({
        lamp: parts.get("lamp"), watts: value("watt"), W, D, height: value("up"), hours: value("hours"),
        places: (parts.get("at") ?? "").split("_").map(pair), side: parts.has("side"), across: parts.has("turned"),
        around: parts.get("around"), lux: value("lux"), gives: value("gives"), pin: pair(parts.get("pin"))
    }, lamps);
}
