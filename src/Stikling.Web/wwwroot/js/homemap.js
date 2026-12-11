// The drawing on a room's map: the room with its spots and plants, seen in 3D, from above or one wall at a
// time. The first half is sums and is tested on its own. attach, further down, makes the svg's elements once
// and then only moves them.
//
// The room is measured in metres. X goes from the left wall to the right, Y from the back wall to the front and
// Z up from the floor. The svg's own units are pixels on the screen. All colours are in RoomDrawing.razor.css.

const SVG = "http://www.w3.org/2000/svg";

// In the order they come to the back as the room turns. Two of them stand at the back in 3D.
const WALLS = ["back", "left", "front", "right"];
const INWARD = [[0, 1], [1, 0], [0, -1], [-1, 0]];
const KINDS = ["windowsill", "standingShelf", "wallShelf", "hanging", "table", "floor", "raisedBed", "elsewhere"];
const ON_WALL = ["windowsill", "wallShelf", "hanging"];

// How each view looks at the room: how far over the eye has come (0 is from above, 90 is straight at a wall),
// how much of the extra turn there is that brings a second wall to the back, and whether one wall is face on
const VIEWS = {
    d3: { tilt: 55, skew: 1, face: 0 },
    flat: { tilt: 0, skew: 0, face: 0 },
    wall: { tilt: 90, skew: 0, face: 1 }
};
const SKEW = 30;
// Zoomed in on a shelf the eye is lower, so the boards don't hide what stands under them
const SHELF_TILT = 74;

const GLIDE = 650;
const TARGET = 44;
const BOARD = 0.05;
// Plants are drawn about 30 units tall, and one at scale 1 is 0.45 m
const PLANT_UNIT = 0.45 / 30;
const PLANT_TALL = 0.5;

const clamp = (value, low = 0, high = 1) => Math.max(low, Math.min(high, value));
const lerp = (a, b, k) => a + (b - a) * k;
const quarter = turn => ((Math.round(turn) % 4) + 4) % 4;
const number = (value, fallback) => typeof value === "number" && Number.isFinite(value) ? value : fallback;
const list = value => Array.isArray(value) ? value.filter(v => v !== null && v !== undefined) : [];

// How a thing on a spot is drawn: a plant in its pot, or a cutting in a glass, a box or a small pot
const SHAPES = ["plant", "glass", "box", "pot"];
// The marks a plant can have on top of its colour: pests seen on it, one to check, checked, or in a case
const MARKS = ["bug", "check", "tick", "case"];
// What a colour means is worked out by the page. Here a tone is only the end of a class name.
const tidyTone = value => typeof value === "string" && /^[a-z0-9-]{1,24}$/.test(value) ? value : null;
const tidyTag = value => typeof value === "string" && value.trim() ? value.trim().slice(0, 32) : null;

// --- What the page sends, with anything missing or odd replaced, so the rest never has to wonder ---

export function tidyScene(scene) {
    const width = clamp(number(scene?.width, 4), 0.5, 100);
    const depth = clamp(number(scene?.depth, 3.5), 0.5, 100);
    const height = clamp(number(scene?.height, 2.4), 0.5, 20);
    const seen = new Set();
    const isNew = (thing, what) => {
        const key = `${what} ${thing.id}`;
        return typeof thing === "object" && thing.id !== undefined && thing.id !== null && !seen.has(key) && !!seen.add(key);
    };

    const spots = list(scene?.spots).filter(spot => isNew(spot, "spot")).map(spot => {
        const w = clamp(number(spot.w, 0.6), 0.05, width);
        const d = clamp(number(spot.d, 0.6), 0.05, depth);
        const x = clamp(number(spot.x, (width - w) / 2), 0, width - w);
        const y = clamp(number(spot.y, (depth - d) / 2), 0, depth - d);
        const z0 = clamp(number(spot.z0, 0), 0, 20);
        const z1 = clamp(number(spot.z1, z0), z0, 20);
        const kind = KINDS.includes(spot.kind) ? spot.kind : "table";
        const heights = list(spot.levels).filter(Number.isFinite).map(z => clamp(z, 0, 20)).sort((a, b) => a - b);
        const levels = kind === "standingShelf" && heights.length ? heights : [heights.at(-1) ?? z1];
        const plants = list(spot.plants).filter(plant => isNew(plant, "plant")).map(plant => ({
            id: String(plant.id),
            name: String(plant.name ?? ""),
            x: clamp(number(plant.x, x + w / 2), 0, width),
            y: clamp(number(plant.y, y + d / 2), 0, depth),
            z: clamp(number(plant.z, levels[0]), 0, 20),
            look: Math.abs(Math.trunc(number(plant.look, 0))),
            // Not said is a plant, as before there were cuttings on the map. Something unknown is a small pot.
            shape: plant.shape === undefined || plant.shape === null ? "plant" : SHAPES.includes(plant.shape) ? plant.shape : "pot",
            tone: tidyTone(plant.tone),
            mark: MARKS.includes(plant.mark) ? plant.mark : null,
            tag: tidyTag(plant.tag)
        }));
        return {
            id: String(spot.id),
            name: String(spot.name ?? ""),
            kind,
            wall: WALLS.indexOf(spot.wall),     // -1 for the middle of the room
            x, y, w, d, z0, z1, levels, plants,
            plantScale: clamp(number(spot.plantScale, 1), 0.2, 2),
            more: Math.max(0, Math.trunc(number(spot.more, 0))),
            // The names of the plants that are only counted, by id
            rest: new Map(list(spot.rest).map(plant => [String(plant.id), String(plant.name ?? "")])),
            tone: tidyTone(spot.tone),
            mark: spot.mark === "lamp" ? "lamp" : null,
            tag: tidyTag(spot.tag),
            // While moving something: where it can go, and where it stands now
            target: spot.target === true,
            here: spot.here === true
        };
    });
    return { width, depth, height, floorTone: tidyTone(scene?.floorTone), spots };
}

const tidyState = state => ({
    view: Object.hasOwn(VIEWS, state?.view ?? "") ? state.view : "d3",
    spot: state?.spot === null || state?.spot === undefined ? null : String(state.spot),
    plant: state?.plant === null || state?.plant === undefined ? null : String(state.plant),
    zoomed: state?.zoomed === true,
    // The middle is no wall to point out, but turns the room to the way it is seen when the map first opens
    wall: WALLS.includes(state?.wall) || state?.wall === "middle" ? state.wall : null,
    // Something is being moved: a tap on a spot, or on anything on it, says where it goes
    moving: state?.moving === true
});

// --- Looking at the room ---

export const cameraFor = (view, turn) => ({ ...(VIEWS[view] ?? VIEWS.d3), turn });

// The sums behind a camera. flat puts a point in the room on a flat sheet, still in metres with Y down, and
// near says how close to the viewer it is: what has the higher number is in front.
export function eyeOf(camera) {
    const turned = (camera.turn * 90 + camera.skew * SKEW) * Math.PI / 180;
    const tilted = camera.tilt * Math.PI / 180;
    const [sin, cos, up, down] = [Math.sin(turned), Math.cos(turned), Math.sin(tilted), Math.cos(tilted)];
    return {
        sin,
        cos,
        towards: [sin * up, cos * up, down],
        flat: (x, y, z = 0) => [x * cos - y * sin, (x * sin + y * cos) * down - z * up],
        near: (x, y, z = 0) => (x * sin + y * cos) * up + z * down,
        // How much the inside of a wall faces the viewer. Below 0 we are looking through it from behind.
        facing: wall => INWARD[wall][0] * sin + INWARD[wall][1] * cos
    };
}

const wallEnds = ({ width, depth }) => [
    [[0, 0], [width, 0]],
    [[0, depth], [0, 0]],
    [[width, depth], [0, depth]],
    [[width, 0], [width, depth]]
];

const corners = ([x, y, z, X, Y, Z]) => [x, X].flatMap(a => [y, Y].flatMap(b => [z, Z].map(c => [a, b, c])));

// The points that have to be inside the drawing to show the whole room. Only the walls at the back stand up,
// so the frame follows them as the room turns.
export function roomPoints(room, eye) {
    const { width, depth, height } = room;
    const points = [[0, 0, 0], [width, 0, 0], [width, depth, 0], [0, depth, 0]];
    wallEnds(room).forEach((ends, wall) => {
        const stands = height * clamp(eye.facing(wall) * 4);
        if (stands > 0)
            ends.forEach(end => points.push([...end, stands]));
    });
    return points;
}

// How high off the floor the furniture starts and ends. A shelf on a wall and a windowsill are only a board.
function heightsOf(spot) {
    if (spot.kind === "floor")
        return [0, 0];
    if (spot.kind === "standingShelf")
        return [0, Math.max(spot.z1, spot.levels.at(-1))];
    if (ON_WALL.includes(spot.kind))
        return [Math.max(0, spot.z1 - BOARD), spot.z1];
    return [Math.min(spot.z0, spot.z1), spot.z1];
}

// The part of the room a zoomed spot fills, with a little air around it and room for its plants, as
// [x, y, z] of one corner and then of the opposite one
export function spotBox(spot) {
    const tall = PLANT_TALL * spot.plantScale;
    if (spot.kind === "elsewhere" || spot.kind === "hanging") {
        const side = 0.2 * spot.plantScale + 0.1;
        const places = spot.plants.length ? spot.plants : [{ x: spot.x + spot.w / 2, y: spot.y + spot.d / 2, z: spot.z0 }];
        const all = key => places.map(p => p[key]);
        const below = spot.kind === "hanging" ? tall * 0.5 : 0.05;
        return [
            Math.min(...all("x")) - side, Math.min(...all("y")) - side, Math.min(...all("z")) - below,
            Math.max(...all("x")) + side, Math.max(...all("y")) + side, Math.max(...all("z")) + tall
        ];
    }
    const [bottom, top] = heightsOf(spot);
    return [
        spot.x - 0.1, spot.y - 0.1, Math.max(0, bottom - 0.15),
        spot.x + spot.w + 0.1, spot.y + spot.d + 0.1, Math.max(top, spot.levels.at(-1) + (spot.plants.length ? tall : 0.1))
    ];
}

// The scale and middle that fit these points in the drawing. air is [above, at the sides, below] in pixels.
export function fit(points, eye, size, air, most = Infinity) {
    const flat = points.map(p => eye.flat(...p));
    const [xs, ys] = [flat.map(p => p[0]), flat.map(p => p[1])];
    const [x0, x1, y0, y1] = [Math.min(...xs), Math.max(...xs), Math.min(...ys), Math.max(...ys)];
    const [above, sides, below] = air;
    const scale = clamp(Math.min(
        Math.max(1, size.width - 2 * sides) / Math.max(x1 - x0, 0.01),
        Math.max(1, size.height - above - below) / Math.max(y1 - y0, 0.01)), 0.1, most);
    return { scale, x: (x0 + x1) / 2, y: (y0 + y1) / 2 + (below - above) / 2 / scale };
}

// The scale and middle for a camera: the whole room, the box of a zoomed spot, or on the way from one to the other
export function frameFor(room, camera, size, box = null) {
    const eye = eyeOf(camera);
    const whole = fit(roomPoints(room, eye), eye, size, [18, 16, 18]);
    const zoom = box ? clamp(camera.zoom ?? 0) : 0;
    if (zoom === 0)
        return whole;
    // A single pot never fills the whole drawing, and zooming in never makes anything smaller
    const most = Math.max(whole.scale, clamp(Math.min(size.width, size.height) * 0.6, 160, 340));
    const close = fit(corners(box), eye, size, [34, 24, 52], most);
    return {
        scale: Math.exp(lerp(Math.log(whole.scale), Math.log(close.scale), zoom)),
        x: lerp(whole.x, close.x, zoom),
        y: lerp(whole.y, close.y, zoom)
    };
}

// The turn that shows a wall, the shortest way from this one. It stays as it is when the wall shows already.
export function turnToShow(view, wall, turn) {
    const index = typeof wall === "string" ? WALLS.indexOf(wall) : wall;
    if (view === "flat" || !WALLS[index])
        return turn;
    const now = quarter(turn);
    const ways = (view === "wall" ? [index] : [index, index - 1])
        .map(good => quarter(good - now))
        .map(step => step > 2 ? step - 4 : step)
        .sort((a, b) => Math.abs(a) - Math.abs(b));
    return turn + ways[0];
}

// --- What is drawn in front of what ---

const middle = (box, towards) => towards.reduce((sum, v, i) => sum + v * (box.lo[i] + box.hi[i]) / 2, 0);

// -1 when a is behind b, 1 when it is in front, 0 when neither hides the other, and null when they run into
// each other. A flat plane between the two boxes settles it: the one on the viewer's side of it is in front.
function compare(a, b, towards) {
    let behind = false;
    let before = false;
    for (let i = 0; i < 3; i++) {
        if (Math.abs(towards[i]) < 1e-6)
            continue;
        const under = a.hi[i] <= b.lo[i] + 0.005;
        if (!under && b.hi[i] > a.lo[i] + 0.005)
            continue;
        if (under === (towards[i] > 0))
            behind = true;
        else
            before = true;
    }
    return behind && before ? 0 : behind ? -1 : before ? 1 : null;
}

// Whether the outlines of two boxes meet on the screen, or nearly, since leaves reach out a bit. All boxes have
// the same three edge directions, so if a line parts two of them, one along those directions does.
function meet(a, b, eye, air = 0.12) {
    const edges = [eye.flat(1, 0, 0), eye.flat(0, 1, 0), eye.flat(0, 0, 1)];
    return edges.every(([ex, ey]) => {
        const long = Math.hypot(ex, ey);
        if (long < 1e-6)
            return true;
        const across = edges.map(([x, y]) => (y * ex - x * ey) / long);
        const span = box => across.reduce(([low, high], k, i) => {
            const ends = [k * box.lo[i], k * box.hi[i]];
            return [low + Math.min(...ends), high + Math.max(...ends)];
        }, [0, 0]);
        const [one, two] = [span(a), span(b)];
        return one[0] < two[1] + air && two[0] < one[1] + air;
    });
}

// The order to draw boxes in, the farthest first, as indexes. A box is { lo: [x, y, z], hi: [x, y, z] }, and
// may have a solid: the furniture without the plants on it, for when the plants reach into something else.
// What is free to go either way keeps the place it came in with, so nothing flickers.
export function drawingOrder(boxes, eye) {
    const { towards } = eye;
    const first = boxes.map(() => new Set());
    const orderOf = (a, b) => {
        const order = compare(a, b, towards) ?? compare(a.solid ?? a, b.solid ?? b, towards);
        if (order !== null)
            return order;
        const gap = middle(a.solid ?? a, towards) - middle(b.solid ?? b, towards);
        return Math.abs(gap) < 0.005 ? -1 : gap;
    };
    for (let i = 0; i < boxes.length; i++) {
        for (let j = i + 1; j < boxes.length; j++) {
            if (!meet(boxes[i], boxes[j], eye))
                continue;
            const order = orderOf(boxes[i], boxes[j]);
            if (order < 0)
                first[j].add(i);
            else if (order > 0)
                first[i].add(j);
        }
    }
    const left = boxes.map((_, i) => i);
    const order = [];
    while (left.length) {
        let next = left.findIndex(i => first[i].size === 0);
        // Going in a ring, each behind the next. The one farthest away breaks it.
        if (next < 0)
            next = left.reduce((best, i, at) => middle(boxes[i], towards) < middle(boxes[left[best]], towards) ? at : best, 0);
        const [index] = left.splice(next, 1);
        order.push(index);
        left.forEach(i => first[i].delete(index));
    }
    return order;
}

// --- What a tap hits ---

// The outline around some points, as corners in order
function outline(points) {
    const sorted = [...points].sort((a, b) => a[0] - b[0] || a[1] - b[1]);
    const bend = (o, a, b) => (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0]);
    const half = from => {
        const side = [];
        for (const p of from) {
            while (side.length > 1 && bend(side.at(-2), side.at(-1), p) <= 0)
                side.pop();
            side.push(p);
        }
        return side.slice(0, -1);
    };
    const around = [...half(sorted), ...half([...sorted].reverse())];
    return around.length ? around : sorted.slice(0, 1);
}

const edgesOf = shape => shape.map((from, i) => [from, shape[(i + 1) % shape.length]]);

// How far a point is from a shape, 0 when it is inside
function distance(shape, x, y) {
    let nearest = Infinity;
    let sides = 0;
    for (const [[ax, ay], [bx, by]] of edgesOf(shape)) {
        const [dx, dy] = [bx - ax, by - ay];
        const along = clamp(((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy || 1));
        nearest = Math.min(nearest, Math.hypot(x - ax - dx * along, y - ay - dy * along));
        sides += Math.sign(dx * (y - ay) - dy * (x - ax));
    }
    return shape.length > 2 && Math.abs(sides) === shape.length ? 0 : nearest;
}

// How far outside a shape a tap still counts, so that its thinnest way across is at least 44 pixels
function reach(shape) {
    const ways = edgesOf(shape).map(([[ax, ay], [bx, by]]) => {
        const long = Math.hypot(bx - ax, by - ay);
        return long < 0.01 ? Infinity : Math.max(...shape.map(([x, y]) => Math.abs((bx - ax) * (y - ay) - (by - ay) * (x - ax)) / long));
    });
    const thinnest = Math.min(...ways);
    return Math.max(0, (TARGET - (Number.isFinite(thinnest) ? thinnest : 0)) / 2);
}

// What a tap at x, y picks, as { spot, plant }, or null. Targets are in the order they are drawn, each
// { spot, plant, shape, faint }, where plant is null for the furniture. The nearest one counts. Inside
// several, it is the one on top, and what is faint comes after what isn't.
// A finger picks a spot first, and a plant once its spot fills the drawing. A mouse picks either right away.
export function tapped(targets, x, y, { touch = false, zoomed = null } = {}) {
    let best = null;
    let plant = null;
    let onZoomed = false;
    const closer = (target, far, other) => !other || far < other.far - 0.01
        || (far <= other.far + 0.01 && (!target.faint || other.target.faint));
    for (const target of targets) {
        const far = distance(target.shape, x, y);
        if (!(far <= reach(target.shape)))
            continue;
        if (zoomed === null || target.spot !== zoomed) {
            if (closer(target, far, best))
                best = { target, far };
        } else if (target.plant === null) {
            onZoomed ||= far === 0;
        } else if (closer(target, far, plant)) {
            plant = { target, far };
        }
    }
    if (plant && (onZoomed || !best || plant.far <= best.far))
        return { spot: plant.target.spot, plant: plant.target.plant };
    if (onZoomed || !best)
        return null;
    return { spot: best.target.spot, plant: touch || zoomed !== null ? null : best.target.plant };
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
const square = (x, y, X, Y) => [[x, y], [X, y], [X, Y], [x, Y]];

// The switch in Settings counts as well as the device's own
function lessMotion() {
    const theme = globalThis.stiklingTheme;
    if (typeof theme?.reducedMotion === "function")
        return theme.reducedMotion() === true;
    return globalThis.matchMedia?.("(prefers-reduced-motion: reduce)")?.matches === true;
}

// The leaves of the two kinds of plant, as [degrees, length, half as wide], the ones at the back first
const LEAFY = [[-62, 13, 4.6], [62, 13, 4.6], [-32, 17, 4.8], [32, 17, 4.8], [0, 19, 4.8]];
const UPRIGHT = [[-24, 15, 2.5], [24, 14, 2.4], [9, 20, 2.5], [-9, 23, 2.6]];
const MATERIAL = { windowsill: "sill", floor: "mat", raisedBed: "bed" };

const formOf = (plant, spot) => spot.kind === "hanging" ? "trailing" : plant.look % 7 < 4 ? "leafy" : "upright";

export function attach(svg, scene, state, dotnet) {
    const doc = svg.ownerDocument;
    const spots = new Map();    // what is drawn for each spot, by id
    const plants = new Map();   // and for each plant
    let room = tidyScene(scene);
    let wanted = tidyState(state);
    let turn = 0;               // counts on past 3, so turning keeps going the same way round
    let size = { width: 0, height: 0 };
    let now = null;             // where the camera is
    let glide = null;           // where it comes from and goes to, while it moves
    let frame = 0;
    let things = [];            // what is sorted by what is in front: a spot with its plants, or a plant on no spot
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

    const roomLayer = make("g", "map-room", svg);
    const floor = make("polygon", "map-floor", roomLayer);
    const planks = make("path", "map-plank", roomLayer);
    const walls = WALLS.map((_, i) => ({
        face: make("polygon", `map-wall map-wall-${i % 2 ? "side" : "end"}`, roomLayer),
        skirting: make("polygon", "map-skirting", roomLayer)
    }));
    const outside = make("polygon", "map-outside", roomLayer);
    // The wall being chosen while arranging
    const chosenFace = make("polygon", "map-chosen-wall", roomLayer);
    const chosenLine = make("path", "map-chosen-line", roomLayer);
    const windowLayer = make("g", "map-windows", roomLayer);
    const itemLayer = make("g", "map-items", svg);
    const glassLayer = make("g", "map-glasses", svg);
    const glass = WALLS.map(() => make("polygon", "map-glass", glassLayer));
    const overLayer = make("g", "map-over", svg);
    // Lamps over spots under a grow light, the days or lux each thing has, and the marks for pests
    const tagLayer = make("g", "map-tags", overLayer);
    const signLayer = make("g", "map-signs", overLayer);
    const badgeLayer = make("g", "map-badges", overLayer);
    const spotLabel = makePill("map-label", overLayer);
    const plantLabel = makePill("map-label", overLayer);

    // --- Making the elements ---

    function makePill(className, parent) {
        const node = make("g", className, parent);
        const pill = { node, back: make("rect", "map-pill", node), text: make("text", "map-text", node) };
        display(node, false);
        return pill;
    }

    // The name a mouse resting on it is told. Always as text, since people write the names.
    function nameIt(drawn, name) {
        if (!drawn.title) {
            drawn.title = doc.createElementNS(SVG, "title");
            drawn.node.insertBefore(drawn.title, drawn.node.firstChild);
        }
        if (drawn.title.textContent !== name)
            drawn.title.textContent = name;
    }

    function makeBox(material, parent) {
        const node = make("g", `map-box map-${material}`, parent);
        return { node, sideX: make("polygon", "map-side", node), sideY: make("polygon", "map-front", node), top: make("polygon", "map-top", node) };
    }

    // The furniture itself. The plants on each level have a group of their own, so a board higher up hides them.
    function makeFurniture(item, { kind, levels }) {
        item.furniture?.forEach(node => node.remove());
        const below = make("g", null, item.node);
        const posts = kind === "standingShelf";
        item.drops = kind === "wallShelf" || kind === "windowsill" ? make("path", "map-drop", below) : null;
        item.backPosts = posts ? make("path", "map-post", below) : null;
        item.hanger = kind === "hanging" ? { cords: make("path", "map-cord", below), dish: make("ellipse", "map-dish", below) } : null;
        item.levels = levels.map(() => {
            const node = make("g", null, item.node);
            const box = kind === "hanging" || kind === "elsewhere" ? null : makeBox(MATERIAL[kind] ?? "wood", node);
            const soil = kind === "raisedBed" ? make("polygon", "map-soil", box.node) : null;
            return { node, box, soil, plants: make("g", null, node) };
        });
        item.frontPosts = posts ? make("path", "map-post", item.node) : null;
        item.furniture = [below, ...item.levels.map(level => level.node), ...posts ? [item.frontPosts] : []];
    }

    function makeLeaf(parent, [degrees, long, wide], at, tone) {
        const leaf = make("ellipse", `map-leaf map-leaf-${tone}`, parent);
        put(leaf, "cy", -long / 2);
        put(leaf, "rx", wide);
        put(leaf, "ry", long / 2);
        put(leaf, "transform", `translate(0 ${at}) rotate(${degrees})`);
    }

    function makePlant() {
        const node = make("g", "map-pot");
        const drop = make("path", "map-drop", node);
        const ring = make("circle", "map-dashes", node);
        const cords = make("path", "map-cord", node);
        const body = make("g", null, node);
        const halo = make("ellipse", "map-halo", body);
        const picked = make("circle", "map-ring", body);
        put(picked, "r", 20);
        // A ring for pests: one to check, checked, or in a case. Inside the ring of the picked one.
        const marked = make("circle", "map-mark-ring", body);
        put(marked, "r", 16.5);
        display(marked, false);
        const above = make("g", null, body);
        put(above, "transform", "scale(0.85)");
        const front = make("g", null, body);
        return { node, drop, ring, cords, body, halo, picked, marked, above, front, form: null, sign: null, tag: null };
    }

    // A plant itself, from above and from the front. Made again only if it is to look different.
    function drawPlant(drawn, form, look, shape) {
        if (drawn.form === `${shape} ${form} ${look}`)
            return;
        drawn.form = `${shape} ${form} ${look}`;
        const { above, front } = drawn;
        for (const part of [above, front])
            while (part.firstChild)
                part.firstChild.remove();

        if (shape !== "plant") {
            drawCutting(above, front, shape, look);
            return;
        }

        put(make("circle", "map-clay", above), "r", 10);
        for (let i = 0; i < 6; i++)
            makeLeaf(above, [i * 60 + look % 60, 16, form === "upright" ? 3.2 : 4.8], 0, i % 2 ? 3 : 1);

        if (form !== "trailing") {
            const shadow = make("ellipse", "map-shadow", front);
            put(shadow, "cy", 1);
            put(shadow, "rx", 9);
            put(shadow, "ry", 3.5);
        }
        const way = look % 2 ? -1 : 1;
        (form === "upright" ? UPRIGHT : LEAFY).forEach(([degrees, ...rest], i) => makeLeaf(front, [degrees * way, ...rest], -11, Math.min(i, 3)));
        put(make("path", "map-clay", front), "d", "M-7-12H7L5 1Q0 3-5 1Z");
        put(make("path", "map-rim", front), "d", "M-8-14H8V-10.5H-8Z");
        if (form === "trailing") {
            const trails = make("g", null, front);
            put(trails, "transform", `scale(${way} 1)`);
            put(make("path", "map-trail", trails), "d", "M-6-12Q-13-5-10 9M6-12Q12-7 10 4M-1-12Q-5-3-3 6");
            for (const [x, y, r, tone] of [[-10, 9, 2.7, 1], [-11.2, -1, 2.5, 2], [10, 4, 2.7, 2], [10.4, -5, 2.4, 1], [-3, 6, 2.5, 3], [-3.6, -4, 2.3, 2]]) {
                const leaf = make("circle", `map-leaf map-leaf-${tone}`, trails);
                put(leaf, "cx", x);
                put(leaf, "cy", y);
                put(leaf, "r", r);
            }
        }
    }

    // A cutting, about three quarters of a plant: in a glass of water, in a clear box with a lid, or in a small
    // see-through pot. The leaves take the colour the plants do, and the glass, box and pot keep their own.
    function drawCutting(above, front, shape, look) {
        const way = look % 2 ? -1 : 1;
        const top = make("g", null, above);
        const side = make("g", null, front);
        put(top, "transform", "scale(0.75)");
        put(side, "transform", "scale(0.75)");
        const path = (className, d, parent = side) => put(make("path", className, parent), "d", d);
        const circle = (className, r, parent = top) => put(make("circle", className, parent), "r", r);
        const shadow = wide => {
            const element = make("ellipse", "map-shadow", side);
            put(element, "cy", 1);
            put(element, "rx", wide);
            put(element, "ry", 3.5);
        };
        // A small stem with two leaves, from where it comes out to x, y
        const sprout = (parent, x, from, to, size, turn = 0) => {
            const at = make("g", null, parent);
            put(at, "transform", `translate(${x} 0)`);
            path("map-stem", `M0 ${from}Q${way} ${(from + to) / 2} 0 ${to}`, at);
            makeLeaf(at, [(-52 + turn) * way, size, size * 0.38], to + 1, 1);
            makeLeaf(at, [(44 + turn) * way, size * 1.1, size * 0.4], to, 3);
        };

        if (shape === "glass") {
            circle("map-glassware", 9);
            circle("map-water", 7.2);
            makeLeaf(top, [look % 60 - 40, 12, 4], 0, 1);
            makeLeaf(top, [look % 60 + 140, 12.5, 4.2], 0, 3);

            shadow(8.5);
            path("map-water", "M-6.3-7H6.3L5.3 1.2Q0 2.8-5.3 1.2Z");
            path("map-root", "M0-4Q-3-1-2.4 1.6M0-4Q2.6-2 2 1.4M0-5Q-.6-1 .6 1.8");
            path("map-stem", `M0-4C${-way}-10 ${way}-15 0-22`);
            path("map-glassware", "M-7.6-16H7.6L5.8 1.3Q0 3.2-5.8 1.3Z");
            path("map-glass-shine", "M-4.6-13.5L-3.8-1");
            makeLeaf(side, [-46 * way, 12, 4.2], -21, 1);
            makeLeaf(side, [38 * way, 13.5, 4.4], -22, 3);
        } else if (shape === "box") {
            const lid = make("rect", "map-glassware", top);
            for (const [name, value] of [["x", -15], ["y", -11], ["width", 30], ["height", 22], ["rx", 5]])
                put(lid, name, value);
            for (const x of [-8, 0, 8])
                makeLeaf(top, [(look + x * 13) % 360, 6.5, 2.6], 0, x ? 1 : 3);

            shadow(15);
            path("map-soil", "M-13.4-4.5H13.4V.6H-13.4Z");
            [-8, 0, 8].forEach((x, i) => sprout(side, x, -4.5, i === 1 ? -12 : -10.5, 6, (i - 1) * 10));
            path("map-glassware", "M-14.5-9.5H14.5V1.2H-14.5Z");
            path("map-lid", "M-15.2-9.5H15.2Q14-16.5 0-17Q-14-16.5-15.2-9.5Z");
            path("map-glass-shine", "M-11-14.2Q-6-15.6-1-15.8");
        } else {
            circle("map-nursery", 7.8);
            circle("map-soil", 6.2);
            makeLeaf(top, [look % 360, 10, 3.6], 0, 1);
            makeLeaf(top, [(look + 160) % 360, 9, 3.4], 0, 3);

            shadow(7.5);
            path("map-soil", "M-5.6-6.4H5.6L4.4.6H-4.4Z");
            sprout(side, 0, -6.4, -17, 10);
            path("map-nursery", "M-6.6-11.2H6.6L5 1.1H-5Z");
            path("map-nursery-rim", "M-7.4-12.8H7.4V-10.6H-7.4Z");
        }
    }

    function makeWindow() {
        const node = make("g", null, windowLayer);
        return { node, pane: make("polygon", "map-pane", node), bars: make("path", "map-bars", node), line: make("path", "map-window-line", windowLayer) };
    }

    function removeWindow(item) {
        item.window?.node.remove();
        item.window?.line.remove();
        item.window = null;
    }

    // Makes what is new in the scene and removes what is gone. Everything else keeps its elements.
    function build() {
        const keptPlants = new Set();
        for (const spot of room.spots) {
            let item = spots.get(spot.id);
            if (!item) {
                item = { node: make("g", "map-spot"), shape: null, badge: null, window: null, lamp: null, tag: null };
                spots.set(spot.id, item);
            }
            item.spot = spot;
            const shape = `${spot.kind} ${spot.levels.length}`;
            if (item.shape !== shape) {
                makeFurniture(item, spot);
                item.shape = shape;
            }
            nameIt(item, spot.name);
            if (spot.kind !== "windowsill" || spot.wall < 0)
                removeWindow(item);
            else
                item.window ??= makeWindow();

            item.pots = spot.plants.map(plant => {
                keptPlants.add(plant.id);
                let drawn = plants.get(plant.id);
                if (!drawn) {
                    drawn = makePlant();
                    plants.set(plant.id, drawn);
                }
                drawn.plant = plant;
                drawn.spot = spot;
                drawn.level = spot.levels.reduce((best, z, i) => Math.abs(z - plant.z) < Math.abs(spot.levels[best] - plant.z) ? i : best, 0);
                drawPlant(drawn, formOf(plant, spot), plant.look, plant.shape);
                nameIt(drawn, plant.name);
                // On no spot, each plant is sorted by itself among the furniture
                if (spot.kind === "elsewhere") {
                    drawn.holder ??= make("g", "map-spot");
                    arrange(drawn.holder, [drawn.node]);
                } else {
                    drawn.holder?.remove();
                    drawn.holder = null;
                    const { plants: on } = item.levels[drawn.level];
                    if (drawn.node.parentNode !== on)
                        on.appendChild(drawn.node);
                }
                return drawn;
            });
        }
        for (const [id, drawn] of plants) {
            if (!keptPlants.has(id)) {
                drawn.node.remove();
                drawn.holder?.remove();
                drawn.sign?.node.remove();
                drawn.tag?.node.remove();
                plants.delete(id);
            }
        }
        for (const [id, item] of spots) {
            if (!room.spots.includes(item.spot)) {
                item.node.remove();
                item.badge?.node.remove();
                item.lamp?.remove();
                item.tag?.node.remove();
                removeWindow(item);
                spots.delete(id);
            } else if (item.spot.kind === "elsewhere") {
                item.node.remove();
            }
        }
        // They keep the order they were drawn in, with new ones last
        const before = new Map(things.map((thing, i) => [thing.node, i]));
        const place = thing => before.get(thing.node) ?? before.size;
        things = [...spots.values()].flatMap(item => item.spot.kind === "elsewhere"
            ? item.pots.map(pot => ({ node: pot.holder, item, pots: [pot] }))
            : [{ node: item.node, item, pots: item.pots }]);
        things.sort((a, b) => place(a) - place(b));
    }

    // --- Where the camera goes ---

    const MOVING = ["tilt", "skew", "face", "turn", "zoom"];

    const pickedSpot = () => spots.get(wanted.spot)?.spot ?? null;
    const isShelf = spot => spot.kind === "standingShelf" && spot.levels.length > 1;

    function goal() {
        const picked = pickedSpot();
        const zoomed = wanted.zoomed && picked !== null;
        const shown = {};
        for (const spot of room.spots) {
            const isZoomed = zoomed && spot === picked;
            const isAway = wanted.view === "wall" && spot.wall !== quarter(turn) && !isZoomed;
            shown[spot.id] = isAway ? 0 : zoomed && !isZoomed ? 0.28 : 1;
        }
        const camera = cameraFor(wanted.view, turn);
        if (zoomed && isShelf(picked) && wanted.view === "d3")
            camera.tilt = SHELF_TILT;
        return { ...camera, zoom: zoomed ? 1 : 0, box: zoomed ? spotBox(picked) : now?.box ?? null, shown };
    }

    function between(from, to, k) {
        const mixed = { box: from.box && to.box ? to.box.map((v, i) => lerp(from.box[i], v, k)) : to.box, shown: {} };
        for (const key of MOVING)
            mixed[key] = lerp(from[key], to[key], k);
        for (const [id, value] of Object.entries(to.shown))
            mixed.shown[id] = lerp(from.shown[id] ?? value, value, k);
        return mixed;
    }

    const same = (a, b) => MOVING.every(key => a[key] === b[key])
        && (b.zoom === 0 || b.box.every((v, i) => v === a.box?.[i]))
        && Object.entries(b.shown).every(([id, value]) => (a.shown[id] ?? value) === value);

    function ask() {
        if (!frame && !gone)
            frame = globalThis.requestAnimationFrame(step);
    }

    function step(time) {
        frame = 0;
        if (gone)
            return;
        measure();
        if (glide) {
            glide.start ??= time;
            const k = clamp((time - glide.start) / GLIDE);
            if (k < 1) {
                now = between(glide.from, glide.to, k < 0.5 ? 2 * k * k : 1 - (2 - 2 * k) ** 2 / 2);
                ask();
            } else {
                now = glide.to;
                glide = null;
            }
        }
        draw();
    }

    function go() {
        const to = goal();
        if (glide && same(glide.to, to)) {
            glide.to = to;      // on its way there already
        } else if (!now || lessMotion() || !(size.width > 0) || !(size.height > 0) || same(now, to)) {
            glide = null;
            now = to;
        } else {
            // From the whole room there is no other spot to come over from
            glide = { from: now.zoom < 0.001 ? { ...now, box: to.box } : now, to, start: null };
        }
        if (glide)
            ask();
        else
            draw();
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

    // --- Drawing ---

    function draw() {
        targets = [];
        if (gone || !now || !(size.width > 1) || !(size.height > 1))
            return;
        const eye = eyeOf(now);
        const { scale, x: mx, y: my } = frameFor(room, now, size, now.box);
        const at = (x, y, z = 0) => {
            const [a, b] = eye.flat(x, y, z);
            return [(a - mx) * scale + size.width / 2, (b - my) * scale + size.height / 2];
        };
        // standing is 0 from above, and 1 in 3D and facing a wall, when plants are seen from the front
        const look = { eye, scale, at, standing: clamp(now.tilt / VIEWS.d3.tilt) };

        drawRoom(look);

        for (const item of spots.values()) {
            // On a wall we look through, a spot is faint
            item.through = item.spot.wall < 0 ? 0 : clamp(-eye.facing(item.spot.wall) * 3) * (1 - now.face) * look.standing;
            // While moving, a spot on a wall we look through is somewhere to put it like any other, so it shows more
            item.opacity = (now.shown[item.spot.id] ?? 1) * (1 - (wanted.moving && item.spot.target ? 0.3 : 0.55) * item.through);
            item.hidden = item.opacity < 0.03;
        }
        things = drawingOrder(things.map(spaceOf), eye).map(i => things[i]);
        arrange(itemLayer, things.map(thing => thing.node));

        for (const { item, node, pots } of things) {
            const { spot } = item;
            display(node, !item.hidden);
            if (item.hidden)
                continue;
            const state = `${spot.id === wanted.spot ? wanted.zoomed ? " is-picked is-open" : " is-picked" : ""}${item.through > 0.5 && ON_WALL.includes(spot.kind) ? " is-through" : ""}`
                + `${spot.tone ? ` tone-${spot.tone}` : ""}${wanted.moving && spot.target ? " is-target" : ""}${wanted.moving && spot.here ? " is-here" : ""}`;
            put(node, "class", `map-spot map-kind-${spot.kind}${state}`);
            put(node, "opacity", finely(item.opacity));
            if (spot.kind !== "elsewhere")
                drawFurniture(item, look);
            const sorted = [...pots].sort((a, b) => {
                const gap = eye.near(a.plant.x, a.plant.y, a.plant.z) - eye.near(b.plant.x, b.plant.y, b.plant.z);
                return Math.abs(gap) < 0.001 ? 0 : gap;
            });
            sorted.forEach(pot => movePlant(pot, item, look));
            if (spot.kind !== "elsewhere")
                item.levels.forEach((level, i) => arrange(level.plants, sorted.filter(pot => pot.level === i).map(pot => pot.node)));
        }
        drawGlass(look);
        drawOver(look);
    }

    // A wall we look through that something hangs on, so a shelf on it doesn't look like a table out on the floor
    function drawGlass({ at }) {
        wallEnds(room).forEach(([[ax, ay], [bx, by]], i) => {
            const opacity = Math.max(0, ...[...spots.values()]
                .filter(({ spot }) => spot.wall === i && (spot.kind === "wallShelf" || spot.kind === "windowsill"))
                .map(item => item.through * (now.shown[item.spot.id] ?? 1)));
            display(glass[i], opacity > 0.01);
            put(glass[i], "opacity", finely(opacity));
            put(glass[i], "points", dots([at(ax, ay), at(bx, by), at(bx, by, room.height), at(ax, ay, room.height)]));
        });
    }

    function drawRoom({ eye, at, standing }) {
        const { width, depth, height } = room;
        const ground = dots([at(0, 0), at(width, 0), at(width, depth), at(0, depth)]);
        put(floor, "points", ground);
        put(floor, "class", room.floorTone ? `map-floor tone-${room.floorTone}` : "map-floor");
        put(outside, "points", ground);
        display(outside, standing < 1);
        put(outside, "opacity", finely(1 - standing));

        const boards = [];
        if (width >= depth)
            for (let y = 0.5; y < depth - 0.1; y += 0.5)
                boards.push([at(0, y), at(width, y)]);
        else
            for (let x = 0.5; x < width - 0.1; x += 0.5)
                boards.push([at(x, 0), at(x, depth)]);
        put(planks, "d", strokes(boards));

        wallEnds(room).forEach(([[ax, ay], [bx, by]], i) => {
            const opacity = clamp(eye.facing(i) * 4);
            const { face, skirting } = walls[i];
            display(face, opacity > 0.01);
            display(skirting, opacity > 0.01);
            put(face, "points", dots([at(ax, ay), at(bx, by), at(bx, by, height), at(ax, ay, height)]));
            put(face, "opacity", finely(opacity));
            put(skirting, "points", dots([at(ax, ay), at(bx, by), at(bx, by, 0.08), at(ax, ay, 0.08)]));
            put(skirting, "opacity", finely(opacity));
        });

        const chosen = wallEnds(room)[WALLS.indexOf(wanted.wall)];
        const facing = chosen ? clamp(eye.facing(WALLS.indexOf(wanted.wall)) * 4) : 0;
        display(chosenFace, facing > 0.01 && standing > 0);
        display(chosenLine, !!chosen);
        if (chosen) {
            const [[ax, ay], [bx, by]] = chosen;
            put(chosenFace, "points", dots([at(ax, ay), at(bx, by), at(bx, by, height), at(ax, ay, height)]));
            put(chosenFace, "opacity", finely(facing));
            // Where it meets the floor, which is all that shows of it from above and from behind
            put(chosenLine, "d", strokes([[at(ax, ay), at(bx, by)]]));
        }

        for (const { window, spot } of spots.values())
            if (window)
                drawWindow(window, spot, { eye, at, standing });
    }

    // Above a windowsill on its wall, and from above a line in the wall
    function drawWindow(drawn, spot, { eye, at, standing }) {
        const onSide = spot.wall % 2 === 1;
        const point = (k, z) => {
            const along = 0.02 + 0.96 * k;
            return onSide
                ? at(spot.wall === 1 ? 0 : room.width, spot.y + spot.d * along, z)
                : at(spot.x + spot.w * along, spot.wall === 0 ? 0 : room.depth, z);
        };
        const low = Math.min(spot.z1 + 0.06, room.height);
        const high = clamp(spot.z1 + 1.15, low, Math.max(low, room.height - 0.18));
        const opacity = clamp(eye.facing(spot.wall) * 4) * standing;
        const panes = Math.max(2, Math.round((onSide ? spot.d : spot.w) / 0.8));
        display(drawn.node, opacity > 0.01);
        put(drawn.node, "opacity", finely(opacity));
        put(drawn.pane, "points", dots([point(0, low), point(1, low), point(1, high), point(0, high)]));
        put(drawn.bars, "d", strokes(Array.from({ length: panes - 1 }, (_, i) => [point((i + 1) / panes, low), point((i + 1) / panes, high)])));
        display(drawn.line, standing < 1);
        put(drawn.line, "opacity", finely(1 - standing));
        put(drawn.line, "d", strokes([[point(0, 0), point(1, 0)]]));
    }

    // The space a thing takes up, for what is in front of what
    function spaceOf({ item: { spot }, pots }) {
        const tall = PLANT_TALL * spot.plantScale;
        if (spot.kind === "elsewhere") {
            const [{ plant: { x, y, z } }] = pots;
            const side = 0.1 * spot.plantScale;
            return { lo: [x - side, y - side, z], hi: [x + side, y + side, z + tall] };
        }
        const [x, y, X, Y] = [spot.x, spot.y, spot.x + spot.w, spot.y + spot.d];
        if (spot.kind === "hanging")
            return { lo: [x, y, Math.max(0, spot.z0 - tall * 0.4)], hi: [X, Y, Math.max(room.height, spot.z1)] };
        const [bottom, top] = heightsOf(spot);
        // A mat lies under whatever stands on it
        const solid = { lo: [x, y, spot.kind === "floor" ? -0.02 : bottom], hi: [X, Y, top] };
        return { lo: solid.lo, hi: [X, Y, pots.length ? Math.max(top, spot.levels.at(-1) + tall) : top], solid };
    }

    function moveBox(box, spot, z0, z1, { eye, at }) {
        const [x, y, X, Y] = [spot.x, spot.y, spot.x + spot.w, spot.y + spot.d];
        const [a, b] = [eye.sin > 0 ? X : x, eye.cos > 0 ? Y : y];
        put(box.sideX, "points", dots([at(a, y, z0), at(a, Y, z0), at(a, Y, z1), at(a, y, z1)]));
        put(box.sideY, "points", dots([at(x, b, z0), at(X, b, z0), at(X, b, z1), at(x, b, z1)]));
        put(box.top, "points", dots([at(x, y, z1), at(X, y, z1), at(X, Y, z1), at(x, Y, z1)]));
    }

    function drawFurniture(item, look) {
        const { spot } = item;
        if (item.hanger) {
            drawHanger(item, look);
            return;
        }
        const { eye, scale, at, standing } = look;
        const [x, y, X, Y] = [spot.x, spot.y, spot.x + spot.w, spot.y + spot.d];
        const [bottom, top] = heightsOf(spot);
        const highest = spot.levels.at(-1);

        if (item.drops) {
            // Down the wall to its foot
            const ends = [[[x, y], [X, y]], [[x, y], [x, Y]], [[x, Y], [X, Y]], [[X, y], [X, Y]]][spot.wall] ?? [];
            display(item.drops, item.through > 0.01);
            put(item.drops, "opacity", finely(item.through * 0.8));
            put(item.drops, "d", strokes(ends.map(end => [at(...end, bottom), at(...end, landing(spot, ...end, bottom))])));
        }
        item.levels.forEach((level, i) => {
            const z1 = spot.kind === "standingShelf" ? spot.levels[i] : top;
            moveBox(level.box, spot, spot.kind === "standingShelf" ? Math.max(0, z1 - BOARD) : bottom, z1, look);
            if (level.soil) {
                const rim = Math.min(0.06, spot.w / 5, spot.d / 5);
                put(level.soil, "points", dots([at(x + rim, y + rim, z1), at(X - rim, y + rim, z1), at(X - rim, Y - rim, z1), at(x + rim, Y - rim, z1)]));
            }
            // From above, only what is on the top board shows
            const isTop = spot.levels[i] === highest;
            display(level.plants, isTop || standing > 0.01);
            put(level.plants, "opacity", isTop ? 1 : finely(standing));
        });
        if (item.backPosts) {
            const posts = [[x, y], [X, y], [X, Y], [x, Y]].sort((a, b) => eye.near(...a) - eye.near(...b))
                .map(corner => [at(...corner, 0), at(...corner, top)]);
            for (const [path, pair] of [[item.backPosts, posts.slice(0, 2)], [item.frontPosts, posts.slice(2)]]) {
                put(path, "d", strokes(pair));
                put(path, "stroke-width", pixel(clamp(scale * 0.032, 1.6, 8)));
                put(path, "opacity", finely(standing));
            }
        }
        targets.push({ spot: spot.id, plant: null, shape: outline(corners([x, y, bottom, X, Y, top]).map(p => at(...p))), faint: item.opacity < 0.9 });
    }

    // With nothing in it yet, a dish hangs there, so the spot can still be seen and tapped
    function drawHanger(item, { scale, at, standing }) {
        const { spot } = item;
        const { cords, dish } = item.hanger;
        const empty = item.pots.length === 0;
        display(cords, empty);
        display(dish, empty);
        if (!empty)
            return;
        const [mx, my] = [spot.x + spot.w / 2, spot.y + spot.d / 2];
        const [px, py] = at(mx, my, spot.z0);
        const hook = at(mx, my, Math.max(room.height, spot.z0));
        const wide = clamp(scale * 0.13, 4, 40);
        put(cords, "d", strokes([[hook, [px - wide, py]], [hook, [px + wide, py]]]));
        put(cords, "opacity", finely(standing));
        put(dish, "cx", pixel(px));
        put(dish, "cy", pixel(py));
        put(dish, "rx", pixel(wide));
        put(dish, "ry", pixel(wide * lerp(1, 0.4, standing)));
        targets.push({ spot: spot.id, plant: null, shape: square(px - wide, py - wide, px + wide, py + wide), faint: item.opacity < 0.9 });
    }

    // What a line straight down comes to: the top of the furniture under it, or the floor
    function landing(own, x, y, z) {
        return room.spots
            .filter(spot => spot.id !== own.id && spot.kind !== "elsewhere" && spot.kind !== "hanging")
            .filter(spot => x > spot.x && x < spot.x + spot.w && y > spot.y && y < spot.y + spot.d)
            .map(spot => heightsOf(spot)[1])
            .reduce((found, top) => top < z ? Math.max(found, top) : found, 0);
    }

    function movePlant(drawn, item, { eye, scale, at, standing }) {
        const { plant, spot } = drawn;
        const [px, py] = at(plant.x, plant.y, plant.z);
        const k = clamp(scale * PLANT_UNIT * spot.plantScale, 0.26, 3.4);
        const hanging = spot.kind === "hanging";
        put(drawn.node, "class", `map-pot map-green-${plant.look % 5} is-${plant.shape}${plant.tone ? ` tone-${plant.tone}` : ""}${plant.id === wanted.plant ? " is-picked" : ""}`);
        const ringed = plant.mark === "check" || plant.mark === "tick" || plant.mark === "case";
        display(drawn.marked, ringed);
        if (ringed) {
            put(drawn.marked, "class", `map-mark-ring is-${plant.mark}`);
            put(drawn.marked, "cy", finely(-14 * standing));
        }
        put(drawn.body, "transform", `translate(${pixel(px)} ${pixel(py)}) scale(${finely(k)})`);
        display(drawn.above, standing < 1);
        display(drawn.front, standing > 0);
        put(drawn.above, "opacity", finely(1 - standing));
        put(drawn.front, "opacity", finely(standing));
        put(drawn.picked, "cy", finely(-14 * standing));
        put(drawn.halo, "rx", hanging ? 21 : 16);
        put(drawn.halo, "ry", hanging ? 21 : finely(16 * Math.max(0.15, eye.towards[2])));
        put(drawn.halo, "cy", hanging ? finely(-10 * standing) : 0);

        display(drawn.drop, hanging && standing > 0);
        display(drawn.cords, hanging && standing > 0);
        display(drawn.ring, hanging && standing < 1);
        if (hanging) {
            put(drawn.drop, "d", strokes([[[px, py], at(plant.x, plant.y, landing(spot, plant.x, plant.y, plant.z))]]));
            put(drawn.drop, "opacity", finely(standing * (1 - now.face) * 0.7));
            put(drawn.ring, "cx", pixel(px));
            put(drawn.ring, "cy", pixel(py));
            put(drawn.ring, "r", pixel(19 * k));
            put(drawn.ring, "opacity", finely(1 - standing));
            const hook = at(plant.x, plant.y, Math.max(room.height, plant.z + 0.3));
            put(drawn.cords, "d", strokes([[hook, [px - 7.5 * k, py - 13 * k]], [hook, [px + 7.5 * k, py - 13 * k]]]));
            put(drawn.cords, "opacity", finely(standing));
        }

        drawn.place = { x: px, k, top: py - lerp(16, 32, standing) * k, bottom: py + lerp(16, hanging ? 11 : 3, standing) * k };
        // From above, the plants on the lower boards of a shelf can't be seen, so they can't be tapped either
        drawn.item = item;
        drawn.seen = standing > 0.5 || spot.levels[drawn.level] === spot.levels.at(-1);
        if (drawn.seen)
            targets.push({
                spot: spot.id, plant: plant.id, faint: item.opacity < 0.9,
                shape: square(px - 12 * k, drawn.place.top, px + 12 * k, drawn.place.bottom)
            });
    }

    // --- Names and counts on top ---

    // Writes a name and measures it, cut off when it is wider than there is room for
    function write(pill, name, most) {
        display(pill.node, true);
        if (pill.name === name && pill.most === most)
            return;
        const { text } = pill;
        const font = parseFloat(globalThis.getComputedStyle?.(text)?.fontSize) || 13;
        const long = () => number(text.getComputedTextLength?.(), 0) || text.textContent.length * font * 0.55;
        text.textContent = name;
        for (let keep = name.length; keep > 1 && long() > most;) {
            keep = Math.min(keep - 1, Math.ceil(keep * most / long()));
            text.textContent = `${name.slice(0, keep).trimEnd()}…`;
        }
        Object.assign(pill, { name, most, font, width: long() + font * 1.1, height: font * 1.75 });
    }

    // Puts it with its middle at x and its top at y, or as near as it can be inside the drawing
    function movePill(pill, x, y) {
        const { width, height, font } = pill;
        const left = clamp(x - width / 2, 4, Math.max(4, size.width - width - 4));
        const top = clamp(y, 4, Math.max(4, size.height - height - 4));
        put(pill.back, "x", pixel(left));
        put(pill.back, "y", pixel(top));
        put(pill.back, "width", pixel(width));
        put(pill.back, "height", pixel(height));
        put(pill.back, "rx", pixel(font * 0.6));
        put(pill.text, "x", pixel(left + width / 2));
        put(pill.text, "y", pixel(top + height / 2 + font * 0.35));
        return { left, top, right: left + width, bottom: top + height };
    }

    function drawOver({ at }) {
        const most = Math.max(20, size.width - 40);

        for (const item of spots.values())
            drawBadge(item, at);
        drawSpotSigns();
        for (const drawn of plants.values())
            drawSigns(drawn);

        // The spot that is picked: above it in the room, and under it when it fills the drawing
        const spot = pickedSpot();
        const points = targets.filter(target => target.spot === spot?.id).flatMap(target => target.shape);
        const [xs, ys] = [points.map(p => p[0]), points.map(p => p[1])];
        let named = null;
        if (points.length && spot.name) {
            // Zoomed in, with its lux or whatever else the colour says about it
            write(spotLabel, spot.tag && wanted.zoomed ? `${spot.name} · ${spot.tag}` : spot.name, most);
            const above = Math.min(...ys) - spotLabel.height - 8;
            named = movePill(spotLabel, (Math.min(...xs) + Math.max(...xs)) / 2, lerp(above, Math.max(...ys) + 10, now.zoom));
        } else {
            display(spotLabel.node, false);
        }

        // And the plant that is picked on it, which matters more if there isn't room for both
        const drawn = wanted.zoomed && wanted.plant !== null ? plants.get(wanted.plant) : null;
        const counted = countedPick(spot);
        const badge = counted === null ? null : spots.get(spot.id).badge?.place;
        const name = counted ?? drawn?.plant.name;
        if (name && points.length && (counted === null ? drawn.place && drawn.spot === spot : badge)) {
            write(plantLabel, name, most);
            const own = badge ? movePill(plantLabel, (badge.left + badge.right) / 2, badge.top - plantLabel.height - 5)
                : movePill(plantLabel, drawn.place.x, drawn.place.top - plantLabel.height - 5);
            if (named && own.left < named.right && named.left < own.right && own.top < named.bottom && named.top < own.bottom)
                display(spotLabel.node, false);
        } else {
            display(plantLabel.node, false);
        }

    }

    // With more contrast the tags show on everything, not only on the spot that fills the drawing
    const moreContrast = () => doc.documentElement?.getAttribute?.("data-contrast") === "more";

    // How far a spot reaches in the drawing, from what can be tapped on it, or null when nothing can be
    function extentOf(spot) {
        const points = targets.filter(target => target.spot === spot.id).flatMap(target => target.shape);
        if (!points.length)
            return null;
        const [xs, ys] = [points.map(p => p[0]), points.map(p => p[1])];
        return { left: Math.min(...xs), right: Math.max(...xs), top: Math.min(...ys), bottom: Math.max(...ys) };
    }

    // A lamp over a spot under a grow light, and with more contrast its tag under it
    function drawSpotSigns() {
        const zoomed = wanted.zoomed ? pickedSpot() : null;
        for (const item of spots.values()) {
            const { spot } = item;
            const extent = item.hidden || spot.kind === "elsewhere" ? null : extentOf(spot);
            const lamp = extent !== null && spot.mark === "lamp" && (zoomed === null || zoomed === spot);
            if (lamp && !item.lamp) {
                item.lamp = make("g", "map-lamp", signLayer);
                put(make("circle", "map-sign-back", item.lamp), "r", 9);
                put(make("path", "map-lamp-shade", item.lamp), "d", "M-5.5 1.5H5.5L3.4-4H-3.4Z");
                put(make("path", "map-lamp-light", item.lamp), "d", "M-3.4 4.2L-4.4 6.4M0 4.4V6.8M3.4 4.2L4.4 6.4M0-4V-6.5");
            }
            if (item.lamp) {
                display(item.lamp, lamp);
                if (lamp)
                    put(item.lamp, "transform", `translate(${pixel(clamp(extent.left + 6, 12, size.width - 12))} ${pixel(clamp(extent.top - 4, 12, size.height - 12))})`);
            }
            const tagged = extent !== null && spot.tag !== null && zoomed === null && moreContrast();
            if (tagged) {
                item.tag ??= makePill("map-tag map-spot-tag", tagLayer);
                write(item.tag, spot.tag, size.width);
                movePill(item.tag, (extent.left + extent.right) / 2, extent.bottom + 3);
            } else if (item.tag) {
                display(item.tag.node, false);
            }
        }
    }

    // The days or lux a thing has under it, and over it the bug or the tick for pests
    function drawSigns(drawn) {
        const { plant, spot, item } = drawn;
        const seen = drawn.seen && item && !item.hidden && drawn.place;
        const open = wanted.zoomed && spot.id === wanted.spot;
        const tagged = seen && plant.tag !== null && (open || moreContrast());
        if (tagged) {
            drawn.tag ??= makePill("map-tag", tagLayer);
            write(drawn.tag, plant.tag, size.width);
            put(drawn.tag.node, "opacity", finely(item.opacity));
            movePill(drawn.tag, drawn.place.x, drawn.place.bottom + 2);
        } else if (drawn.tag) {
            display(drawn.tag.node, false);
        }

        const signed = seen && (plant.mark === "bug" || plant.mark === "tick");
        if (signed && !drawn.sign) {
            const node = make("g", "map-sign", signLayer);
            put(make("circle", "map-sign-back", node), "r", 7.5);
            const bug = make("g", "map-sign-bug", node);
            const body = make("ellipse", null, bug);
            for (const [name, value] of [["cy", 1], ["rx", 2.4], ["ry", 3.1]])
                put(body, name, value);
            const head = make("circle", null, bug);
            put(head, "cy", -3.1);
            put(head, "r", 1.4);
            put(make("path", "map-sign-legs", bug), "d", "M-2.3-.4H-4.8M2.3-.4H4.8M-2.1 2.2L-4.2 3.8M2.1 2.2L4.2 3.8M-1.8-2.2L-3.6-4M1.8-2.2L3.6-4");
            const tick = make("path", "map-sign-tick", node);
            put(tick, "d", "M-3.4.2L-1.2 2.4 3.4-2.4");
            drawn.sign = { node, bug, tick };
        }
        if (drawn.sign) {
            display(drawn.sign.node, signed);
            if (signed) {
                put(drawn.sign.node, "class", `map-sign is-${plant.mark}`);
                display(drawn.sign.bug, plant.mark === "bug");
                display(drawn.sign.tick, plant.mark === "tick");
                put(drawn.sign.node, "opacity", finely(item.opacity));
                const { x, k, top } = drawn.place;
                put(drawn.sign.node, "transform", `translate(${pixel(clamp(x + 10 * k + 3, 9, size.width - 9))} ${pixel(clamp(top + 6, 9, size.height - 9))})`);
            }
        }
    }

    // The name of the plant that is picked when it is one of those a spot only counts, or null
    function countedPick(spot) {
        if (!spot || spot.id !== wanted.spot || !wanted.zoomed || wanted.plant === null)
            return null;
        const pot = plants.get(wanted.plant);
        const under = wanted.view === "flat" && pot?.spot === spot && pot.level < spot.levels.length - 1;
        return under ? pot.plant.name : spot.rest.get(wanted.plant) ?? null;
    }

    // How many plants a spot has that aren't drawn. From above, those on the lower boards are among them.
    function drawBadge(item, at) {
        const { spot, pots } = item;
        const under = wanted.view === "flat" ? pots.filter(pot => pot.level < spot.levels.length - 1).length : 0;
        const onItsOwn = spot.kind === "elsewhere" || spot.kind === "hanging";
        if (spot.more + under === 0 || item.hidden || (onItsOwn && pots.length === 0)) {
            if (item.badge) {
                display(item.badge.node, false);
                item.badge.place = null;
            }
            return;
        }
        item.badge ??= makePill("map-badge", badgeLayer);
        put(item.badge.node, "class", countedPick(spot) === null ? "map-badge" : "map-badge is-picked");
        write(item.badge, `+${spot.more + under}`, size.width);
        // Easy to read on a faint spot too, but gone from the others while one fills the drawing
        put(item.badge.node, "opacity", finely(clamp(((now.shown[spot.id] ?? 1) - 0.3) / 0.7)));
        if (onItsOwn) {
            const { x, k, bottom } = pots.at(-1).place;
            item.badge.place = movePill(item.badge, x + 18 * k, bottom - item.badge.height);
        } else {
            // At the right end of the top board
            const { x, y, w, d, levels } = spot;
            const end = [[x, y], [x + w, y], [x + w, y + d], [x, y + d]].map(([a, b]) => at(a, b, levels.at(-1)))
                .reduce((best, p) => p[0] > best[0] + 0.5 || (p[0] > best[0] - 0.5 && p[1] < best[1]) ? p : best);
            item.badge.place = movePill(item.badge, end[0], end[1] - item.badge.height / 2);
        }
    }

    // --- Taps ---

    function hit(event, touch) {
        const box = svg.getBoundingClientRect?.();
        if (!(box?.width > 0) || !(box.height > 0))
            return null;
        const x = (event.clientX - box.left) / box.width * size.width;
        const y = (event.clientY - box.top) / box.height * size.height;
        // While moving, a plant stands for its spot, and only a spot it can go to counts. What is hit is found
        // among everything, so a tap on what stands next to such a spot doesn't land on the spot.
        if (wanted.moving) {
            const found = tapped(targets, x, y, { touch: true });
            return found && spots.get(found.spot)?.spot.target ? { spot: found.spot, plant: null } : null;
        }
        return tapped(targets, x, y, { touch, zoomed: wanted.zoomed ? pickedSpot()?.id ?? null : null });
    }

    const onDown = event => lastDown = { type: event.pointerType, x: event.clientX, y: event.clientY };

    const onClick = event => {
        // A drag that ends here isn't a tap
        if (lastDown && Math.hypot(event.clientX - lastDown.x, event.clientY - lastDown.y) > 10)
            return;
        // Some browsers say on the click what was used, others only when it went down
        const found = hit(event, (event.pointerType || lastDown?.type || "mouse") !== "mouse");
        if (!found)
            return;
        try {
            dotnet?.invokeMethodAsync("OnPicked", found.spot, found.plant)?.catch?.(() => { });
        } catch {
            // The page is gone
        }
    };

    const onMove = event => {
        if (event.pointerType === "mouse")
            put(svg, "data-over", hit(event, false) ? "pick" : "");
    };

    const onLeave = () => put(svg, "data-over", "");

    svg.addEventListener("pointerdown", onDown);
    svg.addEventListener("click", onClick);
    svg.addEventListener("pointermove", onMove);
    svg.addEventListener("pointerleave", onLeave);

    const observer = typeof globalThis.ResizeObserver === "function" ? new globalThis.ResizeObserver(() => ask()) : null;
    observer?.observe(svg);

    // --- What the page calls ---

    const answer = () => ({ turn: quarter(turn) });

    // A shelf is hard to see into from the side, so its wall comes all the way round when it fills the drawing
    const bringRound = wall => {
        // Arranging the room itself, or what is in the middle of it: seen as when the map first opens
        if (wanted.wall === "middle") {
            turn = turnToShow("wall", "back", turn);
            return;
        }
        const picked = pickedSpot();
        const straight = wanted.view === "d3" && wanted.zoomed && picked !== null && isShelf(picked);
        turn = turnToShow(straight ? "wall" : wanted.view, wall ?? -1, turn);
    };

    measure();
    build();
    bringRound(wanted.wall ?? pickedSpot()?.wall);
    go();

    return {
        update(next) {
            if (gone)
                return answer();
            const wall = pickedSpot()?.wall;
            room = tidyScene(next);
            build();
            // The picked spot was put on another wall
            if (pickedSpot()?.wall !== wall)
                bringRound(pickedSpot()?.wall);
            go();
            return answer();
        },
        show(next) {
            if (gone)
                return answer();
            const was = wanted;
            wanted = tidyState(next);
            // Only when there is something else to look at, so it doesn't undo a turn the person made
            if (wanted.spot !== was.spot || wanted.view !== was.view || (wanted.zoomed && !was.zoomed) || (wanted.wall !== was.wall && wanted.wall !== null))
                bringRound(wanted.wall ?? pickedSpot()?.wall);
            go();
            return answer();
        },
        turn() {
            if (gone)
                return answer();
            turn += 1;
            wanted = { ...wanted, zoomed: false };
            go();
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
