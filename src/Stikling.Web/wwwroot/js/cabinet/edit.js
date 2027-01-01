// Changes to a design. Every change takes a design and gives a new one, and never touches the old one, so undo is
// only going back to it. Both drawings, the lists and the keyboard use these, so a thing can't end up somewhere
// the others don't allow.

import { SIDES, clamp, floorOf, newId, shelfOf, tidyDesign } from "./model.js";
import { lightKind } from "./catalogue.js";

const PARTS = { shelf: "shelves", light: "lights", fan: "fans", plant: "plants" };
const partOf = kind => {
    if (!Object.hasOwn(PARTS, kind))
        throw new Error(`Unknown part: ${kind}`);
    return PARTS[kind];
};
const change = (design, part, id, turn) =>
    ({ ...design, [part]: design[part].map(thing => thing.id === id ? turn(thing) : thing) });

/** To the nearest whole step, like 0.5 or 5 cm. A step of 0 leaves it as it is. */
export const snap = (value, step = 1) => step > 0 ? Math.round(value / step) * step : value;

export const find = (design, kind, id) => design[partOf(kind)].find(thing => thing.id === id) ?? null;

/** Adds a thing, moved inside the cabinet if it was outside. Gives the design and the id of the new thing. */
export function add(design, kind, thing = {}) {
    const part = partOf(kind);
    const id = newId(design, kind[0]);
    const start = kind === "light" ? lampSizes(thing) : {};
    const next = tidyDesign({ ...design, [part]: [...design[part], { ...start, ...thing, id }] });
    // Past the most a design can hold nothing is added, and the page says so
    if (!find(next, kind, id))
        return { design, id: null };
    return { design: inside(next, kind, id), id };
}

const lampSizes = thing => {
    const { length, width, beam } = lightKind(thing.kind);
    return { length, width, beam };
};

/** Changes some of a thing's fields, like the watts of a lamp or the shelf a plant stands on. */
export function update(design, kind, id, fields) {
    if (!find(design, kind, id))
        return design;
    const next = tidyDesign(change(design, partOf(kind), id, thing => ({ ...thing, ...fields, id })));
    return inside(next, kind, id);
}

/** Moves a thing this far, in centimetres. A thing on a shelf stays on it, and a shelf takes its things along. */
export function move(design, kind, id, { dx = 0, dy = 0, dz = 0 }, step = 0) {
    const thing = find(design, kind, id);
    if (!thing)
        return design;
    const to = (value, by) => by === 0 ? value : snap(value + by, step);
    const fields = {};
    if (kind !== "shelf")
        Object.assign(fields, { x: to(thing.x, dx), y: to(thing.y, dy) });
    if (typeof thing.z === "number")
        fields.z = to(thing.z, dz);
    return update(design, kind, id, fields);
}

/** Turns a lamp or a fan a quarter around. An upright lamp keeps standing and shines another way. */
export function turn(design, kind, id) {
    const thing = find(design, kind, id);
    if (!thing || (kind !== "light" && kind !== "fan"))
        return design;
    const [x, y, z] = thing.aim;
    const fields = { aim: [-y || 0, x || 0, z] };
    if (kind === "light" && thing.along !== "z")
        fields.along = thing.along === "x" ? "y" : "x";
    return update(design, kind, id, fields);
}

/**
 * Takes a thing away. Plants on a shelf that is taken away move down to what is under it, and lamps move up
 * under what is over it, so nobody loses the plants they typed in.
 */
export function remove(design, kind, id) {
    const thing = find(design, kind, id);
    if (!thing)
        return design;
    const next = { ...design, [partOf(kind)]: design[partOf(kind)].filter(other => other.id !== id) };
    if (kind !== "shelf")
        return next;
    const under = next.shelves.filter(shelf => shelf.z <= thing.z).at(-1)?.id ?? null;
    const over = next.shelves.find(shelf => shelf.z > thing.z)?.id ?? null;
    return tidyDesign({
        ...next,
        plants: next.plants.map(plant => plant.shelf === id ? { ...plant, shelf: under } : plant),
        lights: next.lights.map(light => light.mount === "under" && light.shelf === id ? { ...light, shelf: over } : light)
    });
}

/** One more of the same, beside the first if there is room. A shelf is put over it, without its things. */
export function duplicate(design, kind, id) {
    const thing = find(design, kind, id);
    if (!thing)
        return { design, id: null };
    if (kind === "shelf")
        return add(design, kind, { ...thing, z: Math.min(design.cabinet.inside.h, thing.z + 25) });
    const wide = kind === "plant" ? Math.max(thing.width, thing.pot) : kind === "light" ? Math.max(thing.width, 5) : thing.size;
    const { w } = design.cabinet.inside;
    // A lamp that lies along the cabinet is put in front of the first, since there is rarely room at its end
    if (kind === "light" && thing.along === "x")
        return add(design, kind, { ...thing, y: thing.y >= wide ? thing.y - wide : thing.y + wide });
    return add(design, kind, { ...thing, x: thing.x + wide * 1.5 <= w ? thing.x + wide : thing.x - wide });
}

/** Another cabinet, with everything in the design moved into it. Shelves keep their heights when they fit. */
export function setCabinet(design, cabinet) {
    const next = tidyDesign({ ...design, cabinet });
    const { h } = next.cabinet.inside;
    const before = design.cabinet.inside.h;
    if (next.shelves.some(shelf => shelf.z >= h)) {
        const part = h / before;
        next.shelves = next.shelves.map(shelf => ({ ...shelf, z: Math.round(shelf.z * part * 10) / 10 }));
    }
    return Object.entries(PARTS).reduce((made, [kind, part]) =>
        made[part].reduce((all, thing) => inside(all, kind, thing.id), made), next);
}

/** Says whether a side is glass. */
export function setGlass(design, side, isGlass) {
    if (!SIDES.includes(side))
        return design;
    const glass = design.cabinet.glass.filter(other => other !== side);
    return tidyDesign({ ...design, cabinet: { ...design.cabinet, glass: isGlass ? [...glass, side] : glass } });
}

// Moves a thing back inside the cabinet. One that is too large is put in the middle, and the check says it is.
function inside(design, kind, id) {
    const { w, d, h } = design.cabinet.inside;
    const fit = (value, size, room) => size >= room ? room / 2 : clamp(value, size / 2, room - size / 2);
    return tidyDesign(change(design, partOf(kind), id, thing => {
        if (kind === "shelf")
            return { ...thing, z: clamp(thing.z, thing.thick, h) };
        if (kind === "plant") {
            // The pot has to stand inside. Leaves may touch the glass, and the check says so when they do.
            const floor = floorOf(design, thing.shelf);
            return {
                ...thing, x: fit(thing.x, thing.pot, w), y: fit(thing.y, thing.pot, d),
                z: thing.z === null ? null : clamp(thing.z, Math.min(floor, h), h)
            };
        }
        if (kind === "fan")
            return { ...thing, x: fit(thing.x, thing.size, w), y: fit(thing.y, thing.size, d), z: fit(thing.z, thing.size, h) };
        const { along, length, width } = thing;
        return {
            ...thing,
            x: fit(thing.x, along === "x" ? length : width, w),
            y: fit(thing.y, along === "y" ? length : width, d),
            z: along === "z" ? clamp(thing.z, 0, Math.max(0, h - length)) : clamp(thing.z, 0, h),
            shelf: shelfOf(design, thing.shelf) ? thing.shelf : null
        };
    }));
}

// --- Undo ---

const MOST = 100;

/** The designs before and after the one shown. Changes with the same name in a row, like a drag, count as one. */
export const startHistory = design => ({ past: [], now: design, next: [], name: null });

export function record(history, design, name = null) {
    if (design === history.now)
        return history;
    const same = name !== null && name === history.name;
    return { past: same ? history.past : [...history.past, history.now].slice(-MOST), now: design, next: [], name };
}

/** Ends a drag, so the next one with the same name is a change of its own. */
export const settle = history => history.name === null ? history : { ...history, name: null };

export const undo = history => history.past.length
    ? { past: history.past.slice(0, -1), now: history.past.at(-1), next: [history.now, ...history.next], name: null }
    : history;

export const redo = history => history.next.length
    ? { past: [...history.past, history.now], now: history.next[0], next: history.next.slice(1), name: null }
    : history;
