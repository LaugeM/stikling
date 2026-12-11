// The drawing on the map of the home: every room next to each other, each with its furniture and a few of its
// plants, in 3D or from above. The page sends the rooms where they stand on the home, already turned, so this only
// draws boxes and points. The first half is sums and is tested on its own. attach, further down, makes the svg's
// elements once and then only moves them.
//
// The home is measured in metres. X goes from the left to the right, Y from the back to the front and Z up from
// the floor. The svg's own units are pixels on the screen. All colours are in HomeDrawing.razor.css.

import { SVG, drawThing } from "./mapshapes.js";
import { cameraFor, drawingOrder, eyeOf, fit, outline, tapped } from "./homemap.js";

const KINDS = ["windowsill", "standingShelf", "wallShelf", "hanging", "table", "floor", "raisedBed", "elsewhere"];
const SHAPES = ["plant", "glass", "box", "pot"];
const MATERIAL = { windowsill: "sill", floor: "mat", raisedBed: "bed" };
const VIEWS = ["d3", "flat"];

// How high the low edge round a room is, so it never hides the room behind it
const EDGE = 0.3;
// Heights are drawn at this much of what they are, so the home is a low model: a shelf high on a wall stays
// inside its room instead of floating over the room behind it, which has no walls to hang it on
const RELIEF = 0.35;
const BOARD = 0.03;
// Plants are drawn about 30 units tall, and one at scale 1 is 0.45 m
const PLANT_UNIT = 0.45 / 30;
const PLANT_TALL = 0.5;
// The page sends a few plants a spot. More than this is never drawn, whatever it sends.
const MOST_ON_SPOT = 6;
// The plant the map was opened for is this much larger
const PICKED = 1.45;
// How far apart the boards of a deck are
const DECK = 0.3;

const clamp = (value, low = 0, high = 1) => Math.max(low, Math.min(high, value));
const number = (value, fallback) => typeof value === "number" && Number.isFinite(value) ? value : fallback;
const list = value => Array.isArray(value) ? value.filter(v => v !== null && v !== undefined) : [];
const idOf = value => value === null || value === undefined ? null : String(value);

// --- What the page sends, with anything missing or odd replaced, so the rest never has to wonder ---

export function tidyHome(home) {
    const seen = new Set();
    const isNew = (thing, what) => {
        const key = `${what} ${thing?.id}`;
        return typeof thing === "object" && thing.id !== undefined && thing.id !== null && !seen.has(key) && !!seen.add(key);
    };

    const rooms = list(home?.rooms).filter(room => isNew(room, "room")).map(room => {
        const w = clamp(number(room.w, 4), 0.3, 100);
        const d = clamp(number(room.d, 3.5), 0.3, 100);
        const x = clamp(number(room.x, 0), 0, 10000);
        const y = clamp(number(room.y, 0), 0, 10000);
        const spots = list(room.spots).filter(spot => isNew(spot, "spot")).map(spot => {
            const sw = clamp(number(spot.w, 0.6), 0.02, w);
            const sd = clamp(number(spot.d, 0.6), 0.02, d);
            const sx = clamp(number(spot.x, x + (w - sw) / 2), x, x + w - sw);
            const sy = clamp(number(spot.y, y + (d - sd) / 2), y, y + d - sd);
            const z0 = clamp(number(spot.z0, 0), 0, 20) * RELIEF;
            const z1 = clamp(number(spot.z1, z0 / RELIEF), z0 / RELIEF, 20) * RELIEF;
            const all = list(spot.plants).filter(plant => isNew(plant, "plant")).map(plant => ({
                id: String(plant.id),
                x: clamp(number(plant.x, sx + sw / 2), x, x + w),
                y: clamp(number(plant.y, sy + sd / 2), y, y + d),
                z: clamp(number(plant.z, z1 / RELIEF), 0, 20) * RELIEF,
                look: Math.abs(Math.trunc(number(plant.look, 0))),
                shape: SHAPES.includes(plant.shape) ? plant.shape : "plant"
            }));
            const plants = all.slice(0, MOST_ON_SPOT);
            return {
                id: String(spot.id),
                kind: KINDS.includes(spot.kind) ? spot.kind : "table",
                x: sx, y: sy, w: sw, d: sd, z0, z1, plants,
                plantScale: clamp(number(spot.plantScale, 1), 0.2, 2),
                more: Math.max(0, Math.trunc(number(spot.more, 0))) + all.length - plants.length
            };
        });
        return { id: String(room.id), name: String(room.name ?? ""), outdoors: room.outdoors === true, x, y, w, d, spots };
    });
    return { rooms };
}

const tidyState = state => ({
    view: VIEWS.includes(state?.view) ? state.view : "d3",
    room: idOf(state?.room),
    spot: idOf(state?.spot),
    plant: idOf(state?.plant)
});

// --- Looking at the home ---

// The low edge round a room, as its four walls: back, left, front and right, each from one end to the other.
// INWARD is the way into the room from each.
const INWARD = [[0, 1], [1, 0], [0, -1], [-1, 0]];
const edgesOf = ({ x, y, w, d }) => [
    [[x, y], [x + w, y]],
    [[x, y + d], [x, y]],
    [[x + w, y + d], [x, y + d]],
    [[x + w, y], [x + w, y + d]]
];

// How high off the floor the furniture starts and ends. A shelf on a wall and a windowsill are only a board.
function heightsOf(spot) {
    if (spot.kind === "floor" || spot.kind === "elsewhere")
        return [0, 0];
    if (spot.kind === "standingShelf")
        return [0, spot.z1];
    if (spot.kind === "windowsill" || spot.kind === "wallShelf")
        return [Math.max(0, spot.z1 - BOARD), spot.z1];
    return [Math.min(spot.z0, spot.z1), spot.z1];
}

// The points that have to be inside the drawing to show the whole home
export function homePoints(home) {
    const points = [];
    for (const room of home.rooms) {
        for (const [[ax, ay]] of edgesOf(room))
            points.push([ax, ay, 0], [ax, ay, room.outdoors ? 0 : EDGE]);
        for (const spot of room.spots) {
            const top = Math.max(heightsOf(spot)[1], ...spot.plants.map(p => p.z + PLANT_TALL * spot.plantScale));
            points.push([spot.x, spot.y, top], [spot.x + spot.w, spot.y + spot.d, top]);
        }
    }
    return points.length ? points : [[0, 0, 0], [1, 1, 0]];
}

export function frameFor(home, camera, size) {
    const eye = eyeOf(camera);
    return fit(homePoints(home), eye, size, [16, 14, 16]);
}

// The order to draw the rooms in, the farthest first, as indexes. Rooms whose spans from back to front overlap
// are a row, and rows never overlap, so a row is always wholly behind or in front of another, and in a row a
// room is wholly to the left or right of the next. This is right for every turn.
export function roomOrder(rooms, eye) {
    const byDepth = rooms.map((_, i) => i).sort((a, b) => rooms[a].y - rooms[b].y || a - b);
    const rows = [];
    let end = -Infinity;
    for (const i of byDepth) {
        const { y, d } = rooms[i];
        if (y >= end - 1e-9) {
            rows.push([]);
            end = y + d;
        } else {
            end = Math.max(end, y + d);
        }
        rows.at(-1).push(i);
    }
    // What has the higher y is nearer when the eye looks towards the front, and the same across
    const back = eye.cos >= 0 ? 1 : -1;
    const across = eye.sin >= 0 ? 1 : -1;
    const left = i => rooms[i].x;
    if (back < 0)
        rows.reverse();
    return rows.flatMap(row => [...row].sort((a, b) => across * (left(a) - left(b)) || a - b));
}

// --- The svg ---

const SET = Symbol("set");

// Sets an attribute when it isn't that already, since most things stay put from frame to frame
function put(element, name, value) {
    const known = element[SET] ??= {};
    const text = String(value);
    if (known[name] === text)
        return;
    known[name] = text;
    element.setAttribute(name, text);
}

// Puts the children in this order, and leaves them alone when they are in it
function arrange(parent, children) {
    const has = parent.childNodes;
    if (has.length !== children.length || children.some((child, i) => child !== has[i]))
        children.forEach(child => parent.appendChild(child));
}

const display = (element, shown) => put(element, "display", shown ? "inline" : "none");
const pixel = value => Number.isFinite(value) ? Math.round(value * 10) / 10 || 0 : 0;
const finely = value => Number.isFinite(value) ? Math.round(value * 1000) / 1000 || 0 : 0;
const dots = points => points.map(([x, y]) => `${pixel(x)},${pixel(y)}`).join(" ");
const strokes = lines => lines.map(([[ax, ay], [bx, by]]) => `M${pixel(ax)} ${pixel(ay)}L${pixel(bx)} ${pixel(by)}`).join("");

const FORMS = ["leafy", "upright", "trailing"];
const formOf = (plant, spot) => plant.shape !== "plant" ? plant.shape : spot.kind === "hanging" ? "trailing" : plant.look % 7 < 4 ? "leafy" : "upright";

// The plants are copies (use) of drawings in defs, and the page's CSS doesn't reach into a copy. So each part
// carries its colour in its own style, from the --map- colours, which a copy takes from the drawing around it.
const PARTS = {
    "map-leaf": "fill: var(--map-green); stroke: var(--map-leaf-edge); stroke-width: 0.6px",
    "map-leaf-0": "fill: color-mix(in srgb, var(--map-green) 86%, var(--map-leaf-dark))",
    "map-leaf-1": "fill: color-mix(in srgb, var(--map-green) 94%, var(--map-leaf-dark))",
    "map-leaf-3": "fill: color-mix(in srgb, var(--map-green) 88%, var(--map-leaf-light))",
    "map-trail": "fill: none; stroke: var(--map-green); stroke-width: 1.6px; stroke-linecap: round",
    "map-stem": "fill: none; stroke: var(--map-green); stroke-width: 1.5px; stroke-linecap: round",
    "map-clay": "fill: var(--map-clay)",
    "map-rim": "fill: var(--map-rim)",
    "map-shadow": "fill: var(--map-shadow)",
    "map-glassware": "fill: var(--map-pane); fill-opacity: 0.35; stroke: var(--map-frame); stroke-width: 1.1px; stroke-linejoin: round",
    "map-lid": "fill: var(--map-pane); fill-opacity: 0.22; stroke: var(--map-frame); stroke-width: 1.1px; stroke-linejoin: round",
    "map-glass-shine": "fill: none; stroke: var(--pa-surface); stroke-width: 1.2px; stroke-linecap: round; opacity: 0.8",
    "map-water": "fill: var(--map-water); fill-opacity: 0.75",
    "map-root": "fill: none; stroke: var(--map-root); stroke-width: 0.9px; stroke-linecap: round",
    "map-nursery": "fill: var(--map-nursery); fill-opacity: 0.18; stroke: var(--map-nursery); stroke-opacity: 0.55; stroke-width: 1px; stroke-linejoin: round",
    "map-nursery-rim": "fill: var(--map-nursery); fill-opacity: 0.45",
    "map-soil": "fill: var(--map-soil)"
};
export const styleOf = className => String(className ?? "").split(" ").map(name => PARTS[name]).filter(Boolean).join("; ");

let drawings = 0;

export function attach(svg, scene, state, dotnet) {
    const doc = svg.ownerDocument;
    // The symbols are found by id, so each drawing has its own
    const prefix = `home-${++drawings}`;
    const rooms = new Map();    // what is drawn for each room, by id
    let home = tidyHome(scene);
    let wanted = tidyState(state);
    let turn = 0;
    let size = { width: 0, height: 0 };
    let frame = 0;
    let targets = [];           // what can be tapped, as it was last drawn
    let lastDown = null;
    let gone = false;

    function make(name, className, parent) {
        const element = doc.createElementNS(SVG, name);
        if (className)
            put(element, "class", className);
        parent?.appendChild(element);
        return element;
    }

    function makePart(name, className, parent) {
        const element = make(name, className, parent);
        if (styleOf(className))
            put(element, "style", styleOf(className));
        return element;
    }

    // One drawing of each kind of plant and cutting, from above and from the front, that every plant is a copy of
    const defs = make("defs", null, svg);
    for (const form of [...FORMS, ...SHAPES.filter(shape => shape !== "plant")]) {
        const above = make("g", null, defs);
        const front = make("g", null, defs);
        put(above, "id", `${prefix}-${form}-above`);
        put(front, "id", `${prefix}-${form}-front`);
        drawThing(makePart, above, front, FORMS.includes(form) ? "plant" : form, form, 0);
    }

    const roomLayer = make("g", "home-rooms", svg);
    const overLayer = make("g", "home-over", svg);
    // Round the plant the map was opened for
    const ring = make("circle", "home-ring");

    // Makes what is new and removes what is gone. Everything else keeps its elements.
    function build() {
        const kept = new Set();
        for (const room of home.rooms) {
            kept.add(room.id);
            let drawn = rooms.get(room.id);
            if (!drawn) {
                const node = make("g", "home-room");
                drawn = {
                    node,
                    title: make("title", null, node),
                    floor: make("polygon", "home-floor"),
                    boards: make("path", "home-boards"),
                    edges: INWARD.map(() => make("polygon", "home-edge")),
                    name: make("text", "home-name", overLayer),
                    spots: new Map(),
                    shown: null
                };
                rooms.set(room.id, drawn);
            }
            drawn.room = room;
            if (drawn.title.textContent !== room.name)
                drawn.title.textContent = room.name;

            const keptSpots = new Set();
            for (const spot of room.spots) {
                keptSpots.add(spot.id);
                let item = drawn.spots.get(spot.id);
                if (!item) {
                    item = { node: make("g", "home-spot"), box: null, kind: null, plants: new Map(), count: null };
                    drawn.spots.set(spot.id, item);
                }
                item.spot = spot;
                // Hanging spots and plants on no spot have only their plants
                if (item.kind !== spot.kind) {
                    item.kind = spot.kind;
                    item.box?.node.remove();
                    item.box = spot.kind === "hanging" || spot.kind === "elsewhere" ? null : makeBox(MATERIAL[spot.kind] ?? "wood", item.node);
                }
                const keptPlants = new Set();
                for (const plant of spot.plants) {
                    keptPlants.add(plant.id);
                    let use = item.plants.get(plant.id);
                    if (!use) {
                        use = make("use", null, item.node);
                        item.plants.set(plant.id, use);
                    }
                }
                for (const [id, use] of item.plants)
                    if (!keptPlants.has(id)) {
                        use.remove();
                        item.plants.delete(id);
                    }
                if (spot.more > 0) {
                    item.count ??= make("text", "home-count", overLayer);
                    item.count.textContent = `+${spot.more}`;
                } else {
                    item.count?.remove();
                    item.count = null;
                }
            }
            for (const [id, item] of drawn.spots)
                if (!keptSpots.has(id)) {
                    item.node.remove();
                    item.count?.remove();
                    drawn.spots.delete(id);
                }
        }
        for (const [id, drawn] of rooms)
            if (!kept.has(id)) {
                drawn.node.remove();
                drawn.name.remove();
                for (const item of drawn.spots.values())
                    item.count?.remove();
                rooms.delete(id);
            }
    }

    function makeBox(material, parent) {
        const node = make("g", `home-box map-${material}`);
        parent.insertBefore(node, parent.firstChild);
        return { node, sideX: make("polygon", "map-side", node), sideY: make("polygon", "map-front", node), top: make("polygon", "map-top", node) };
    }

    // --- Drawing ---

    function ask() {
        if (!frame && !gone)
            frame = globalThis.requestAnimationFrame(() => {
                frame = 0;
                draw();
            });
    }

    // The svg's units follow its size on the screen, so one is always one pixel
    function measure() {
        const box = svg.getBoundingClientRect?.();
        const [width, height] = [number(box?.width, 0), number(box?.height, 0)];
        if (width === size.width && height === size.height)
            return;
        size = { width, height };
        if (width > 0 && height > 0)
            put(svg, "viewBox", `0 0 ${pixel(width)} ${pixel(height)}`);
    }

    function draw() {
        targets = [];
        measure();
        if (gone || !(size.width > 1) || !(size.height > 1))
            return;
        const camera = cameraFor(wanted.view, turn);
        const eye = eyeOf(camera);
        const { scale, x: mx, y: my } = frameFor(home, camera, size);
        const at = (x, y, z = 0) => {
            const [a, b] = eye.flat(x, y, z);
            return [(a - mx) * scale + size.width / 2, (b - my) * scale + size.height / 2];
        };
        const look = { eye, scale, at, standing: wanted.view === "d3" };

        // It goes in front of the plant it is round, when that is drawn
        ring.remove();
        const order = roomOrder(home.rooms, eye).map(i => rooms.get(home.rooms[i].id));
        arrange(roomLayer, order.map(drawn => drawn.node));
        for (const drawn of order)
            drawRoom(drawn, look);
        // Names nearer the viewer go over those farther away
        arrange(overLayer, order.flatMap(drawn => [drawn.name, ...[...drawn.spots.values()].map(item => item.count).filter(Boolean)]));
    }

    function drawRoom(drawn, look) {
        const { room } = drawn;
        const { eye, at } = look;
        const here = room.id === wanted.room;
        put(drawn.node, "class", `home-room${room.outdoors ? " is-outdoors" : ""}${here ? " is-here" : ""}`);
        const ground = edgesOf(room).map(([from]) => at(...from));
        put(drawn.floor, "points", dots(ground));

        // A deck has boards across the long way, and a room inside has a plain floor
        const boards = [];
        if (room.outdoors) {
            const long = room.w >= room.d;
            const across = long ? room.d : room.w;
            for (let k = DECK; k < across - 0.05; k += DECK)
                boards.push(long ? [at(room.x, room.y + k), at(room.x + room.w, room.y + k)] : [at(room.x + k, room.y), at(room.x + k, room.y + room.d)]);
        }
        put(drawn.boards, "d", strokes(boards));
        display(drawn.boards, boards.length > 0);

        // The far sides of the edge are seen from inside and go under everything, the near ones over it
        const behind = [];
        const before = [];
        edgesOf(room).forEach(([[ax, ay], [bx, by]], i) => {
            const edge = drawn.edges[i];
            display(edge, !room.outdoors);
            put(edge, "points", dots([at(ax, ay), at(bx, by), at(bx, by, EDGE), at(ax, ay, EDGE)]));
            const inside = INWARD[i][0] * eye.sin + INWARD[i][1] * eye.cos > 0;
            put(edge, "class", `home-edge ${inside ? "is-inside" : "is-outside"}`);
            (inside ? behind : before).push(edge);
        });

        // The furniture and plants, the farthest first
        const items = [...drawn.spots.values()];
        const order = drawingOrder(items.map(spaceOf), eye).map(i => items[i]);
        arrange(drawn.node, [drawn.title, ...behind, drawn.floor, drawn.boards, ...order.map(item => item.node), ...before]);
        const points = [...ground, ...edgesOf(room).map(([[x, y]]) => at(x, y, room.outdoors ? 0 : EDGE))];
        for (const item of order)
            points.push(...drawSpot(item, look));

        drawName(drawn, look);
        targets.push({ spot: room.id, plant: null, shape: outline(points), faint: false });
    }

    // The space a spot takes up with its plants, for what is in front of what
    function spaceOf({ spot }) {
        const tall = PLANT_TALL * spot.plantScale;
        const [bottom, top] = heightsOf(spot);
        if (spot.kind === "hanging" || spot.kind === "elsewhere") {
            const zs = spot.plants.map(p => p.z);
            const low = zs.length ? Math.min(...zs) : bottom;
            return { lo: [spot.x, spot.y, Math.max(0, low - (spot.kind === "hanging" ? tall * 0.4 : 0))], hi: [spot.x + spot.w, spot.y + spot.d, (zs.length ? Math.max(...zs) : top) + tall] };
        }
        const solid = { lo: [spot.x, spot.y, spot.kind === "floor" ? -0.02 : bottom], hi: [spot.x + spot.w, spot.y + spot.d, top] };
        return { lo: solid.lo, hi: [spot.x + spot.w, spot.y + spot.d, spot.plants.length ? top + tall : top], solid };
    }

    // Draws a spot and its plants, and hands back the points it reaches on the screen
    function drawSpot(item, { eye, scale, at, standing }) {
        const { spot } = item;
        const isHere = spot.id === wanted.spot;
        put(item.node, "class", `home-spot map-kind-${spot.kind}${isHere ? " is-here" : ""}`);
        const [bottom, top] = heightsOf(spot);
        const [x, y, X, Y] = [spot.x, spot.y, spot.x + spot.w, spot.y + spot.d];
        const points = [];
        if (item.box) {
            const { box } = item;
            const [a, b] = [eye.sin > 0 ? X : x, eye.cos > 0 ? Y : y];
            const flat = top - bottom < 0.001 || !standing;
            display(box.sideX, !flat);
            display(box.sideY, !flat);
            put(box.sideX, "points", dots([at(a, y, bottom), at(a, Y, bottom), at(a, Y, top), at(a, y, top)]));
            put(box.sideY, "points", dots([at(x, b, bottom), at(X, b, bottom), at(X, b, top), at(x, b, top)]));
            const lid = [at(x, y, top), at(X, y, top), at(X, Y, top), at(x, Y, top)];
            put(box.top, "points", dots(lid));
            points.push(...lid, at(a, Y, bottom), at(X, b, bottom));
        }

        // The plants, the farthest first, each a copy of one of the drawings
        const k = clamp(scale * PLANT_UNIT * spot.plantScale, 0.12, 1.6);
        const plants = [...spot.plants].sort((p, q) => eye.near(p.x, p.y, p.z) - eye.near(q.x, q.y, q.z));
        arrange(item.node, [...item.box ? [item.box.node] : [], ...plants.map(plant => item.plants.get(plant.id))]);
        for (const plant of plants) {
            const use = item.plants.get(plant.id);
            const picked = plant.id === wanted.plant;
            const grown = picked ? k * PICKED : k;
            const [px, py] = at(plant.x, plant.y, plant.z);
            const way = standing && plant.look % 2 ? -1 : 1;
            put(use, "href", `#${prefix}-${formOf(plant, spot)}-${standing ? "front" : "above"}`);
            put(use, "class", `home-plant map-green-${plant.look % 5}${picked ? " is-picked" : ""}`);
            put(use, "transform", `translate(${pixel(px)} ${pixel(py)}) scale(${finely(grown * way)} ${finely(grown)})${standing ? "" : ` rotate(${plant.look % 60})`}`);
            points.push([px, py - (standing ? 30 : 12) * grown], [px, py + 4 * grown]);
            if (picked) {
                item.node.insertBefore(ring, use);
                put(ring, "cx", pixel(px));
                put(ring, "cy", pixel(py - (standing ? 14 : 0) * grown));
                put(ring, "r", pixel(Math.max(12, 20 * grown)));
            }
        }

        if (item.count) {
            const corner = points.length ? points.reduce((best, p) => p[0] > best[0] ? p : best) : at(X, y, top);
            put(item.count, "x", pixel(clamp(corner[0], 10, size.width - 10)));
            put(item.count, "y", pixel(clamp(corner[1], 12, size.height - 4)));
        }
        return points;
    }

    // The room's name lies over the middle of its floor, cut short when it is wider than the room
    function drawName(drawn, { at }) {
        const { room, name } = drawn;
        const corners = edgesOf(room).map(([from]) => at(...from));
        const xs = corners.map(p => p[0]);
        const most = Math.max(36, (Math.max(...xs) - Math.min(...xs)) * 0.9);
        const [cx, cy] = at(room.x + room.w / 2, room.y + room.d / 2);
        put(name, "class", `home-name${room.id === wanted.room ? " is-here" : ""}`);
        put(name, "x", pixel(clamp(cx, 8, size.width - 8)));
        put(name, "y", pixel(clamp(cy, 14, size.height - 6)));
        if (drawn.shown === `${room.name} ${most}`)
            return;
        drawn.shown = `${room.name} ${most}`;
        const font = parseFloat(globalThis.getComputedStyle?.(name)?.fontSize) || 13;
        const long = () => number(name.getComputedTextLength?.(), 0) || name.textContent.length * font * 0.55;
        name.textContent = room.name;
        for (let keep = room.name.length; keep > 1 && long() > most;) {
            keep = Math.min(keep - 1, Math.ceil(keep * most / long()));
            name.textContent = `${room.name.slice(0, keep).trimEnd()}…`;
        }
    }

    // --- Taps ---

    function hit(event) {
        const box = svg.getBoundingClientRect?.();
        if (!(box?.width > 0) || !(box.height > 0))
            return null;
        const x = (event.clientX - box.left) / box.width * size.width;
        const y = (event.clientY - box.top) / box.height * size.height;
        return tapped(targets, x, y, { touch: true })?.spot ?? null;
    }

    const onDown = event => lastDown = { x: event.clientX, y: event.clientY };

    const onClick = event => {
        // A drag that ends here isn't a tap
        if (lastDown && Math.hypot(event.clientX - lastDown.x, event.clientY - lastDown.y) > 10)
            return;
        const room = hit(event);
        if (room === null)
            return;
        try {
            dotnet?.invokeMethodAsync("OnPicked", room)?.catch?.(() => { });
        } catch {
            // The page is gone
        }
    };

    const onMove = event => {
        if (event.pointerType === "mouse")
            put(svg, "data-over", hit(event) !== null ? "pick" : "");
    };

    const onLeave = () => put(svg, "data-over", "");

    svg.addEventListener("pointerdown", onDown);
    svg.addEventListener("click", onClick);
    svg.addEventListener("pointermove", onMove);
    svg.addEventListener("pointerleave", onLeave);

    const observer = typeof globalThis.ResizeObserver === "function" ? new globalThis.ResizeObserver(() => ask()) : null;
    observer?.observe(svg);

    const answer = () => ({ turn: ((turn % 4) + 4) % 4 });

    build();
    draw();

    return {
        update(next) {
            if (gone)
                return answer();
            home = tidyHome(next);
            build();
            draw();
            return answer();
        },
        show(next) {
            if (gone)
                return answer();
            wanted = tidyState(next);
            draw();
            return answer();
        },
        // A quarter turn, at once, since the whole home moving is a lot to follow
        turn() {
            if (gone)
                return answer();
            turn += 1;
            draw();
            return answer();
        },
        dispose() {
            if (gone)
                return;
            gone = true;
            if (frame)
                globalThis.cancelAnimationFrame(frame);
            observer?.disconnect();
            svg.removeEventListener("pointerdown", onDown);
            svg.removeEventListener("click", onClick);
            svg.removeEventListener("pointermove", onMove);
            svg.removeEventListener("pointerleave", onLeave);
            while (svg.firstChild)
                svg.firstChild.remove();
        }
    };
}
