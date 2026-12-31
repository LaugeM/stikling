// A design for a plant cabinet: what is in it, where everything is, and how anything missing or odd in it is
// replaced. The drawings, the light, the check, the link and the gallery all read this one design.
//
// Everything is measured in centimetres. X goes from the left wall to the right, Y from the front to the back
// and Z up, all from the front left corner of the bottom inside the cabinet. Nothing here knows how it is drawn.
//
// A design comes from links and files other people made, so tidyDesign trusts nothing in it. It also keeps every
// field and every kind it doesn't know, since a newer version of Stikling can have written them.

export const VERSION = 1;

export const LIMITS = {
    size: 400, shelves: 20, lights: 40, fans: 20, plants: 60, name: 80, watts: 1000, hours: 24
};

export const SIDES = ["front", "left", "right", "back", "top"];
export const MOUNTS = ["under", "upright", "free"];
export const LIGHT_LEVELS = ["low", "medium", "bright", "sun"];

export const clamp = (value, low, high) => Math.max(low, Math.min(high, value));
const isNumber = value => typeof value === "number" && Number.isFinite(value);
const between = (value, low, high, fallback) => isNumber(value) ? clamp(value, low, high) : fallback;
// Null means that nobody knows, which the check says out loud instead of guessing
const known = (value, low, high) => isNumber(value) ? clamp(value, low, high) : null;
const text = (value, fallback = "") => typeof value === "string" ? value.trim().slice(0, LIMITS.name) : fallback;
const isObject = value => typeof value === "object" && value !== null && !Array.isArray(value);
const objects = (value, most) => Array.isArray(value) ? value.filter(isObject).slice(0, most) : [];
// A kind is a short word. One this version doesn't know is kept, and whoever reads it falls back.
const kind = (value, fallback) => typeof value === "string" && /^[a-zA-Z0-9-]{1,40}$/.test(value) ? value : fallback;

/** An arrow of length 1, or the fallback when it has no length. */
export function unit(vector, fallback = [0, 0, -1]) {
    if (!Array.isArray(vector) || vector.length !== 3 || !vector.every(isNumber))
        return fallback;
    const length = Math.hypot(...vector);
    if (length < 1e-9 || !Number.isFinite(length))
        return fallback;
    // One that already has the right length is left alone, so tidying twice gives the same numbers
    return Math.abs(length - 1) < 1e-9 ? [...vector] : vector.map(part => part / length);
}

/** An id nothing in the design has, like "s3" for a shelf. */
export function newId(design, letter) {
    const taken = new Set(["shelves", "lights", "fans", "plants"].flatMap(part => design[part] ?? []).map(thing => thing.id));
    let number = 1;
    while (taken.has(`${letter}${number}`))
        number++;
    return `${letter}${number}`;
}

/** An empty cabinet of ordinary size, before anyone has chosen one. */
export const emptyDesign = () => tidyDesign({});

/** The same design with anything missing or impossible replaced. Tidying twice changes nothing more. */
export function tidyDesign(raw) {
    const from = isObject(raw) ? raw : {};
    const cabinet = tidyCabinet(from.cabinet);
    const { w, d, h } = cabinet.inside;
    const taken = new Set();
    const named = (things, letter) => {
        // The ids that are fine are taken first, so a new one never collides with one further down
        const own = things.map(thing => {
            const id = kind(thing.id, null);
            return id !== null && !taken.has(id) && !!taken.add(id) ? id : null;
        });
        let number = 1;
        return things.map((thing, at) => {
            if (own[at] !== null)
                return { ...thing, id: own[at] };
            while (taken.has(`${letter}${number}`))
                number++;
            taken.add(`${letter}${number}`);
            return { ...thing, id: `${letter}${number}` };
        });
    };

    // From the lowest shelf to the highest
    const shelves = named(objects(from.shelves, LIMITS.shelves), "s").map(shelf => ({
        ...shelf,
        kind: kind(shelf.kind, "glass"),
        z: between(shelf.z, 0, LIMITS.size, h / 2),
        thick: between(shelf.thick, 0.1, 10, 0.5),
        gapBack: between(shelf.gapBack, 0, d, 0),
        gapFront: between(shelf.gapFront, 0, d, 0),
        maxKg: known(shelf.maxKg, 0, 500)
    })).sort((a, b) => a.z - b.z);
    const isShelf = id => shelves.some(shelf => shelf.id === id);
    const onShelf = id => isShelf(id) ? id : null;

    const lights = named(objects(from.lights, LIMITS.lights), "l").map(light => {
        const mount = kind(light.mount, "under");
        const upright = mount === "upright";
        return {
            ...light,
            kind: kind(light.kind, "bar"),
            mount,
            // Under this shelf, or under the top of the cabinet when it is null
            shelf: mount === "under" ? onShelf(light.shelf) : null,
            x: between(light.x, 0, LIMITS.size, w / 2),
            y: between(light.y, 0, LIMITS.size, d / 2),
            z: between(light.z, 0, LIMITS.size, 0),
            drop: between(light.drop, 0, 100, 1),
            length: between(light.length, 1, LIMITS.size, 30),
            width: between(light.width, 0, 100, 2),
            along: upright ? "z" : ["x", "y", "z"].includes(light.along) ? light.along : "x",
            aim: unit(light.aim, upright ? [0, 1, 0] : [0, 0, -1]),
            beam: between(light.beam, 5, 360, 120),
            watts: known(light.watts, 0, LIMITS.watts),
            // How much light for plants it gives in all, in µmol each second, when the maker says so
            ppf: known(light.ppf, 0, 5000),
            kelvin: known(light.kelvin, 1000, 20000),
            hours: between(light.hours, 0, LIMITS.hours, 12)
        };
    });

    const fans = named(objects(from.fans, LIMITS.fans), "f").map(fan => ({
        ...fan,
        x: between(fan.x, 0, LIMITS.size, w / 2),
        y: between(fan.y, 0, LIMITS.size, d / 2),
        z: between(fan.z, 0, LIMITS.size, h / 2),
        aim: unit(fan.aim, [0, 0, 1]),
        size: between(fan.size, 1, 50, 8),
        watts: known(fan.watts, 0, LIMITS.watts),
        hours: between(fan.hours, 0, LIMITS.hours, 24)
    }));

    const plants = named(objects(from.plants, LIMITS.plants), "p").map(plant => {
        const pot = between(plant.pot, 1, 100, 12);
        return {
            ...plant,
            name: text(plant.name),
            // The shelf it stands on, or the bottom of the cabinet when it is null
            shelf: onShelf(plant.shelf),
            // How high the pot hangs, for a plant on a hook or on the back wall. Null when it stands.
            z: known(plant.z, 0, LIMITS.size),
            x: between(plant.x, 0, LIMITS.size, w / 2),
            y: between(plant.y, 0, LIMITS.size, d / 2),
            pot,
            potHeight: between(plant.potHeight, 0, 100, Math.round(pot * 9) / 10),
            // The plant itself, over the rim of the pot
            height: between(plant.height, 0, LIMITS.size, 20),
            width: between(plant.width, 1, LIMITS.size, 20),
            // How far it hangs down below the rim
            trail: between(plant.trail, 0, LIMITS.size, 0),
            likes: kind(plant.likes, null)
        };
    });

    return {
        ...from,
        // A design from a newer version stays one, so that version can tell what it wrote
        v: isNumber(from.v) && from.v > VERSION ? Math.floor(from.v) : VERSION,
        name: text(from.name),
        cabinet, shelves, lights, fans, plants
    };
}

function tidyCabinet(raw) {
    const from = isObject(raw) ? raw : {};
    const box = (size, fallback) => ({
        ...(isObject(size) ? size : {}),
        w: between(size?.w, 5, LIMITS.size, fallback.w),
        d: between(size?.d, 5, LIMITS.size, fallback.d),
        h: between(size?.h, 5, LIMITS.size, fallback.h)
    });
    // Either size can be missing. The inside is what everything is placed in, so it is never larger.
    const outside = box(isObject(from.outside) ? from.outside : from.inside, { w: 80, d: 40, h: 120 });
    const inside = box(isObject(from.inside) ? from.inside : outside, outside);
    for (const side of ["w", "d", "h"])
        inside[side] = Math.min(inside[side], outside[side]);
    const glass = Array.isArray(from.glass) ? from.glass.filter(side => kind(side, null) !== null) : ["front"];
    return {
        ...from,
        // The cabinet it is in the catalogue, or null for one of your own
        model: kind(from.model, null),
        outside,
        inside,
        // Whether the inside was measured, or is only the outside because nobody has said
        measured: isObject(from.inside) && from.measured !== false,
        material: kind(from.material, "other"),
        back: kind(from.back, kind(from.material, "other")),
        glass: [...new Set(glass)],
        // What the outside looks like, for the drawings only. Null is the ordinary color of the material.
        color: typeof from.color === "string" && /^#[\da-f]{6}$/i.test(from.color) ? from.color.toLowerCase() : null,
        doors: Math.round(between(from.doors, 0, 8, 1)),
        // From the floor of the room to the bottom of the cabinet inside
        legs: between(from.legs, 0, 200, 0),
        magnets: typeof from.magnets === "boolean" ? from.magnets : null
    };
}

/** Whether a newer version of Stikling made the design, so it may hold things this one can't show. */
export const isNewer = design => design.v > VERSION;

// --- Where things are, worked out from what they are fastened to ---

export const shelfOf = (design, id) => design.shelves.find(shelf => shelf.id === id) ?? null;

/** The box a shelf fills. Its z is the side things stand on. */
export function shelfBox(design, shelf) {
    const { w, d } = design.cabinet.inside;
    return { x0: 0, x1: w, y0: Math.min(shelf.gapFront, d), y1: Math.max(shelf.gapFront, d - shelf.gapBack), z0: shelf.z - shelf.thick, z1: shelf.z };
}

/** How high the free space over a shelf goes, or over the bottom when the id is null. */
export function ceilingOver(design, id) {
    const z = floorOf(design, id);
    const above = design.shelves.filter(shelf => shelf.id !== id && shelf.z > z);
    return above.length ? Math.max(z, Math.min(...above.map(shelf => shelf.z - shelf.thick))) : design.cabinet.inside.h;
}

export const floorOf = (design, id) => shelfOf(design, id)?.z ?? 0;

/** Where a lamp starts and ends, and the way it shines. A lamp under a shelf follows its shelf. */
export function lampLine(design, light) {
    const half = light.length / 2;
    if (light.along === "z") {
        // An upright lamp is placed by its lower end
        return { from: [light.x, light.y, light.z], to: [light.x, light.y, light.z + light.length], aim: light.aim };
    }
    const shelf = shelfOf(design, light.shelf);
    const z = light.mount === "under"
        ? Math.max(0, (shelf ? shelf.z - shelf.thick : design.cabinet.inside.h) - light.drop)
        : light.z;
    const step = light.along === "y" ? [0, half, 0] : [half, 0, 0];
    return {
        from: [light.x - step[0], light.y - step[1], z],
        to: [light.x + step[0], light.y + step[1], z],
        aim: light.aim
    };
}

/** The heights of a plant: under its pot, the rim of the pot, its top, and how far down it hangs. */
export function plantHeights(design, plant) {
    const base = plant.z ?? floorOf(design, plant.shelf);
    const rim = base + plant.potHeight;
    return { base, rim, top: rim + plant.height, low: plant.trail > 0 ? Math.min(base, rim - plant.trail) : base };
}
