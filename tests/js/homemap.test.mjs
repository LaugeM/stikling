import test from "node:test";
import assert from "node:assert/strict";

import {
    attach, cameraFor, drawingOrder, eyeOf, frameFor, roomPoints, spotBox, tapped, tidyScene, turnToShow
} from "../../src/Stikling.Web/wwwroot/js/homemap.js";

const VIEWS = ["d3", "flat", "wall"];
const room = { width: 5, depth: 4, height: 2.4 };
const size = { width: 400, height: 500 };
const about = (actual, expected, gap = 0.01) => assert.ok(Math.abs(actual - expected) < gap, `${actual} is not about ${expected}`);

// Where a point is drawn, in pixels
function pointer(camera, frame, to = size) {
    const eye = eyeOf(camera);
    return (x, y, z = 0) => {
        const [a, b] = eye.flat(x, y, z);
        return [(a - frame.x) * frame.scale + to.width / 2, (b - frame.y) * frame.scale + to.height / 2];
    };
}

const plant = (id, x, y, z, more) => ({ id, name: `Plant ${id}`, x, y, z, look: 3, ...more });
const spot = (id, more) => ({
    id, name: `Spot ${id}`, kind: "table", wall: "middle", x: 2, y: 1.5, w: 1, d: 0.6, z0: 0, z1: 0.7,
    levels: [0.7], plantScale: 1, more: 0, plants: [], ...more
});

// A table in the middle, a shelf on the back wall and one on the front, and two plants on the floor
const home = () => ({
    ...room,
    spots: [
        spot("table", { plants: [plant("t1", 2.3, 1.8, 0.7), plant("t2", 2.8, 1.8, 0.7)] }),
        spot("shelf", {
            kind: "standingShelf", wall: "back", x: 3.6, y: 0, w: 1, d: 0.4, z1: 1.4, levels: [0.2, 0.8, 1.4], more: 8,
            plants: [plant("s1", 3.9, 0.2, 0.2), plant("s2", 4.3, 0.2, 0.2), plant("s3", 3.9, 0.2, 1.4)]
        }),
        spot("sofa", { kind: "wallShelf", wall: "front", x: 1, y: 3.75, w: 1.2, d: 0.25, z0: 1.3, z1: 1.35, levels: [1.35], plants: [plant("f1", 1.5, 3.9, 1.35)] }),
        spot("hook", { kind: "hanging", wall: "left", x: 0.1, y: 1, w: 0.3, d: 0.6, z0: 1.5, z1: 1.5, levels: [1.5], plants: [plant("h1", 0.25, 1.2, 1.5)] }),
        spot("sill", { kind: "windowsill", wall: "left", x: 0, y: 2, w: 0.2, d: 1.2, z0: 0.8, z1: 0.85, levels: [0.85] }),
        spot("rest", { kind: "elsewhere", x: 1, y: 2.5, w: 3, d: 1, z1: 0, levels: [0], plants: [plant("e1", 1.2, 2.8, 0), plant("e2", 3.8, 3.1, 0)] })
    ]
});
const POTS = 9;
const THINGS = 7;   // the five spots, and each plant on no spot by itself

// --- A small fake of the svg and the browser around it ---

let made = 0;
const doc = { createElementNS: (_, name) => new FakeElement(name) };

class FakeElement {
    constructor(name) {
        made++;
        this.name = name;
        this.attributes = {};
        this.childNodes = [];
        this.parentNode = null;
        this.ownText = "";
        this.listeners = {};
        this.ownerDocument = doc;
    }

    get firstChild() { return this.childNodes[0] ?? null; }
    get textContent() { return this.ownText; }
    set textContent(value) { this.ownText = String(value); }
    set innerHTML(_) { throw new Error("Names are only ever set as text"); }

    setAttribute(name, value) {
        assert.doesNotMatch(String(value), /NaN|Infinity|undefined|null/, `${this.name} ${name}`);
        this.attributes[name] = String(value);
    }

    appendChild(child) { return this.insertBefore(child, null); }

    insertBefore(child, before) {
        child.remove();
        const at = before ? this.childNodes.indexOf(before) : this.childNodes.length;
        this.childNodes.splice(at, 0, child);
        child.parentNode = this;
        return child;
    }

    remove() {
        if (!this.parentNode)
            return;
        this.parentNode.childNodes.splice(this.parentNode.childNodes.indexOf(this), 1);
        this.parentNode = null;
    }

    addEventListener(type, listener) { (this.listeners[type] ??= []).push(listener); }
    removeEventListener(type, listener) { this.listeners[type] = this.listeners[type]?.filter(l => l !== listener); }
    fire(type, event) { this.listeners[type]?.forEach(listener => listener(event)); }
    all() { return [this, ...this.childNodes.flatMap(child => child.all())]; }
    withClass(name) { return this.all().filter(e => e.attributes.class?.split(" ").includes(name)); }
}

// An svg of this size, with the frames of its animation run by hand
function page({ width = size.width, height = size.height, still = true } = {}) {
    const svg = new FakeElement("svg");
    const box = { left: 10, top: 20, width, height };
    svg.getBoundingClientRect = () => box;
    let waiting = null;
    const observed = { resized: null, stopped: false };
    globalThis.requestAnimationFrame = callback => { waiting = callback; return 1; };
    globalThis.cancelAnimationFrame = () => { waiting = null; };
    globalThis.ResizeObserver = class {
        constructor(callback) { observed.resized = callback; }
        observe() { }
        disconnect() { observed.stopped = true; }
    };
    globalThis.stiklingTheme = { reducedMotion: () => still };
    const picks = [];
    const dotnet = { invokeMethodAsync: async (method, ...args) => { assert.equal(method, "OnPicked"); picks.push(args); } };
    const frame = time => {
        const callback = waiting;
        waiting = null;
        callback?.(time);
    };
    return {
        svg, box, picks, dotnet, observed, frame,
        isMoving: () => waiting !== null,
        // Runs the animation to its end
        settle() {
            for (let time = 0; waiting && time < 5000; time += 50)
                frame(time);
        },
        tap(x, y, pointerType = "touch", more) {
            const at = { clientX: x + box.left, clientY: y + box.top };
            svg.fire("pointerdown", { ...at, pointerType });
            svg.fire("click", { ...at, pointerType, ...more });
        }
    };
}

const look = (view = "d3", more) => ({ view, spot: null, plant: null, zoomed: false, ...more });

// Where a plant was last drawn
function drawnAt(svg, name) {
    const { parentNode: group } = svg.all().find(e => e.name === "title" && e.textContent === name);
    const body = group.childNodes.find(e => e.attributes.transform?.startsWith("translate("));
    const [, x, y] = /translate\((\S+) (\S+)\)/.exec(body.attributes.transform);
    return { x: +x, y: +y, group };
}

const isShown = element => element.attributes.display !== "none" && (!element.parentNode || isShown(element.parentNode));
const labels = svg => svg.withClass("map-label").filter(isShown).map(e => e.withClass("map-text")[0].textContent);
const on = (p, name) => {
    const { x, y } = drawnAt(p.svg, name);
    return [x, y - 8];
};

// --- Looking at the room ---

test("from above, a point is where it is on the floor plan, however high it is", () => {
    const [x, y] = eyeOf(cameraFor("flat", 0)).flat(2, 3, 1.5);
    about(x, 2);
    about(y, 3);
});

test("facing the back wall, along is across and up is up", () => {
    const [x, y] = eyeOf(cameraFor("wall", 0)).flat(2, 3, 1.5);
    about(x, 2);
    about(y, -1.5);
});

test("each wall is seen from inside the room, with its left end to the left", () => {
    const leftEnds = [[0, 0], [0, 4], [5, 4], [5, 0]];
    const rightEnds = [[5, 0], [0, 0], [0, 4], [5, 4]];
    for (let turn = 0; turn < 4; turn++) {
        const eye = eyeOf(cameraFor("wall", turn));
        assert.ok(eye.flat(...leftEnds[turn])[0] < eye.flat(...rightEnds[turn])[0], `turn ${turn}`);
        about(eye.facing(turn), 1);
    }
});

test("in 3D the wall of the turn and the next one stand at the back", () => {
    for (let turn = 0; turn < 4; turn++) {
        const eye = eyeOf(cameraFor("d3", turn));
        assert.deepEqual([0, 1, 2, 3].filter(wall => eye.facing(wall) > 0), [turn, (turn + 1) % 4].sort());
    }
});

test("3D opens with the back wall behind and the left wall at the left", () => {
    const eye = eyeOf(cameraFor("d3", 0));
    const [corner, right, front] = [eye.flat(0, 0), eye.flat(5, 0), eye.flat(0, 4)];
    assert.ok(right[0] > corner[0] && front[0] < corner[0]);
    assert.ok(right[1] > corner[1] && front[1] > corner[1]);
    assert.ok(eye.facing(0) > eye.facing(1), "the back wall more than the left");
    assert.ok(eye.near(2, 3) > eye.near(2, 1), "nearer the front is nearer the viewer");
    assert.ok(eye.near(2, 1, 1) > eye.near(2, 1, 0));
});

test("the whole room is inside the drawing in every view and turn, and fills it one way", () => {
    for (const to of [size, { width: 380, height: 400 }, { width: 1100, height: 720 }, { width: 300, height: 900 }]) {
        for (const view of VIEWS) {
            for (let turn = 0; turn < 4; turn += 0.25) {
                const camera = cameraFor(view, turn);
                const at = pointer(camera, frameFor(room, camera, to), to);
                const points = roomPoints(room, eyeOf(camera)).map(p => at(...p));
                assert.ok(points.every(([x, y]) => x >= 15 && x <= to.width - 15 && y >= 15 && y <= to.height - 15), `${view} ${turn}`);
                const [xs, ys] = [points.map(p => p[0]), points.map(p => p[1])];
                const spare = Math.min(to.width - Math.max(...xs) + Math.min(...xs), to.height - Math.max(...ys) + Math.min(...ys));
                assert.ok(spare < 40, `${view} ${turn} leaves ${spare}`);
            }
        }
    }
});

test("a zoomed spot is larger, and all of its plants are in the drawing", () => {
    const scene = tidyScene(home());
    for (const view of VIEWS) {
        for (const one of scene.spots) {
            const camera = { ...cameraFor(view, 0), zoom: 1 };
            const box = spotBox(one);
            const whole = frameFor(scene, { ...camera, zoom: 0 }, size, box);
            const close = frameFor(scene, camera, size, box);
            assert.ok(close.scale >= whole.scale, `${view} ${one.id}`);
            const at = pointer(camera, close);
            for (const p of one.plants.length ? one.plants : [{ x: one.x, y: one.y, z: one.z1 }]) {
                const [x, y] = at(p.x, p.y, p.z);
                assert.ok(x > 0 && x < size.width && y > 0 && y < size.height, `${view} ${one.id}`);
            }
            const half = frameFor(scene, { ...camera, zoom: 0.5 }, size, box);
            assert.ok(half.scale >= whole.scale && half.scale <= close.scale);
        }
    }
});

test("zooming in on something tiny stops before it fills the drawing", () => {
    const scene = tidyScene({ ...room, spots: [spot("pot", { w: 0.05, d: 0.05, z1: 0.05, levels: [0.05] })] });
    const to = { width: 1100, height: 720 };
    assert.ok(frameFor(scene, { ...cameraFor("d3", 0), zoom: 1 }, to, spotBox(scene.spots[0])).scale < 341);
});

// --- Turning ---

test("turning to a wall goes the shortest way", () => {
    assert.equal(turnToShow("wall", "right", 0), -1);
    assert.equal(turnToShow("wall", "left", 0), 1);
    assert.equal(turnToShow("wall", "front", 0), 2);
    assert.equal(turnToShow("wall", "back", 3), 4);
    assert.equal(turnToShow("wall", "back", 7), 8);
});

test("in 3D a wall shows on two turns, and nothing turns when it shows already", () => {
    assert.equal(turnToShow("d3", "back", 0), 0);
    assert.equal(turnToShow("d3", "left", 0), 0);
    assert.equal(turnToShow("d3", "front", 0), 1);
    assert.equal(turnToShow("d3", "right", 0), -1);
    assert.equal(turnToShow("d3", "back", 3), 3);
});

test("nothing turns for the middle of the room, an unknown wall, or from above", () => {
    assert.equal(turnToShow("d3", "middle", 2), 2);
    assert.equal(turnToShow("wall", "ceiling", 2), 2);
    assert.equal(turnToShow("wall", -1, 2), 2);
    assert.equal(turnToShow("flat", "front", 0), 0);
});

// --- What is in front of what ---

const box = (x, y, z, w, d, h) => ({ lo: [x, y, z], hi: [x + w, y + d, z + h] });

test("what is nearer the viewer is drawn later, whichever way the room is turned", () => {
    const boxes = [box(1, 1, 0, 1, 1, 1), box(2.1, 1, 0, 1, 1, 1), box(1, 2.1, 0, 1, 1, 1), box(2.1, 2.1, 0, 1, 1, 1)];
    for (let turn = 0.03; turn < 4; turn += 0.2) {
        const eye = eyeOf(cameraFor("d3", turn));
        const order = drawingOrder(boxes, eye);
        const depths = boxes.map(b => eye.near(b.lo[0], b.lo[1]));
        assert.deepEqual([...order].sort(), [0, 1, 2, 3]);
        assert.equal(order.at(-1), depths.indexOf(Math.max(...depths)), `turn ${turn}`);
        assert.equal(order[0], depths.indexOf(Math.min(...depths)), `turn ${turn}`);
    }
});

test("a long bench is drawn behind a pot in front of one end of it, though its middle is nearer", () => {
    const eye = eyeOf(cameraFor("d3", 0));
    const bench = box(0, 1, 0, 5, 0.4, 0.5);
    const pot = box(0.2, 1.5, 0, 0.2, 0.2, 0.4);
    const middle = b => eye.near((b.lo[0] + b.hi[0]) / 2, (b.lo[1] + b.hi[1]) / 2, (b.lo[2] + b.hi[2]) / 2);
    assert.ok(middle(bench) > middle(pot), "sorting by the middle would put the pot behind");
    assert.deepEqual(drawingOrder([pot, bench], eye), [1, 0]);
    assert.deepEqual(drawingOrder([bench, pot], eye), [0, 1]);
});

test("what is higher up is drawn over what it hangs above", () => {
    const [table, shelf] = [box(1, 1, 0, 1, 0.5, 0.7), box(1, 1, 1.2, 1, 0.5, 0.05)];
    for (const view of ["d3", "flat"])
        assert.deepEqual(drawingOrder([shelf, table], eyeOf(cameraFor(view, 0))), [1, 0]);
});

test("plants that reach into a shelf above don't change which furniture is in front", () => {
    const eye = eyeOf(cameraFor("d3", 0));
    const solid = box(1, 1, 0, 3, 0.5, 0.7);
    const bench = { lo: solid.lo, hi: [4, 1.5, 1.3], solid };
    const shelf = box(1, 1, 1.2, 0.5, 0.5, 0.05);
    assert.deepEqual(drawingOrder([shelf, bench], eye), [1, 0]);
});

test("boxes inside each other go by their middles, and in the same place they keep the order they had", () => {
    const eye = eyeOf(cameraFor("d3", 0));
    assert.deepEqual(drawingOrder([box(0.5, 0.5, 0, 1, 1, 1), box(0, 0, 0, 1, 1, 1)], eye), [1, 0]);
    assert.deepEqual(drawingOrder([box(0, 0, 0, 1, 1, 1), box(0, 0, 0, 1, 1, 1)], eye), [0, 1]);
});

test("what doesn't overlap keeps the order it had", () => {
    const eye = eyeOf(cameraFor("d3", 0));
    assert.deepEqual(drawingOrder([box(9, 0, 0, 0.2, 0.2, 0.2), box(0, 9, 0, 0.2, 0.2, 0.2), box(0, 0, 0, 0.2, 0.2, 0.2)], eye), [0, 1, 2]);
});

test("three boards each behind the next in a ring are still all drawn, the same way every time", () => {
    const eye = eyeOf(cameraFor("d3", 0));
    const ring = [box(0, 0, 1, 1, 3, 1), box(1, 0, 0, 1, 1, 2), box(0, 1, 0, 3, 1, 1)];
    for (const [behind, before] of [[0, 1], [1, 2], [2, 0]])
        assert.deepEqual(drawingOrder([ring[before], ring[behind]], eye), [1, 0]);
    const order = drawingOrder(ring, eye);
    assert.deepEqual([...order].sort(), [0, 1, 2]);
    assert.deepEqual(drawingOrder(ring, eye), order);
});

// --- Taps on their own ---

const rect = (x, y, w, h) => [[x, y], [x + w, y], [x + w, y + h], [x, y + h]];
const target = (spotId, plantId, shape, faint = false) => ({ spot: spotId, plant: plantId, shape, faint });

test("something small can be tapped 22 pixels from its middle, and not much further", () => {
    const targets = [target("a", null, rect(98, 98, 4, 4))];
    for (const [dx, dy] of [[21, 0], [-21, 0], [0, 21], [0, -21]])
        assert.deepEqual(tapped(targets, 100 + dx, 100 + dy), { spot: "a", plant: null });
    assert.equal(tapped(targets, 125, 100), null);
});

test("a thin shelf drawn at a slant is as easy to hit", () => {
    const targets = [target("a", null, [[0, 0], [200, 100], [200, 104], [0, 4]])];
    const across = [-100 / Math.hypot(200, 100), 200 / Math.hypot(200, 100)];
    for (const side of [-21, 21])
        assert.ok(tapped(targets, 100 + across[0] * side, 52 + across[1] * side));
    assert.equal(tapped(targets, 100 + across[0] * 30, 52 + across[1] * 30), null);
});

test("something big gets nothing extra", () => {
    const targets = [target("a", null, rect(0, 0, 100, 60))];
    assert.ok(tapped(targets, 99, 30));
    assert.equal(tapped(targets, 102, 30), null);
});

test("where two reach the same place, the nearest one is picked", () => {
    const targets = [target("a", null, rect(0, 0, 10, 10)), target("b", null, rect(30, 0, 10, 10))];
    assert.equal(tapped(targets, 18, 5).spot, "a");
    assert.equal(tapped(targets, 22, 5).spot, "b");
});

test("inside two, the one on top is picked, unless only that one is faint", () => {
    const [below, above] = [rect(0, 0, 100, 100), rect(20, 20, 100, 100)];
    assert.equal(tapped([target("a", null, below), target("b", null, above)], 50, 50).spot, "b");
    assert.equal(tapped([target("a", null, below), target("b", null, above, true)], 50, 50).spot, "a");
    assert.equal(tapped([target("a", null, below, true), target("b", null, above)], 50, 50).spot, "b");
    assert.equal(tapped([target("a", null, below), target("b", null, above, true)], 110, 110).spot, "b");
});

test("a finger picks the spot first, and a mouse the plant right away", () => {
    const targets = [target("a", null, rect(0, 0, 200, 100)), target("a", "p", rect(50, 20, 30, 40))];
    assert.deepEqual(tapped(targets, 60, 40, { touch: true }), { spot: "a", plant: null });
    assert.deepEqual(tapped(targets, 60, 40), { spot: "a", plant: "p" });
    assert.deepEqual(tapped(targets, 150, 40), { spot: "a", plant: null });
});

test("zoomed in, a tap picks a plant on the spot or another spot, and nothing else", () => {
    const targets = [
        target("b", null, rect(0, 0, 300, 300), true), target("b", "q", rect(250, 250, 30, 30), true),
        target("a", null, rect(50, 50, 100, 100)), target("a", "p", rect(60, 60, 20, 20)), target("a", "r", rect(100, 60, 20, 20))
    ];
    const zoomed = "a";
    assert.deepEqual(tapped(targets, 65, 65, { touch: true, zoomed }), { spot: "a", plant: "p" });
    assert.deepEqual(tapped(targets, 98, 65, { touch: true, zoomed }), { spot: "a", plant: "r" });
    assert.deepEqual(tapped(targets, 85, 85, { touch: true, zoomed }), { spot: "a", plant: "p" }, "near a plant, on its own shelf");
    assert.equal(tapped(targets, 130, 140, { touch: true, zoomed }), null, "the shelf itself");
    assert.deepEqual(tapped(targets, 260, 260, { zoomed }), { spot: "b", plant: null });
    assert.equal(tapped(targets, 400, 400, { zoomed }), null);
});

// --- The drawing ---

test("elements are made once and then only moved", () => {
    const p = page({ still: false });
    const map = attach(p.svg, home(), look(), p.dotnet);
    const items = p.svg.withClass("map-items")[0];
    assert.equal(items.childNodes.length, THINGS);
    const before = new Set(p.svg.all());
    const count = made;
    map.turn();
    for (let time = 0; time <= 700; time += 50)
        p.frame(time);
    for (const state of [look("flat"), look("wall"), look("d3", { spot: "shelf", zoomed: true })]) {
        map.show(state);
        p.settle();
    }
    map.update(home());
    assert.equal(made, count);
    assert.deepEqual(new Set(p.svg.all()), before);
});

test("a new scene keeps what it still has, adds what is new and removes the rest", () => {
    const p = page();
    const map = attach(p.svg, home(), look("flat"), p.dotnet);
    const kept = drawnAt(p.svg, "Plant t1");
    const gone = drawnAt(p.svg, "Plant f1").group;

    const next = home();
    next.spots = next.spots.filter(s => s.id !== "sofa" && s.id !== "sill");
    next.spots[0].x = 1;
    next.spots[0].plants[0].x = 1.3;
    next.spots.push(spot("new", { x: 4, y: 3, plants: [plant("n1", 4.2, 3.2, 0.7)] }));
    map.update(next);

    const after = p.svg.all();
    assert.ok(!after.includes(gone));
    assert.ok(!after.some(e => e.ownText === "Spot sofa"));
    assert.equal(p.svg.withClass("map-pane").length, 0);
    const moved = drawnAt(p.svg, "Plant t1");
    assert.equal(moved.group, kept.group);
    assert.ok(moved.x < kept.x);
    assert.ok(drawnAt(p.svg, "Plant n1"));

    // Back as it was, and nothing is left over
    map.update(home());
    assert.equal(p.svg.withClass("map-pot").length, POTS);
    assert.equal(p.svg.withClass("map-items")[0].childNodes.length, THINGS);
});

test("a plant moved to another spot keeps its element, also to and from no spot", () => {
    const p = page();
    const map = attach(p.svg, home(), look(), p.dotnet);
    const { group } = drawnAt(p.svg, "Plant t1");
    for (const to of ["rest", "hook", "shelf", "sofa", "table"]) {
        const next = home();
        const moving = next.spots[0].plants.shift();
        const place = next.spots.find(s => s.id === to);
        place.plants.push({ ...moving, x: place.x, y: place.y, z: place.levels[0] });
        map.update(next);
        assert.equal(drawnAt(p.svg, "Plant t1").group, group, to);
        assert.equal(p.svg.withClass("map-pot").length, POTS);
        assert.equal(p.svg.withClass("map-items")[0].childNodes.length, to === "rest" ? THINGS + 1 : THINGS);
    }
});

test("a spot that becomes something else is drawn as that, with the same plants", () => {
    const p = page();
    const map = attach(p.svg, home(), look(), p.dotnet);
    const { group } = drawnAt(p.svg, "Plant t1");
    for (const kind of ["standingShelf", "hanging", "windowsill", "raisedBed", "floor", "wallShelf", "table"]) {
        const next = home();
        Object.assign(next.spots[0], { kind, wall: "left", levels: kind === "standingShelf" ? [0.1, 0.7] : [0.7] });
        map.update(next);
        assert.equal(drawnAt(p.svg, "Plant t1").group, group, kind);
        assert.ok(p.svg.withClass(`map-kind-${kind}`).some(e => e.all().includes(group)), kind);
        assert.equal(p.svg.withClass("map-pane").length, kind === "windowsill" ? 2 : 1, kind);
    }
});

test("boards higher up a shelf are drawn after the plants under them", () => {
    const p = page();
    attach(p.svg, home(), look(), p.dotnet);
    const shelf = p.svg.withClass("map-kind-standingShelf")[0].all();
    const boards = shelf.filter(e => e.attributes.class?.startsWith("map-box"));
    const places = [boards[0], drawnAt(p.svg, "Plant s1").group, boards[1], boards[2], drawnAt(p.svg, "Plant s3").group].map(e => shelf.indexOf(e));
    assert.ok(!places.includes(-1));
    assert.deepEqual(places, [...places].sort((a, b) => a - b));
});

test("names are only ever text", () => {
    const p = page();
    const name = "<img src=x onerror=alert(1)>";
    const scene = home();
    scene.spots[0].name = name;
    scene.spots[0].plants[0].name = name;
    attach(p.svg, scene, look("d3", { spot: "table", plant: "t1", zoomed: true }), p.dotnet);
    const named = p.svg.all().filter(e => e.ownText === name);
    assert.ok(named.length >= 3);
    assert.ok(named.every(e => e.name === "title" || e.name === "text"));
    assert.ok(!p.svg.all().some(e => e.name === "img"));
});

test("the svg is measured in pixels on the screen, and follows when that changes", () => {
    const p = page();
    attach(p.svg, home(), look(), p.dotnet);
    assert.equal(p.svg.attributes.viewBox, "0 0 400 500");
    Object.assign(p.box, { width: 1100, height: 720 });
    p.observed.resized();
    p.settle();
    assert.equal(p.svg.attributes.viewBox, "0 0 1100 720");
});

test("with no size yet it waits for one", () => {
    const p = page({ width: 0, height: 0 });
    const map = attach(p.svg, home(), look(), p.dotnet);
    assert.deepEqual(map.show(look("flat", { spot: "sofa" })), { turn: 0 });
    assert.deepEqual(map.turn(), { turn: 1 });
    p.tap(5, 5);
    assert.equal(p.svg.attributes.viewBox, undefined);
    Object.assign(p.box, { width: 400, height: 500 });
    p.observed.resized();
    p.settle();
    assert.equal(p.svg.attributes.viewBox, "0 0 400 500");
    assert.ok(drawnAt(p.svg, "Plant t1"));
});

test("walls we would look through are left out", () => {
    const p = page();
    const map = attach(p.svg, home(), look(), p.dotnet);
    const shown = () => p.svg.withClass("map-wall").map((e, i) => isShown(e) ? i : -1).filter(i => i >= 0);
    assert.deepEqual(shown(), [0, 1]);
    map.turn();
    assert.deepEqual(shown(), [1, 2]);
    map.show(look("wall"));
    assert.deepEqual(shown(), [1]);
});

test("a spot on a wall we look through is faint, and facing a wall hides what isn't on it", () => {
    const p = page();
    const map = attach(p.svg, home(), look(), p.dotnet);
    const of = kind => p.svg.withClass(`map-kind-${kind}`)[0];
    about(+of("wallShelf").attributes.opacity, 0.45);
    assert.ok(of("wallShelf").attributes.class.includes("is-through"));
    assert.equal(of("table").attributes.opacity, "1");
    assert.equal(of("standingShelf").attributes.opacity, "1");
    map.turn();
    assert.equal(of("wallShelf").attributes.opacity, "1");

    map.show(look("wall", { spot: "shelf" }));
    assert.ok(isShown(of("standingShelf")));
    for (const kind of ["table", "wallShelf", "hanging", "elsewhere"])
        assert.ok(!isShown(of(kind)), kind);
});

test("glass stands in a wall we look through that something hangs on", () => {
    const p = page();
    const map = attach(p.svg, home(), look("d3"), p.dotnet);
    const glasses = () => p.svg.withClass("map-glass").filter(isShown);
    assert.equal(glasses().length, 1);
    for (const view of ["flat", "wall"]) {
        map.show(look(view));
        assert.equal(glasses().length, 0, view);
    }

    // A table on the front wall is out on the floor, with no glass behind it
    const bare = page();
    attach(bare.svg, { ...room, spots: [spot("bench", { kind: "table", wall: "front", x: 1, y: 3.6, w: 1, d: 0.3 })] }, look("d3"), bare.dotnet);
    assert.equal(bare.svg.withClass("map-glass").filter(isShown).length, 0);
});

// --- Moving about ---

test("it glides there, and keeps going the same way round past the last turn", () => {
    const p = page({ still: false });
    const map = attach(p.svg, home(), look("flat"), p.dotnet);
    const ends = [];
    for (let i = 0; i < 5; i++) {
        assert.deepEqual(map.turn(), { turn: (i + 1) % 4 });
        assert.ok(p.isMoving());
        const start = drawnAt(p.svg, "Plant t1");
        p.frame(0);
        p.frame(325);
        const half = drawnAt(p.svg, "Plant t1");
        p.frame(650);
        assert.ok(!p.isMoving());
        const end = drawnAt(p.svg, "Plant t1");
        ends.push(end);
        // Round the middle of the drawing, always the same way
        for (const [a, b] of [[start, half], [half, end]])
            assert.ok((a.x - 200) * (b.y - 250) - (a.y - 250) * (b.x - 200) > 0, `turn ${i}`);
    }
    about(ends[0].x, ends[4].x);
    about(ends[0].y, ends[4].y);
});

test("a new gesture on the way starts from where it is", () => {
    const p = page({ still: false });
    const map = attach(p.svg, home(), look(), p.dotnet);
    map.turn();
    p.frame(0);
    p.frame(300);
    const before = drawnAt(p.svg, "Plant t1");
    map.show(look("flat"));
    p.frame(310);
    const after = drawnAt(p.svg, "Plant t1");
    about(after.x, before.x);
    about(after.y, before.y);
});

test("being told the same again on the way doesn't start the glide over", () => {
    const p = page({ still: false });
    const map = attach(p.svg, home(), look(), p.dotnet);
    map.show(look("flat"));
    p.frame(0);
    p.frame(400);
    map.show(look("flat"));
    map.update(home());
    p.frame(650);
    assert.ok(!p.isMoving());
});

test("with less motion it jumps", () => {
    const p = page({ still: true });
    const map = attach(p.svg, home(), look(), p.dotnet);
    const before = drawnAt(p.svg, "Plant t1");
    map.turn();
    assert.ok(!p.isMoving());
    assert.notEqual(drawnAt(p.svg, "Plant t1").x, before.x);

    // And from the device itself, where the app's own switch isn't there to ask
    delete globalThis.stiklingTheme;
    globalThis.matchMedia = () => ({ matches: true });
    map.show(look("flat"));
    assert.ok(!p.isMoving());
    globalThis.matchMedia = () => ({ matches: false });
    map.show(look("d3"));
    assert.ok(p.isMoving());
    delete globalThis.matchMedia;
});

test("picking a spot on a wall that isn't seen turns the room to it", () => {
    const p = page();
    const map = attach(p.svg, home(), look(), p.dotnet);
    assert.deepEqual(map.show(look("d3", { spot: "shelf" })), { turn: 0 });
    assert.deepEqual(map.show(look("d3", { spot: "sofa" })), { turn: 1 });
    assert.deepEqual(map.show(look("wall", { spot: "sofa" })), { turn: 2 });
    assert.deepEqual(map.show(look("wall", { spot: "shelf" })), { turn: 0 });
    assert.deepEqual(map.show(look("flat", { spot: "sofa" })), { turn: 0 });
    assert.deepEqual(map.show(look("d3", { spot: "table" })), { turn: 0 });

    const opened = look("wall", { spot: "sofa" });
    assert.deepEqual(attach(page().svg, home(), opened, null).show(opened), { turn: 2 });
});

test("a turn the person made is left alone until there is something else to look at", () => {
    const p = page();
    const map = attach(p.svg, home(), look("d3", { spot: "shelf" }), p.dotnet);
    map.turn();
    assert.deepEqual(map.turn(), { turn: 2 });
    assert.deepEqual(map.show(look("d3", { spot: "shelf" })), { turn: 2 });
    assert.deepEqual(map.show(look("d3", { spot: "shelf", plant: "s1" })), { turn: 2 });
    assert.deepEqual(map.update(home()), { turn: 2 });
    // A shelf that fills the drawing comes all the way round, so there is a view into it
    assert.deepEqual(map.show(look("d3", { spot: "shelf", plant: "s1", zoomed: true })), { turn: 0 });
    assert.deepEqual(map.turn(), { turn: 1 });
    assert.deepEqual(map.show(look("d3", { spot: "shelf", plant: "s1" })), { turn: 1 });
});

test("turning shows the whole room again", () => {
    const p = page();
    const map = attach(p.svg, home(), look("flat"), p.dotnet);
    const apart = () => {
        const [a, b] = [drawnAt(p.svg, "Plant t1"), drawnAt(p.svg, "Plant t2")];
        return Math.hypot(a.x - b.x, a.y - b.y);
    };
    const whole = apart();
    map.show(look("flat", { spot: "table", zoomed: true }));
    assert.ok(apart() > whole * 1.5);
    for (let i = 0; i < 4; i++)
        map.turn();
    about(apart(), whole, 0.2);
});

test("a spot moved to another wall while arranging is followed, and so is the wall being chosen", () => {
    const p = page();
    const map = attach(p.svg, home(), look("wall", { spot: "shelf" }), p.dotnet);
    const chosen = () => p.svg.withClass("map-chosen-line").filter(isShown).length;
    assert.equal(chosen(), 0);

    const next = home();
    next.spots.find(s => s.id === "shelf").wall = "right";
    assert.deepEqual(map.update(next), { turn: 3 });
    assert.deepEqual(map.show(look("wall", { spot: "shelf", wall: "right" })), { turn: 3 });
    assert.equal(chosen(), 1);
    assert.deepEqual(map.show(look("wall", { spot: "shelf", wall: "front" })), { turn: 2 });
    assert.deepEqual(map.show(look("d3", { spot: "shelf", wall: "left" })), { turn: 1 });
    assert.ok(isShown(p.svg.withClass("map-chosen-wall")[0]));
    map.show(look("flat", { spot: "shelf", wall: "left" }));
    assert.equal(chosen(), 1);
    assert.deepEqual(map.show(look("wall", { spot: "shelf", wall: null })), { turn: 3 });
    assert.equal(chosen(), 0);
    map.show(look("wall", { spot: "shelf", wall: "ceiling" }));
    assert.equal(chosen(), 0);
});

test("the middle of the room points out no wall and turns the room to how the map opens", () => {
    for (const [wall, turn] of [["front", 2], ["left", 1], ["right", 3]]) {
        const p = page();
        const map = attach(p.svg, home(), look("wall", { wall }), p.dotnet);
        assert.deepEqual(map.show(look("wall", { wall })), { turn }, wall);
        assert.equal(p.svg.withClass("map-chosen-line").filter(isShown).length, 1, wall);

        assert.deepEqual(map.show(look("d3", { wall: "middle" })), { turn: 0 }, wall);
        for (const name of ["map-chosen-wall", "map-chosen-line"])
            assert.equal(p.svg.withClass(name)[0].attributes.display, "none", `${wall} ${name}`);
    }

    // The map's own page points out no wall at all, so a turn the person made is left alone
    const p = page();
    const map = attach(p.svg, home(), look("d3", { spot: "shelf" }), p.dotnet);
    map.turn();
    map.turn();
    assert.deepEqual(map.turn(), { turn: 3 });
    assert.deepEqual(map.show(look("d3", { spot: "table" })), { turn: 3 });
});

// --- Names and counts ---

test("the picked spot has its name on it, and zoomed in the picked plant too", () => {
    const p = page();
    const map = attach(p.svg, home(), look(), p.dotnet);
    assert.deepEqual(labels(p.svg), []);
    map.show(look("d3", { spot: "table", plant: "t1" }));
    assert.deepEqual(labels(p.svg), ["Spot table"]);
    map.show(look("d3", { spot: "table", plant: "t1", zoomed: true }));
    assert.deepEqual(labels(p.svg), ["Spot table", "Plant t1"]);
    assert.equal(p.svg.withClass("map-pot").filter(e => e.attributes.class.includes("is-picked")).length, 1);
});

test("a name stays inside the drawing, however long it is", () => {
    const p = page({ width: 200, height: 200 });
    const scene = home();
    scene.spots.forEach(s => s.name = "A very long name for a spot that goes on and on and on");
    const map = attach(p.svg, scene, look(), p.dotnet);
    for (const view of VIEWS) {
        for (const { id } of scene.spots) {
            map.show(look(view, { spot: id }));
            for (const label of p.svg.withClass("map-label").filter(isShown)) {
                const { x, y, width, height } = label.withClass("map-pill")[0].attributes;
                assert.ok(+x >= 0 && +y >= 0 && +x + +width <= 200 && +y + +height <= 200, `${view} ${id}`);
            }
        }
    }
});

test("a spot with more plants than are drawn says how many", () => {
    const p = page();
    const map = attach(p.svg, home(), look(), p.dotnet);
    const badges = () => p.svg.withClass("map-badge").filter(isShown).map(e => e.withClass("map-text")[0].textContent);
    assert.deepEqual(badges(), ["+8"]);
    // From above, the two on the lowest board can't be seen either
    map.show(look("flat"));
    assert.deepEqual(badges(), ["+10"]);
    map.show(look("wall", { spot: "sofa" }));
    assert.deepEqual(badges(), []);
});

test("a plant that isn't drawn zooms in on its spot", () => {
    const p = page();
    const map = attach(p.svg, home(), look(), p.dotnet);
    const whole = drawnAt(p.svg, "Plant s1");
    map.show(look("d3", { spot: "shelf", plant: "number-thirteen", zoomed: true }));
    assert.notEqual(drawnAt(p.svg, "Plant s1").x, whole.x);
    assert.deepEqual(labels(p.svg), ["Spot shelf"]);
});

test("a plant a spot only counts marks the badge of the spot when it is picked", () => {
    const scene = home();
    scene.spots.find(s => s.id === "shelf").rest = [{ id: "r1", name: "Plant r1" }];
    const p = page();
    const map = attach(p.svg, scene, look(), p.dotnet);
    const badge = () => p.svg.withClass("map-badge")[0];
    const marked = () => badge().attributes.class.includes("is-picked");
    const pickedPots = () => p.svg.withClass("map-pot").filter(e => e.attributes.class.includes("is-picked")).length;

    assert.ok(!marked());

    map.show(look("d3", { spot: "shelf", plant: "r1", zoomed: true }));
    assert.ok(marked());
    assert.ok(labels(p.svg).includes("Plant r1"));
    assert.equal(pickedPots(), 0);

    // A plant that is drawn is marked itself, and the badge isn't
    map.show(look("d3", { spot: "shelf", plant: "s3", zoomed: true }));
    assert.ok(!marked());
    assert.equal(pickedPots(), 1);

    // From above, the plants on the lower boards are among those only counted
    map.show(look("flat", { spot: "shelf", plant: "s1", zoomed: true }));
    assert.ok(marked());
    assert.ok(labels(p.svg).includes("Plant s1"));
});

// --- Taps on the drawing ---

test("a touch picks the spot and a mouse the plant", () => {
    const p = page();
    attach(p.svg, home(), look(), p.dotnet);
    for (const name of ["Plant t1", "Plant e1"]) {
        p.tap(...on(p, name), "touch");
        p.tap(...on(p, name), "mouse");
    }
    assert.deepEqual(p.picks, [["table", null], ["table", "t1"], ["rest", null], ["rest", "e1"]]);
});

test("a click that doesn't say what was used goes by what went down", () => {
    const p = page();
    attach(p.svg, home(), look(), p.dotnet);
    for (const pointerType of [undefined, ""]) {
        p.tap(...on(p, "Plant t1"), "touch", { pointerType });
        p.tap(...on(p, "Plant t1"), "mouse", { pointerType });
    }
    assert.deepEqual(p.picks, [["table", null], ["table", "t1"], ["table", null], ["table", "t1"]]);
});

test("zoomed in, a touch picks the plant", () => {
    const p = page();
    attach(p.svg, home(), look("d3", { spot: "table", zoomed: true }), p.dotnet);
    p.tap(...on(p, "Plant t2"), "touch");
    assert.deepEqual(p.picks, [["table", "t2"]]);
});

test("a faint spot can be picked, and a hidden one can't", () => {
    const p = page();
    const map = attach(p.svg, home(), look(), p.dotnet);
    const at = on(p, "Plant f1");
    p.tap(...at);
    assert.deepEqual(p.picks, [["sofa", null]]);
    p.picks.length = 0;
    map.show(look("wall"));
    for (let x = 0; x < size.width; x += 20)
        for (let y = 0; y < size.height; y += 20)
            p.tap(x, y, "mouse");
    assert.ok(p.picks.length > 0);
    assert.ok(p.picks.every(([id]) => id === "shelf"), "only what is on the back wall");
});

test("a drag isn't a tap, and empty floor is nothing", () => {
    const p = page();
    attach(p.svg, { ...room, spots: [spot("table", { plants: [plant("t1", 2.3, 1.8, 0.7)] })] }, look(), p.dotnet);
    const [x, y] = on(p, "Plant t1");
    p.svg.fire("pointerdown", { clientX: x - 60, clientY: y, pointerType: "mouse" });
    p.svg.fire("click", { clientX: x + p.box.left, clientY: y + p.box.top, pointerType: "mouse" });
    p.tap(2, 2, "mouse");
    assert.deepEqual(p.picks, []);
});

test("a mouse over something that can be picked has a pointer", () => {
    const p = page();
    attach(p.svg, home(), look(), p.dotnet);
    const move = (x, y, pointerType) => p.svg.fire("pointermove", { clientX: x + p.box.left, clientY: y + p.box.top, pointerType });
    move(...on(p, "Plant t1"), "touch");
    assert.notEqual(p.svg.attributes["data-over"], "pick");
    move(...on(p, "Plant t1"), "mouse");
    assert.equal(p.svg.attributes["data-over"], "pick");
    move(1, 1, "mouse");
    assert.equal(p.svg.attributes["data-over"], "");
    move(...on(p, "Plant t1"), "mouse");
    p.svg.fire("pointerleave", {});
    assert.equal(p.svg.attributes["data-over"], "");
});

test("a page that has gone is no trouble", async () => {
    for (const invokeMethodAsync of [() => Promise.reject(new Error("gone")), () => { throw new Error("gone"); }]) {
        const p = page();
        attach(p.svg, home(), look(), { invokeMethodAsync });
        p.tap(...on(p, "Plant t1"));
    }
    await new Promise(resolve => setTimeout(resolve));
});

// --- The end of it, and odd things ---

test("dispose stops everything and empties the svg", () => {
    const p = page({ still: false });
    const map = attach(p.svg, home(), look(), p.dotnet);
    map.turn();
    assert.ok(p.isMoving());
    map.dispose();
    assert.ok(!p.isMoving());
    assert.ok(p.observed.stopped);
    assert.equal(p.svg.childNodes.length, 0);
    assert.ok(Object.values(p.svg.listeners).every(l => l.length === 0));
    map.dispose();
    for (const answer of [map.turn(), map.show(look("flat")), map.update(home())])
        assert.deepEqual(answer, { turn: 1 });
    assert.ok(!p.isMoving());
    assert.equal(p.svg.childNodes.length, 0);
});

test("a room with nothing in it is drawn", () => {
    for (const scene of [{ ...room, spots: [] }, { ...room, spots: null }, { ...room }, {}, null, undefined]) {
        const p = page();
        const map = attach(p.svg, scene, look("d3", { spot: "gone", plant: "gone", zoomed: true }), p.dotnet);
        for (const view of VIEWS)
            map.show(look(view, { spot: "gone", zoomed: true }));
        map.turn();
        p.tap(100, 100);
        assert.ok(p.svg.withClass("map-floor")[0].attributes.points);
        assert.deepEqual(p.picks, []);
    }
});

// The fake svg refuses any attribute with NaN in it
test("odd things in the scene never stop it", () => {
    const odd = {
        width: NaN, depth: -3, height: Infinity,
        spots: [
            null, "spot", 7, {}, { id: null }, { id: 1 }, { id: 1 },
            spot("a", { kind: "trapeze", wall: "ceiling", x: NaN, y: "2", w: 0, d: -1, z0: null, z1: -Infinity, levels: null, plants: null, plantScale: 0, more: -4, name: null }),
            spot("b", { kind: "standingShelf", wall: "left", levels: [], plants: [null, {}, plant("p", NaN, undefined, "x", { look: -3.7, name: undefined }), plant("p", 1, 1, 1)] }),
            spot("c", { kind: "hanging", wall: "front", levels: [NaN, 1] }),
            spot("d", { kind: "windowsill", wall: "right", z1: 99, x: 900 }),
            spot("e", { kind: "elsewhere", plants: [] }),
            spot("f", { kind: "elsewhere", more: 3, plants: [plant("q", 0, 0, 0)] }),
            spot("g", { kind: "raisedBed", w: 500, d: 500 }),
            spot("h", { kind: "floor" })
        ]
    };
    const p = page();
    const map = attach(p.svg, odd, { view: "upside down" }, null);
    for (const view of [...VIEWS, null]) {
        for (const id of [null, "a", "b", "c", "d", "e", "f", "g", "h", 1]) {
            map.show({ view, spot: id, plant: "p", zoomed: true });
            map.turn();
            p.tap(200, 200);
        }
    }
    map.show(null);
    map.update(home());
    map.update(odd);
});

// --- Cuttings, colours, marks and moving ---

// A bench with a glass, a box, a small pot and something this version doesn't know, next to a plant
const cuttings = () => {
    const scene = home();
    scene.spots.push(spot("bench", {
        x: 0.8, y: 0.6, w: 3, d: 0.5, z1: 0.5, levels: [0.5],
        plants: [
            plant("c0", 1.1, 0.85, 0.5),
            plant("c1", 1.7, 0.85, 0.5, { shape: "glass" }),
            plant("c2", 2.3, 0.85, 0.5, { shape: "box" }),
            plant("c3", 2.9, 0.85, 0.5, { shape: "pot" }),
            plant("c4", 3.5, 0.85, 0.5, { shape: "terrarium" })
        ]
    }));
    return scene;
};
const bench = scene => scene.spots.at(-1);

const potOf = (svg, name) => drawnAt(svg, name).group;
const classes = element => element.attributes.class.split(" ");

test("cuttings are drawn as a glass, a box and a small pot, and something unknown as the pot", () => {
    const p = page();
    const map = attach(p.svg, cuttings(), look("d3", { spot: "bench", zoomed: true }), p.dotnet);
    const shapeOf = name => classes(potOf(p.svg, name)).find(c => /^is-(plant|glass|box|pot)$/.test(c));
    assert.deepEqual(["Plant c0", "Plant c1", "Plant c2", "Plant c3", "Plant c4"].map(shapeOf),
        ["is-plant", "is-glass", "is-box", "is-pot", "is-pot"]);
    assert.ok(potOf(p.svg, "Plant c1").withClass("map-water").length > 0);
    assert.ok(potOf(p.svg, "Plant c2").withClass("map-lid").length > 0);
    assert.ok(potOf(p.svg, "Plant c3").withClass("map-nursery").length > 0);
    assert.equal(potOf(p.svg, "Plant c0").withClass("map-glassware").length, 0);
    // Each can be tapped, zoomed in and from above
    for (const view of ["d3", "flat"]) {
        map.show(look(view, { spot: "bench", zoomed: true }));
        for (const name of ["Plant c1", "Plant c2", "Plant c3"]) {
            p.tap(...on(p, name), "mouse");
            assert.deepEqual(p.picks.at(-1), ["bench", name.slice(6)]);
        }
    }
});

test("changing a tone, a mark or a tag changes the classes and text, not the elements", () => {
    const p = page();
    const scene = cuttings();
    const map = attach(p.svg, scene, look("d3", { spot: "bench", zoomed: true }), p.dotnet);
    const MARKS = ["bug", "check", "tick", "case"];
    const marked = (shift = 0) => {
        const next = cuttings();
        next.floorTone = "light-2";
        Object.assign(bench(next), { tone: shift ? "light-1" : "light-3", mark: "lamp", tag: "1,800 lux" });
        bench(next).plants = bench(next).plants.map((one, i) => ({
            ...one, tone: shift ? "pest-none" : `water-${i % 3 + 1}`, mark: MARKS[(i + shift) % 4], tag: `${i + shift * 9}d`
        }));
        return next;
    };
    // Made the first time they are needed, and then kept
    map.update(marked(1));
    map.update(marked());
    const before = new Set(p.svg.all());
    const count = made;
    map.update(marked(1));
    map.update(marked());
    map.update(cuttings());
    map.update(marked());
    assert.equal(made, count);
    assert.deepEqual(new Set(p.svg.all()), before);

    assert.ok(classes(potOf(p.svg, "Plant c0")).includes("tone-water-1"));
    assert.ok(classes(p.svg.withClass("map-floor")[0]).includes("tone-light-2"));
    assert.ok(p.svg.withClass("map-spot").some(e => classes(e).includes("tone-light-3")));
    const tags = p.svg.withClass("map-tag").filter(isShown).map(e => e.withClass("map-text")[0].textContent);
    assert.deepEqual(tags.sort(), ["0d", "1d", "2d", "3d", "4d"]);
    assert.ok(labels(p.svg).includes("Spot bench · 1,800 lux"));
    assert.equal(p.svg.withClass("map-lamp").filter(isShown).length, 1);
    assert.deepEqual(p.svg.withClass("map-sign").filter(isShown).map(e => classes(e)[1]).sort(), ["is-bug", "is-bug", "is-tick"]);
    assert.equal(p.svg.withClass("map-mark-ring").filter(isShown).length, 3);
});

test("tags only show on the spot that fills the drawing, unless there is more contrast", () => {
    const p = page();
    const scene = cuttings();
    bench(scene).plants[0].tag = "9d";
    scene.spots[1].plants[0].tag = "3d";
    scene.spots[1].tag = "1,800 lux";
    const map = attach(p.svg, scene, look(), p.dotnet);
    const tags = () => p.svg.withClass("map-tag").filter(isShown).map(e => e.withClass("map-text")[0].textContent).sort();
    assert.deepEqual(tags(), []);
    map.show(look("d3", { spot: "shelf", zoomed: true }));
    assert.deepEqual(tags(), ["3d"]);
    doc.documentElement = { getAttribute: name => name === "data-contrast" ? "more" : null };
    try {
        map.show(look());
        assert.deepEqual(tags(), ["1,800 lux", "3d", "9d"]);
    } finally {
        delete doc.documentElement;
    }
});

test("a tag with < in it stays text", () => {
    const p = page();
    const scene = cuttings();
    const tag = "<b>9d</b>";
    bench(scene).plants[0].tag = tag;
    bench(scene).tag = tag;
    attach(p.svg, scene, look("d3", { spot: "bench", zoomed: true }), p.dotnet);
    const shown = p.svg.all().filter(e => e.ownText.includes(tag));
    assert.ok(shown.length >= 2);
    assert.ok(shown.every(e => e.name === "text"));
});

test("while moving, a tap on a spot or on a plant on it gives the spot, and nothing else counts", () => {
    const p = page();
    const scene = home();
    for (const one of scene.spots)
        Object.assign(one, { target: one.id !== "table" && one.kind !== "elsewhere", here: one.id === "table" });
    const map = attach(p.svg, scene, look("d3", { spot: "table", plant: "t1", moving: true }), p.dotnet);
    p.tap(...on(p, "Plant s3"), "mouse");
    p.tap(...on(p, "Plant s3"), "touch");
    p.tap(...on(p, "Plant h1"), "mouse");
    // Where it stands now, a plant on no spot, and the empty floor
    p.tap(...on(p, "Plant t2"), "mouse");
    p.tap(...on(p, "Plant e1"), "mouse");
    p.tap(5, 5, "mouse");
    assert.deepEqual(p.picks, [["shelf", null], ["shelf", null], ["hook", null]]);
    assert.ok(p.svg.withClass("is-target").length >= 3);
    assert.equal(p.svg.withClass("is-here").length, 1);

    // Out of it, the plant again
    map.show(look("d3"));
    p.tap(...on(p, "Plant s3"), "mouse");
    assert.deepEqual(p.picks.at(-1), ["shelf", "s3"]);
    assert.equal(p.svg.withClass("is-target").length, 0);
});
