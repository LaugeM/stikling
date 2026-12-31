// What is worth looking at in a design. Each line has a code, how much it matters, what it is about, and the numbers
// the text needs. The text for a code, with the reason and what to do, is written in the language of the page.
//
// "stop" is something that can't work or can hurt someone, "look" is something to look at, and "tip" is good to
// know. A number nobody knows gives a line that says so, never a guess that looks like a fact. Nothing here tells
// anyone to water, and nothing promises a humidity.

import { ceilingOver, lampLine, plantHeights } from "./model.js";
import { outputOf, shelfKind, sideOf } from "./catalogue.js";
import { bandOf, lightField, plantLight } from "./light.js";

const RANK = { stop: 0, look: 1, tip: 2 };
// The band of light each word stands for. Band 0 is too little for any of them.
const LEVELS = [null, "low", "medium", "bright", "sun"];

// A pot with moist soil, for each litre, and the share of a straight-sided pot that a tapered one holds
const KG_PER_LITRE = 1;
const TAPER = 0.75;
// Leaves this close to a lamp are worth checking for heat and pale spots, in centimetres
const CLOSE_TO_LAMP = 5;
// Higher than this against how deep it is, a cabinet tips easily
const SLIM = 2;
const TALL = 60;
const LONG_DAY = 16;
// Two plants may share this much of their width before it is called crowded
const SHARED = 0.3;

const round = (value, step = 1) => Math.round(value / step) * step;

/** What a plant weighs with its pot and moist soil, in kilos. Only the soil and the pot are counted. */
export function plantKg(plant) {
    const litres = Math.PI * (plant.pot / 2) ** 2 * plant.potHeight * TAPER / 1000;
    return litres * KG_PER_LITRE;
}

/** What stands on a shelf, in kilos. */
export const shelfKg = (design, id) => design.plants
    .filter(plant => plant.shelf === id && plant.z === null)
    .reduce((sum, plant) => sum + plantKg(plant), 0);

/** The power it all uses, for a month of 30 days. The price is for each kWh, in whatever money the person typed. */
export function power(design, price = null) {
    const things = [...design.lights, ...design.fans];
    const day = things.reduce((sum, thing) => sum + (thing.watts ?? 0) * thing.hours / 1000, 0);
    return {
        watts: things.reduce((sum, thing) => sum + (thing.watts ?? 0), 0),
        kwhDay: day,
        kwhMonth: day * 30,
        costMonth: price === null ? null : day * 30 * price,
        // Things nobody knows the watts of, so the page can say the sum is too low
        unknown: things.filter(thing => thing.watts === null).length
    };
}

/** Every line of the check, the most important first. Give it the light field when there is one already. */
export function check(design, field = lightField(design)) {
    const lines = [];
    const say = (code, level, about = {}, values = {}) => lines.push({ code, level, about, values });

    checkCabinet(design, say);
    checkShelves(design, say);
    checkPlants(design, field, say);
    checkLights(design, field, say);
    checkAir(design, say);
    return lines.map((line, at) => ({ ...line, at }))
        .sort((a, b) => RANK[a.level] - RANK[b.level] || a.at - b.at)
        .map(({ at, ...line }) => line);
}

function checkCabinet(design, say) {
    const { cabinet } = design;
    const height = cabinet.outside.h;
    if (!cabinet.measured)
        say("cabinet.notMeasured", "look");
    if (height >= TALL && height / cabinet.outside.d >= SLIM)
        say("cabinet.fixToWall", "stop", {}, { height });
    const damp = ["left", "right", "top", "back"].some(side => sideOf(cabinet, side).damp)
        || design.shelves.some(shelf => shelfKind(shelf.kind).damp);
    if (damp)
        say("cabinet.dampWood", "look");
    if (design.lights.length || design.fans.length)
        say("cabinet.cords", "stop");
}

function checkShelves(design, say) {
    design.shelves.forEach((shelf, at) => {
        const about = { shelf: shelf.id };
        const under = design.shelves[at - 1];
        if (under && shelf.z - shelf.thick <= under.z)
            say("shelf.overlaps", "stop", about);
        if (shelf.z > design.cabinet.inside.h)
            say("shelf.outside", "stop", about);
        const kg = shelfKg(design, shelf.id);
        if (kg === 0)
            return;
        if (shelf.maxKg === null)
            say("shelf.loadUnknown", "look", about, { kg: round(kg, 0.5) });
        else if (kg > shelf.maxKg)
            say("shelf.tooHeavy", "stop", about, { kg: round(kg, 0.5), maxKg: shelf.maxKg });
        else if (kg > shelf.maxKg * 0.8)
            say("shelf.nearlyFull", "look", about, { kg: round(kg, 0.5), maxKg: shelf.maxKg });
    });
}

function checkPlants(design, field, say) {
    const { w, d, h } = design.cabinet.inside;
    const standing = new Map();
    for (const plant of design.plants) {
        const about = { plant: plant.id };
        const { rim, top, low } = plantHeights(design, plant);
        const roof = plant.z === null ? ceilingOver(design, plant.shelf) : h;
        if (rim > roof)
            say("plant.potTooTall", "stop", about, { over: Math.ceil(rim - roof) });
        else if (top > roof)
            say("plant.tooTall", "look", about, { over: Math.ceil(top - roof) });
        if (plant.pot > w || plant.pot > d)
            say("plant.potTooWide", "stop", about, { pot: plant.pot });
        else if (plant.x - plant.width / 2 < -1 || plant.x + plant.width / 2 > w + 1 || plant.y - plant.width / 2 < -1 || plant.y + plant.width / 2 > d + 1)
            say("plant.touchesGlass", "tip", about);
        if (low < 0)
            say("plant.hangsTooFar", "look", about);

        const key = plant.z === null ? plant.shelf : plant;
        standing.set(key, [...(standing.get(key) ?? []), plant]);

        for (const light of design.lights) {
            const away = lampDistance(lampLine(design, light), plant, rim, top);
            if (away < CLOSE_TO_LAMP) {
                say("plant.closeToLamp", "look", { ...about, light: light.id }, { cm: Math.max(0, Math.round(away)) });
                break;
            }
        }
        checkPlantLight(design, field, plant, say);
    }
    for (const plants of standing.values()) {
        const pairs = plants.flatMap((one, at) => plants.slice(at + 1).map(other => [one, other]));
        for (const [one, other] of pairs) {
            const apart = Math.hypot(one.x - other.x, one.y - other.y);
            if (apart < (one.pot + other.pot) / 2 - 0.5)
                say("plant.potsOverlap", "stop", { plant: one.id, other: other.id });
            else if (apart < (one.width + other.width) / 2 * (1 - SHARED))
                say("plant.crowded", "tip", { plant: one.id, other: other.id });
        }
    }
}

function checkPlantLight(design, field, plant, say) {
    // With no lamps at all there is one line for the whole cabinet instead of one for each plant
    if (!design.lights.length || field.unknown.length)
        return;
    const wants = LEVELS.indexOf(plant.likes);
    if (wants < 1)
        return;
    const band = bandOf(plantLight(field, design, plant).day);
    const steps = band - wants;
    const values = { band, likes: plant.likes, guess: field.guess };
    if (steps < 0)
        say("plant.tooDark", "look", { plant: plant.id }, values);
    // One step brighter than it likes is within what growers advise under lamps, so that isn't worth a line
    else if (steps > 1)
        say("plant.tooBright", "look", { plant: plant.id }, values);
}

// From the nearest leaf to the lamp. The leaves fill a round space from the rim of the pot to the top.
function lampDistance({ from, to }, plant, rim, top) {
    let nearest = Infinity;
    const steps = 20;
    for (let i = 0; i <= steps; i++) {
        const [x, y, z] = [0, 1, 2].map(axis => from[axis] + (to[axis] - from[axis]) * i / steps);
        const side = Math.max(0, Math.hypot(x - plant.x, y - plant.y) - plant.width / 2);
        const up = Math.max(0, rim - z, z - top);
        nearest = Math.min(nearest, Math.hypot(side, up));
    }
    return nearest;
}

function checkLights(design, field, say) {
    const { w, d, h } = design.cabinet.inside;
    if (!design.lights.length)
        say("light.none", "tip");
    for (const id of field.unknown)
        say("light.outputUnknown", "look", { light: id });
    const guessed = design.lights.filter(light => outputOf(light)?.guess).length;
    if (guessed)
        say("light.outputGuessed", "tip", {}, { count: guessed });
    for (const light of design.lights) {
        const room = { x: w, y: d, z: h }[light.along];
        if (light.length > room + 0.5)
            say("light.tooLong", "stop", { light: light.id }, { length: light.length, room });
        if (light.hours > LONG_DAY)
            say("light.longDay", "look", { light: light.id }, { hours: light.hours });
    }
}

function checkAir(design, say) {
    // Without doors the air of the room comes in by itself
    if (design.cabinet.doors === 0)
        return;
    if (!design.fans.length)
        say("air.noFan", "look");
    // A shelf that fills the cabinet from wall to glass keeps the air from moving between the rooms it makes
    for (const shelf of design.shelves)
        if (!shelfKind(shelf.kind).air && shelf.gapBack + shelf.gapFront < 1)
            say("air.shelfShutsOff", "tip", { shelf: shelf.id });
}
