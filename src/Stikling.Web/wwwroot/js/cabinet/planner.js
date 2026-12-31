// The ready-made choices of the cabinet planner: finishes, places for a lamp or a fan, shelves spread out evenly,
// and what each shelf suits. Everything here gives a new design or reads one, and nothing knows about the page.

import { ceilingOver, clamp, floorOf, lampLine, tidyDesign, unit } from "./model.js";
import { LIGHTS, designFrom, lightKind } from "./catalogue.js";
import { add, setCabinet, update } from "./edit.js";
import { DAY_STARTS, bandOf, lightAt, lightField, shelfLight } from "./light.js";

// What the outside looks like. The material decides what the walls do to the light and to moisture, and the color
// is only for the drawings.
export const FINISHES = [
    { id: "teak", material: "wood", color: "#a8703f" },
    { id: "oak", material: "wood", color: "#c9a26d" },
    { id: "pine", material: "wood", color: "#dfbf8a" },
    { id: "walnut", material: "wood", color: "#6d4a33" },
    { id: "white", material: "white", color: "#f1f0ec" },
    { id: "blackMetal", material: "metal", color: "#2f3234" },
    { id: "greyMetal", material: "metal", color: "#8b9093" },
    { id: "otherDark", material: "other", color: "#3c3a37" }
];
export const BACKS = ["wood", "white", "mirror", "metal", "glass", "other"];
export const SHELF_KINDS = { glass: 0.5, acrylic: 0.5, wire: 0.6, metal: 0.4, wood: 1.8 };
const LENGTHS = [120, 90, 60, 30];

/** The finish a cabinet has, or null for a color of its own. A cabinet without a color looks like the first of its material. */
export const finishOf = cabinet => FINISHES.find(({ material, color }) =>
    material === cabinet.material && (cabinet.color === null || color === cabinet.color))?.id ?? null;

/** A wooden cabinet with glass doors, glass shelves and a lamp over each, for something to begin with that gives plants light enough. */
export function firstDesign() {
    const design = tidyDesign({
        cabinet: {
            outside: { w: 80, d: 40, h: 160 }, inside: { w: 76, d: 36, h: 144 }, measured: false, material: "wood", back: "wood",
            color: FINISHES[0].color, glass: ["front"], doors: 2, legs: 12
        },
        shelves: [36, 72, 108].map(z => ({ kind: "glass", z, thick: SHELF_KINDS.glass, gapBack: 2 }))
    });
    return addFan(lampOnEachShelf(design)).design;
}

/** Your own cabinet, or one from the catalogue. What is in the design moves along, and shelves that come with it replace the old. */
export function chooseCabinet(design, model) {
    if (!model)
        return setCabinet(design, { ...design.cabinet, model: null });
    const { cabinet, shelves } = designFrom(model);
    if (!shelves.length)
        return changeSize(design, cabinet);
    // A lamp over each shelf means the new ones too, and a lamp under a shelf that is gone goes with it
    const each = hasLampOnEach(design);
    const next = changeSize({ ...design, shelves, lights: each ? [] : design.lights.filter(({ mount, shelf }) => mount !== "under" || shelf === null || shelves.some(({ id }) => id === shelf)) }, cabinet);
    return each ? lampOnEachShelf({ ...next, lights: design.lights }) : next;
}

/**
 * A cabinet of another size. What was put in a place from the list, like a corner, is in that place in the new one too,
 * and a lamp of any length is made to fit. What someone has moved themselves only comes along when it has to.
 */
function changeSize(design, cabinet) {
    let next = setCabinet(design, cabinet);
    const isAt = (thing, fields) => ["x", "y", "z"].every(way => fields[way] === undefined || Math.abs(thing[way] - fields[way]) < 0.6);
    for (const light of design.lights) {
        const spot = spotOf(design, light);
        if (spot === null || !isAt(light, spotFields(design, spot, light.length, light.width)))
            continue;
        const room = roomAt(design, spot), now = roomAt(next, spot), anyLength = !light.model && LAMPS[light.kind]?.wattsPerCm;
        next = anyLength && (light.length > now || light.length === longest(room)) && light.length !== longest(now)
            ? setLampLength(next, light.id, longest(now)) : next;
        next = putLamp(next, light.id, spot);
    }
    for (const fan of design.fans) {
        const spot = fanSpot(design, fan);
        if (isAt(fan, fanFields(design, spot, fan.size)))
            next = putFan(next, fan.id, spot);
    }
    return next;
}

/** New outside measurements. A cabinet with walls of a known thickness keeps them, and the rest follows. */
export function resize(design, size) {
    const { cabinet } = design, { outside, inside } = cabinet;
    const next = { ...outside, ...size };
    const kept = Object.fromEntries(["w", "d", "h"].map(side => [side, Math.max(5, next[side] - (outside[side] - inside[side]))]));
    return changeSize(design, { ...cabinet, model: null, outside: next, inside: kept });
}

/** Measurements inside, which count as measured from now on. */
export const resizeInside = (design, size) =>
    changeSize(design, { ...design.cabinet, inside: { ...design.cabinet.inside, ...size }, measured: true });

// --- Shelves ---

/** The same shelves with the same room over each. */
export function spreadShelves(design) {
    const { h } = design.cabinet.inside, count = design.shelves.length;
    return tidyDesign({ ...design, shelves: design.shelves.map((shelf, at) => ({ ...shelf, z: Math.round((at + 1) * h / (count + 1)) })) });
}

/** One more shelf like the others, in the middle of the largest free space. */
export function addShelf(design) {
    const rooms = [null, ...design.shelves.map(shelf => shelf.id)]
        .map(id => ({ from: floorOf(design, id), to: ceilingOver(design, id) })).sort((a, b) => (b.to - b.from) - (a.to - a.from));
    const { from, to } = rooms[0], like = design.shelves.at(-1) ?? { kind: "glass", thick: SHELF_KINDS.glass, gapBack: 2 };
    const { kind, thick, gapBack, gapFront, maxKg } = like;
    return add(design, "shelf", { kind, thick, gapBack, gapFront, maxKg, z: Math.round((from + to) / 2) });
}

// --- Lamps ---

export const CORNERS = ["front-left", "front-right", "back-left", "back-right"];

/** Where a lamp sits: "top", the id of the shelf it is under, a corner, or null for a place of its own. */
export function spotOf(design, light) {
    if (light.mount === "under")
        return light.shelf ?? "top";
    if (light.mount !== "upright")
        return null;
    const { w, d } = design.cabinet.inside;
    return `${light.y < d / 2 ? "front" : "back"}-${light.x < w / 2 ? "left" : "right"}`;
}

// A lamp in a corner shines at the middle of the cabinet
function spotFields(design, spot, length, width) {
    const { w, d, h } = design.cabinet.inside;
    if (!CORNERS.includes(spot))
        return { mount: "under", shelf: spot === "top" ? null : spot, along: "x", aim: [0, 0, -1], x: w / 2, y: d / 2 };
    const [deep, side] = spot.split("-"), out = Math.max(1.5, width / 2 + 0.5);
    const x = side === "left" ? out : w - out, y = deep === "front" ? out : d - out;
    return { mount: "upright", shelf: null, along: "z", x, y, z: Math.max(0, (h - length) / 2), aim: unit([w / 2 - x, d / 2 - y, 0], [0, 1, 0]) };
}

// The longest ordinary lamp there is room for
const longest = room => LENGTHS.find(one => one <= room) ?? Math.max(5, Math.floor(room - 2));
const roomAt = ({ cabinet: { inside } }, spot) => CORNERS.includes(spot) ? inside.h : inside.w;

export function putLamp(design, id, spot) {
    const light = design.lights.find(one => one.id === id);
    return light && spot ? update(design, "light", id, spotFields(design, spot, light.length, light.width)) : design;
}

export function addLamp(design, spot = "top", more = {}) {
    const length = more.length ?? longest(roomAt(design, spot));
    const lamp = { kind: "bar", length, width: LIGHTS.bar.width, watts: Math.round(length / 3), hours: hoursOf(design), ...more };
    return add(design, "light", { ...lamp, ...spotFields(design, spot, length, lamp.width) });
}

// Lamps without a model, by what people call them. Bars and strips come in any length, so theirs is only to begin with.
export const LAMPS = {
    bar: { kind: "bar", length: 60, wattsPerCm: 1 / 3 },
    strip: { kind: "strip", length: 60, wattsPerCm: 1 / 5 },
    "panel-30": { kind: "panel", length: 30, width: 30, watts: 45 },
    "panel-60": { kind: "panel", length: 60, width: 30, watts: 90 },
    bulb: { kind: "bulb", length: 7, width: 7, watts: 15 }
};

/** Which of the choices a lamp is: a model, one of LAMPS, or null for one from somewhere else. */
export function lampOf(light, models) {
    if (typeof light.model === "string" && models.has(light.model))
        return light.model;
    return Object.keys(LAMPS).find(id => LAMPS[id].kind === light.kind && (LAMPS[id].wattsPerCm || LAMPS[id].length === light.length)) ?? null;
}

/** Another lamp in the same place. */
export function chooseLamp(design, id, choice, models) {
    const light = design.lights.find(one => one.id === id), model = models.get(choice), plain = LAMPS[choice];
    if (!light || (!model && !plain))
        return design;
    const lamp = model ?? { ...plain, watts: plain.watts ?? Math.round(plain.length * plain.wattsPerCm) }, { width, beam } = lightKind(lamp.kind);
    const spot = spotOf(design, light), fields = {
        model: model ? choice : null, kind: lamp.kind, length: lamp.length, width: lamp.width ?? width, beam: lamp.beam ?? beam,
        watts: lamp.watts, ppf: lamp.ppf ?? null, kelvin: lamp.kelvin ?? null
    };
    return putLamp(update(design, "light", id, fields), id, spot);
}

/** A longer or shorter lamp of the same kind, which uses more or less power for it. */
export function setLampLength(design, id, length) {
    const light = design.lights.find(one => one.id === id);
    if (!light)
        return design;
    const watts = light.watts === null ? null : Math.max(1, Math.round(light.watts * length / light.length));
    return putLamp(update(design, "light", id, { length, watts, ppf: null, model: null }), id, spotOf(design, light));
}

export const hasLampOnEach = design => levels(design).every(id => design.lights.some(light => light.mount === "under" && light.shelf === shelfOver(design, id)));

/** A lamp over every shelf and over the bottom, in place of the lamps there are. */
export const lampOnEachShelf = design => ["top", ...design.shelves.map(shelf => shelf.id)]
    .reduce((made, spot) => addLamp(made, spot, { hours: hoursOf(design) }).design, { ...design, lights: [] });

/** A tall lamp in each front corner, in place of the lamps there are. */
export const lampsInCorners = design => ["front-left", "front-right"]
    .reduce((made, spot) => addLamp(made, spot, { hours: hoursOf(design) }).design, { ...design, lights: [] });

const hoursOf = design => design.lights[0]?.hours ?? 14;

// --- Fans ---

export const FAN_SPOTS = ["bottom", "top", "back"];

export function fanSpot(design, fan) {
    const { d, h } = design.cabinet.inside;
    return fan.aim[1] < -0.5 && fan.y > d / 2 ? "back" : fan.z > h / 2 ? "top" : "bottom";
}

// At the bottom and the top it blows along the back wall, where there is most often a gap behind the shelves
function fanFields(design, spot, size) {
    const { w, d, h } = design.cabinet.inside, y = d - size / 2;
    return spot === "back" ? { x: w / 2, y: d - 1.5, z: h * 0.75, aim: [0, -1, 0] }
        : spot === "top" ? { x: w / 2, y, z: h - size / 2, aim: [0, 0, -1] }
        : { x: w / 2, y, z: size / 2, aim: [0, 0, 1] };
}

export const addFan = (design, spot = "bottom") => add(design, "fan", { size: 8, watts: 2, hours: 24, ...fanFields(design, spot, 8) });
export function putFan(design, id, spot) {
    const fan = design.fans.find(one => one.id === id);
    return fan ? update(design, "fan", id, fanFields(design, spot, fan.size)) : design;
}

// --- What a shelf suits ---

/**
 * The light of a day over a shelf, or over the bottom when the id is null: the band of each cell, the share of each
 * band, the band most of it has, the band at the left, in the middle and at the right, and its mean in mol.
 *
 * It is worked out in this many cells, and each is split into finer ones in between, so the edges of the light are
 * drawn as the curves they are.
 */
export function shelfSuits(field, design, id, { columns: across = 18, rows: deep = 6, finer = 4 } = {}) {
    const { cells } = shelfLight(field, design, id, { columns: across, rows: deep });
    const columns = across * finer, rows = deep * finer, mol = finerCells(cells.map(row => row.map(cell => cell.day)), columns, rows), bands = mol.map(bandOf);
    const share = [0, 1, 2, 3, 4].map(band => bands.filter(one => one === band).length / bands.length);
    const third = columns / 3;
    const mean = from => {
        const part = mol.filter((_, i) => i % columns >= from && i % columns < from + third);
        return bandOf(part.reduce((sum, one) => sum + one, 0) / part.length);
    };
    return {
        id, columns, rows, bands, share, most: share.indexOf(Math.max(...share)), parts: [mean(0), mean(third), mean(2 * third)],
        mean: mol.reduce((sum, one) => sum + one, 0) / mol.length,
        across: Array.from({ length: columns }, (_, c) => bandOf(Array.from({ length: rows }, (_, r) => mol[r * columns + c]).reduce((sum, one) => sum + one, 0) / rows)),
        room: Math.max(0, ceilingOver(design, id) - floorOf(design, id))
    };
}

// Values between the middles of the cells, straight from one to the next
function finerCells(cells, columns, rows) {
    const place = (at, many, all) => {
        const exact = clamp((at + 0.5) * all / many - 0.5, 0, all - 1), low = Math.min(Math.floor(exact), Math.max(0, all - 2));
        return [low, Math.min(low + 1, all - 1), exact - low];
    };
    const over = Array.from({ length: columns }, (_, c) => place(c, columns, cells[0].length));
    return Array.from({ length: rows }, (_, r) => {
        const [low, high, up] = place(r, rows, cells.length);
        return over.map(([left, right, part]) => {
            const near = cells[low][left] * (1 - part) + cells[low][right] * part, far = cells[high][left] * (1 - part) + cells[high][right] * part;
            return near * (1 - up) + far * up;
        });
    }).flat();
}

/** Leaves closer to a lamp than this touch it when they grow. */
const CLOSEST = 5;

/**
 * How far from a lamp the leaves can be and still get low, medium, bright and very bright light in a day: whole
 * centimetres straight out from its middle, null when it is too weak for that at any distance, and Infinity when all
 * the way through the cabinet is close enough. It is for this lamp alone in the empty cabinet, with what the walls
 * throw back. Without a lamp, or when nobody knows what it gives, there is no answer and this is null.
 */
export function lampReach(design, id) {
    const lamp = design.lights.find(light => light.id === id);
    if (lamp === undefined)
        return null;
    const field = { ...lightField({ ...design, lights: [lamp] }), shelves: [] };
    if (!field.sources.length)
        return null;
    const { from, to, aim } = lampLine(design, lamp), { w, d, h } = design.cabinet.inside, room = [w, d, h];
    const place = far => from.map((value, i) => (value + to[i]) / 2 + aim[i] * far);
    const days = [];
    for (let far = CLOSEST; place(far).every((value, i) => value > -1e-6 && value < room[i] + 1e-6); far++)
        days.push(lightAt(field, place(far)).day);
    return DAY_STARTS.map(start => {
        const last = days.map(day => day >= start).lastIndexOf(true);
        return last < 0 ? null : last === days.length - 1 ? Infinity : CLOSEST + last;
    });
}

/** Where everything can stand, from the highest shelf to the bottom of the cabinet. */
export const levels = design => [...design.shelves.map(shelf => shelf.id).reverse(), null];

// The shelf a lamp hangs under when it shines on this one, or null for the top
const shelfOver = (design, id) => design.shelves.find(shelf => shelf.z > floorOf(design, id))?.id ?? null;

/** How much room a pot and its plant have over a shelf, under the lamps that hang there. */
export function plantRoom(design, id) {
    const over = shelfOver(design, id);
    const lamps = design.lights.filter(light => light.mount === "under" && light.shelf === over).map(light => light.drop + 2);
    return Math.max(0, ceilingOver(design, id) - floorOf(design, id) - Math.max(0, ...lamps));
}

/** How high a shelf can go without passing the ones beside it. */
export function shelfRange(design, id) {
    const at = design.shelves.findIndex(shelf => shelf.id === id), shelf = design.shelves[at];
    const under = design.shelves[at - 1]?.z ?? 0, over = design.shelves[at + 1];
    const low = Math.ceil(under + shelf.thick + 1), high = Math.floor((over ? over.z - over.thick : design.cabinet.inside.h) - 1);
    // Between two shelves this close it stays where it is
    return low <= high ? [low, high] : [shelf.z, shelf.z];
}

export const moveShelf = (design, id, z) => {
    const range = shelfRange(design, id);
    return update(design, "shelf", id, { z: clamp(z, ...range) });
};
