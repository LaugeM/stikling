// What a cabinet can be made of and filled with. The kinds here are what the light and the check count with.
// The cabinets, lamps and plants people pick from are in data/cabinets.json, each with its source and the day
// it was checked. readCatalogue makes that file safe to use.
//
// A number with "guess" is an ordinary value without a source for this exact thing. The page has to say so
// where it matters. docs/dev/cabinet.md lists where the others are from.

import { SIDES, LIGHT_LEVELS, tidyDesign } from "./model.js";

// How much light goes through a shelf, whether air does, and whether water can harm it
export const SHELVES = {
    glass: { passes: 0.9, air: false, guess: true },
    acrylic: { passes: 0.9, air: false, guess: true },
    wire: { passes: 0.75, air: true, guess: true },
    metal: { passes: 0, air: false },
    wood: { passes: 0, air: false, damp: true }
};

// How much light a wall throws back into the cabinet
export const WALLS = {
    glass: { back: 0.08 },
    white: { back: 0.8 },
    mirror: { back: 0.84 },
    wood: { back: 0.3, damp: true },
    metal: { back: 0.1, guess: true },
    other: { back: 0.1, guess: true }
};

// Lamps by their shape. Light for plants for each watt is only used when the maker gives no light output.
export const LIGHTS = {
    bar: { length: 60, width: 3, beam: 120, perWatt: 1.6, guess: true },
    strip: { length: 60, width: 1, beam: 120, perWatt: 1.4, guess: true },
    panel: { length: 30, width: 30, beam: 120, perWatt: 2, guess: true },
    spot: { length: 6, width: 6, beam: 40, perWatt: 1.6, guess: true },
    bulb: { length: 6, width: 6, beam: 200, perWatt: 1.6, guess: true }
};

// A kind from a newer version, or none at all, is counted as the most ordinary one
const lookup = (table, kind, fallback) => Object.hasOwn(table, kind ?? "") ? table[kind] : table[fallback];
export const shelfKind = kind => lookup(SHELVES, kind, "metal");
export const wallKind = kind => lookup(WALLS, kind, "other");
export const lightKind = kind => lookup(LIGHTS, kind, "bar");

/** What a side of the cabinet is made of: glass, its back, or the cabinet's own material. */
export function sideOf(cabinet, side) {
    if (cabinet.glass.includes(side))
        return wallKind("glass");
    return wallKind(side === "back" ? cabinet.back : cabinet.material);
}

/** The light a lamp gives in µmol each second, and whether that is a guess. Null when nothing is known. */
export function outputOf(light) {
    if (light.ppf !== null)
        return { ppf: light.ppf, guess: false };
    return light.watts === null ? null : { ppf: light.watts * lightKind(light.kind).perWatt, guess: true };
}

const isWeb = value => typeof value === "string" && /^https:\/\/[^\s"'<>]+$/.test(value);
const isDay = value => typeof value === "string" && /^\d{4}-\d{2}-\d{2}$/.test(value);
const isSize = value => typeof value === "number" && Number.isFinite(value) && value > 0;
const isBox = value => ["w", "d", "h"].every(side => isSize(value?.[side]));

/** Everything wrong with the catalogue file, one line each. The tests run it, so the page doesn't have to. */
export function catalogueErrors(data) {
    const errors = [];
    const ids = new Set();
    const each = (part, look) => {
        if (!Array.isArray(data?.[part]))
            return void errors.push(`${part} is missing`);
        for (const thing of data[part]) {
            const say = what => errors.push(`${part} ${thing.id}: ${what}`);
            if (typeof thing.id !== "string" || !/^[a-z0-9-]{1,40}$/.test(thing.id) || ids.has(`${part} ${thing.id}`))
                say("the id is missing, odd or used twice");
            ids.add(`${part} ${thing.id}`);
            if (typeof thing.name !== "string" || !thing.name.trim())
                say("no name");
            if (!Array.isArray(thing.sources) || !thing.sources.length || !thing.sources.every(isWeb))
                say("no source");
            if (!isDay(thing.checked))
                say("no day it was checked");
            look(thing, say);
        }
    };

    each("cabinets", (cabinet, say) => {
        if (!isBox(cabinet.outside))
            say("no outside size");
        if (cabinet.inside !== null && !isBox(cabinet.inside))
            say("the inside size is neither whole nor null");
        if (isBox(cabinet.inside) && isBox(cabinet.outside) && ["w", "d", "h"].some(side => cabinet.inside[side] > cabinet.outside[side]))
            say("the inside is larger than the outside");
        if (!Array.isArray(cabinet.glass) || !cabinet.glass.every(side => SIDES.includes(side)))
            say("odd glass sides");
        if (!Object.hasOwn(WALLS, cabinet.material) || !Object.hasOwn(WALLS, cabinet.back))
            say("unknown material");
        if (!Object.hasOwn(SHELVES, cabinet.shelf?.kind))
            say("unknown shelf");
        if (cabinet.shelf?.maxKg !== null && !isSize(cabinet.shelf?.maxKg))
            say("the largest load is neither a number nor null");
    });
    each("lamps", (lamp, say) => {
        if (!Object.hasOwn(LIGHTS, lamp.kind))
            say("unknown kind");
        if (!isSize(lamp.length) || !isSize(lamp.watts))
            say("no length or watts");
        if (lamp.ppf !== null && !isSize(lamp.ppf))
            say("the light output is neither a number nor null");
    });
    each("plants", (plant, say) => {
        if (!isSize(plant.height) || !isSize(plant.width))
            say("no height or width");
        if (plant.likes !== null && !LIGHT_LEVELS.includes(plant.likes))
            say("unknown light level");
    });
    return errors;
}

/** The catalogue with its things by id. */
export function readCatalogue(data) {
    const byId = part => new Map((Array.isArray(data?.[part]) ? data[part] : []).map(thing => [thing.id, thing]));
    return { cabinets: byId("cabinets"), lamps: byId("lamps"), plants: byId("plants") };
}

/** A new design in a cabinet from the catalogue, with the shelves it is sold with. */
export function designFrom(cabinet, name = "") {
    const inside = cabinet.inside ?? cabinet.outside;
    // A cabinet whose page doesn't say how many shelves it has starts with none, so people add their own
    const { count = 0, kind, thick, maxKg, heights } = cabinet.shelf;
    const at = heights ?? Array.from({ length: count }, (_, i) => Math.round((i + 1) * inside.h / (count + 1)));
    return tidyDesign({
        name,
        cabinet: {
            model: cabinet.id, outside: { ...cabinet.outside }, inside: { ...inside }, measured: cabinet.inside !== null,
            material: cabinet.material, back: cabinet.back, glass: [...cabinet.glass], doors: cabinet.doors,
            legs: cabinet.legs ?? 0, magnets: cabinet.magnets
        },
        shelves: at.map(z => ({ kind, z, thick, maxKg, gapBack: cabinet.shelf.gapBack ?? 0, gapFront: cabinet.shelf.gapFront ?? 0 }))
    });
}
