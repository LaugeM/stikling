import test from "node:test";
import assert from "node:assert/strict";

import { cameraFor, eyeOf } from "../../src/Stikling.Web/wwwroot/js/homemap.js";
import { attach, roomOrder, styleOf, tidyHome } from "../../src/Stikling.Web/wwwroot/js/homeview.js";

const size = { width: 400, height: 500 };

const plant = (id, more) => ({ id, x: 1, y: 1, z: 0.7, look: 3, shape: "plant", ...more });
const spot = (id, more) => ({ id, kind: "table", x: 1, y: 1, w: 1, d: 0.6, z0: 0, z1: 0.7, plantScale: 1, more: 0, plants: [], ...more });
const room = (id, x, y, more) => ({ id, name: id.toUpperCase(), outdoors: false, x, y, w: 4, d: 4, spots: [], ...more });

// Two rows of two rooms, with a metre between them. Rooms a and b are the back row.
const four = () => [room("a", 0, 0), room("b", 5, 0), room("c", 0, 5), room("d", 5, 5)];
const home = (rooms = four()) => ({ width: 10, depth: 10, rooms });

// A house with a table and a few plants in the first room
const furnished = () => home([
    room("a", 0, 0, {
        spots: [
            spot("table", { x: 1, y: 1, plants: [plant("p1", { x: 1.3, y: 1.3 }), plant("p2", { x: 1.7, y: 1.3 })] }),
            spot("shelf", { kind: "standingShelf", x: 2.6, y: 0.1, w: 1, d: 0.4, z1: 1.4, plants: [plant("p3", { x: 2.9, y: 0.3, z: 1.4 })] })
        ]
    }),
    room("b", 5, 0)
]);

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
function page({ width = size.width, height = size.height } = {}) {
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
    const picks = [];
    const dotnet = { invokeMethodAsync: async (method, ...args) => { assert.equal(method, "OnPicked"); picks.push(args); } };
    return {
        svg, box, picks, dotnet, observed,
        tap(x, y, pointerType = "touch", more) {
            const at = { clientX: x + box.left, clientY: y + box.top };
            svg.fire("pointerdown", { ...at, pointerType });
            svg.fire("click", { ...at, pointerType, ...more });
        }
    };
}

const state = more => ({ view: "d3", room: null, spot: null, plant: null, ...more });
const open = (scene = home(), more) => {
    const p = page();
    const drawing = attach(p.svg, scene, state(more), p.dotnet);
    return { ...p, drawing };
};

// The room groups, in the order they are drawn, as the names of the rooms
const drawnRooms = svg => svg.withClass("home-room").map(g => g.childNodes[0].textContent);
const roomGroup = (svg, name) => svg.withClass("home-room").find(g => g.childNodes[0].textContent === name);
const nameOf = (svg, text) => svg.withClass("home-name").find(e => e.textContent === text);
const pointsOf = element => element.attributes.points.split(" ").map(p => p.split(",").map(Number));
const middle = points => [points.reduce((s, p) => s + p[0], 0) / points.length, points.reduce((s, p) => s + p[1], 0) / points.length];
const floorOf = (svg, name) => middle(pointsOf(roomGroup(svg, name).childNodes.find(e => e.attributes.class === "home-floor")));
const eyeAt = (view, turn) => eyeOf(cameraFor(view, turn));

// --- What the page sends ---

test("odd numbers and repeated ids are replaced or dropped, and the plants past six are counted", () => {
    const tidy = tidyHome({
        rooms: [
            { id: "a", spots: [{ id: "s", more: 2, plants: Array.from({ length: 8 }, (_, i) => ({ id: `p${i}` })) }, { id: "s" }] },
            { id: "a" },
            { id: "b", w: "wide", x: NaN, spots: [{ id: "t", kind: "nonsense", w: 99 }] }
        ]
    });
    assert.deepEqual(tidy.rooms.map(r => r.id), ["a", "b"]);
    assert.equal(tidy.rooms[0].spots.length, 1);
    assert.equal(tidy.rooms[0].spots[0].plants.length, 6);
    assert.equal(tidy.rooms[0].spots[0].more, 4);
    assert.equal(tidy.rooms[1].w, 4);
    assert.equal(tidy.rooms[1].x, 0);
    assert.equal(tidy.rooms[1].spots[0].kind, "table");
    assert.ok(tidy.rooms[1].spots[0].w <= tidy.rooms[1].w);
});

// --- The order the rooms are drawn in ---

const ORDERS = [[0, 1, 2, 3], [2, 3, 0, 1], [3, 2, 1, 0], [1, 0, 3, 2]];

test("rooms are put in rows, and each row in order, for an eye at each of the four turns", () => {
    const rooms = four();
    ORDERS.forEach((expected, turn) => assert.deepEqual(roomOrder(rooms, eyeAt("d3", turn)), expected, `turn ${turn}`));
});

test("rooms of different depths that overlap from back to front are one row", () => {
    const rooms = [room("a", 0, 0, { d: 3 }), room("b", 5, 2, { d: 3 }), room("c", 0, 6)];
    assert.deepEqual(roomOrder(rooms, eyeAt("d3", 0)), [0, 1, 2]);
    assert.deepEqual(roomOrder(rooms, eyeAt("d3", 2)), [2, 1, 0]);
});

test("no rooms and one room need no order", () => {
    assert.deepEqual(roomOrder([], eyeAt("d3", 0)), []);
    assert.deepEqual(roomOrder([room("a", 0, 0)], eyeAt("d3", 3)), [0]);
});

test("the rooms are drawn farthest first for all four turns", () => {
    const { svg, drawing } = open();
    const names = ["A", "B", "C", "D"];
    assert.deepEqual(drawnRooms(svg), ORDERS[0].map(i => names[i]));
    for (let turn = 1; turn < 4; turn++) {
        drawing.turn();
        assert.deepEqual(drawnRooms(svg), ORDERS[turn].map(i => names[i]), `turn ${turn}`);
    }
    drawing.turn();
    assert.deepEqual(drawnRooms(svg), ORDERS[0].map(i => names[i]), "round again");
});

test("each room's name is drawn after the name of the room behind it", () => {
    const { svg } = open();
    const names = svg.withClass("home-over")[0].childNodes.map(e => e.textContent);
    assert.deepEqual(names, ["A", "B", "C", "D"]);
});

// --- Taps ---

test("a tap on a room's floor gives that room", () => {
    const { svg, tap, picks } = open();
    for (const name of ["A", "B", "C", "D"]) {
        tap(...floorOf(svg, name));
        assert.equal(picks.at(-1)[0], name.toLowerCase());
    }
    assert.equal(picks.length, 4);
});

test("a tap on a spot's box or on a plant gives the room it is in", () => {
    const { svg, tap, picks } = open(furnished());
    const group = roomGroup(svg, "A");
    const top = group.withClass("map-top")[0];
    tap(...middle(pointsOf(top)));
    const use = group.all().find(e => e.name === "use");
    const [, x, y] = /translate\((\S+) (\S+)\)/.exec(use.attributes.transform);
    tap(+x, +y);
    assert.deepEqual(picks, [["a"], ["a"]]);
});

test("a tap on empty space far outside gives nothing", () => {
    const { tap, picks } = open();
    tap(-600, -600);
    tap(2000, 40);
    tap(200, 2000, "mouse");
    assert.deepEqual(picks, []);
});

test("a drag that ends on a room is not a tap", () => {
    const { svg, box, picks } = open();
    const [x, y] = floorOf(svg, "A");
    svg.fire("pointerdown", { clientX: x + box.left + 60, clientY: y + box.top });
    svg.fire("click", { clientX: x + box.left, clientY: y + box.top });
    assert.deepEqual(picks, []);
});

// --- Names ---

test("a room name with markup stays text", () => {
    const { svg, drawing } = open(home([room("a", 0, 0, { name: "<b>Hall</b>" })]));
    assert.ok(nameOf(svg, "<b>Hall</b>"));
    assert.equal(roomGroup(svg, "<b>Hall</b>").childNodes[0].name, "title");
    drawing.update(home([room("a", 0, 0, { name: "<img src=x onerror=alert(1)>" })]));
    assert.ok(nameOf(svg, "<img src=x onerror=alert(1)>"));
});

test("a very long name is cut and ends with an ellipsis", () => {
    const long = "The room at the far end of the garden ".repeat(8).trim();
    const { svg } = open(home([room("a", 0, 0, { name: long })]));
    const name = svg.withClass("home-name")[0];
    assert.ok(name.textContent.endsWith("…"), name.textContent);
    assert.ok(name.textContent.length < long.length);
    assert.ok(name.textContent.length > 1);
    assert.equal(roomGroup(svg, long).childNodes[0].textContent, long, "the whole name stays as the title");
});

test("a short name is left whole", () => {
    const { svg } = open(home([room("a", 0, 0, { name: "Hall" })]));
    assert.equal(svg.withClass("home-name")[0].textContent, "Hall");
});

// --- Many rooms and plants ---

test("ten rooms with 600 plants make at most 1,500 elements", () => {
    const rooms = Array.from({ length: 10 }, (_, r) => room(`r${r}`, (r % 5) * 5, Math.floor(r / 5) * 5, {
        spots: Array.from({ length: 6 }, (_, s) => spot(`r${r}s${s}`, {
            x: 0.2 + s * 0.6, y: 1,
            plants: Array.from({ length: 10 }, (_, p) => plant(`r${r}s${s}p${p}`, { x: 0.3 + s * 0.6, y: 1.2 }))
        }))
    }));
    assert.equal(rooms.flatMap(r => r.spots).flatMap(s => s.plants).length, 600);
    const { svg } = open(home(rooms));
    assert.ok(svg.all().length <= 1500, `${svg.all().length} elements`);
    assert.equal(svg.all().filter(e => e.name === "use").length, 360, "six plants a spot are drawn");
    assert.equal(svg.withClass("home-count").length, 60);
    assert.equal(svg.withClass("home-count")[0].textContent, "+4");
});

// --- Changing what is drawn ---

test("a room that is removed takes its group and its name with it", () => {
    const { svg, drawing } = open();
    drawing.update(home(four().filter(r => r.id !== "b")));
    assert.deepEqual(drawnRooms(svg).sort(), ["A", "C", "D"]);
    assert.equal(nameOf(svg, "B"), undefined);
    assert.equal(svg.withClass("home-name").length, 3);
});

test("a room that is added gets a group and a name", () => {
    const { svg, drawing } = open(home([room("a", 0, 0)]));
    drawing.update(home([room("a", 0, 0), room("e", 5, 0, { name: "Shed" })]));
    assert.deepEqual(drawnRooms(svg).sort(), ["A", "Shed"]);
    assert.ok(nameOf(svg, "Shed"));
});

test("an update with the same home makes no new elements", () => {
    const { svg, drawing } = open(furnished());
    const before = svg.all();
    drawing.update(furnished());
    const after = svg.all();
    assert.equal(after.length, before.length);
    assert.ok(after.every((e, i) => e === before[i]));
});

test("a spot and a plant that are removed leave the drawing", () => {
    const { svg, drawing } = open(furnished());
    assert.equal(svg.all().filter(e => e.name === "use").length, 3);
    const next = furnished();
    next.rooms[0].spots.pop();
    next.rooms[0].spots[0].plants.pop();
    drawing.update(next);
    assert.equal(svg.all().filter(e => e.name === "use").length, 1);
    assert.equal(svg.withClass("home-spot").length, 1);
});

test("show changes classes, not the number of elements", () => {
    const { svg, drawing } = open(furnished());
    const before = svg.all().length;
    drawing.show(state({ room: "a", spot: "table" }));
    assert.equal(svg.all().length, before);
    drawing.show(state({ view: "flat", room: "b" }));
    assert.equal(svg.all().length, before);
    drawing.show(state());
    assert.equal(svg.all().length, before);
});

test("dispose leaves the svg empty and every listener removed", () => {
    const { svg, drawing, observed } = open(furnished());
    assert.ok(Object.values(svg.listeners).some(l => l.length > 0));
    drawing.dispose();
    assert.equal(svg.childNodes.length, 0);
    assert.ok(Object.values(svg.listeners).every(l => l.length === 0));
    assert.ok(observed.stopped);
    drawing.update(furnished());
    drawing.show(state({ room: "a" }));
    drawing.turn();
    drawing.dispose();
    assert.equal(svg.childNodes.length, 0);
});

// --- Pointing things out ---

test("the room that is shown gets is-here on its group and its name", () => {
    const { svg, drawing } = open(furnished());
    assert.equal(svg.withClass("is-here").length, 0);
    drawing.show(state({ room: "b" }));
    assert.ok(roomGroup(svg, "B").attributes.class.split(" ").includes("is-here"));
    assert.ok(nameOf(svg, "B").attributes.class.split(" ").includes("is-here"));
    assert.ok(!roomGroup(svg, "A").attributes.class.split(" ").includes("is-here"));
    assert.ok(!nameOf(svg, "A").attributes.class.split(" ").includes("is-here"));
});

test("the spot that is shown gets is-here on its group", () => {
    const { svg, drawing } = open(furnished());
    drawing.show(state({ spot: "shelf" }));
    const here = svg.withClass("home-spot").filter(g => g.attributes.class.split(" ").includes("is-here"));
    assert.equal(here.length, 1);
    assert.ok(here[0].attributes.class.includes("map-kind-standingShelf"));
});

test("the plant that is shown is picked and has a ring in front of it", () => {
    const { svg, drawing } = open(furnished());
    assert.equal(svg.withClass("home-ring").length, 0);
    drawing.show(state({ plant: "p2" }));
    const picked = svg.withClass("is-picked");
    assert.equal(picked.length, 1);
    assert.equal(picked[0].name, "use");
    const rings = svg.withClass("home-ring");
    assert.equal(rings.length, 1);
    assert.equal(rings[0].name, "circle");
    const { childNodes } = picked[0].parentNode;
    assert.equal(childNodes.indexOf(rings[0]), childNodes.indexOf(picked[0]) - 1);
    drawing.show(state({ plant: "nobody" }));
    assert.equal(svg.withClass("is-picked").length, 0);
    assert.equal(svg.withClass("home-ring").length, 0);
});

test("the picked plant is drawn larger than the others", () => {
    const { svg, drawing } = open(furnished());
    const scaleOf = use => +/scale\((\S+) /.exec(use.attributes.transform)[1];
    const [one, two] = svg.all().filter(e => e.name === "use");
    drawing.show(state({ plant: "p1" }));
    assert.ok(Math.abs(scaleOf(one)) > Math.abs(scaleOf(two)));
});

// --- Outdoors ---

test("an outdoor room has no edges and has boards, and an indoor room has edges", () => {
    const { svg } = open(home([room("a", 0, 0, { name: "Deck", outdoors: true }), room("b", 5, 0, { name: "Lounge" })]));
    const deck = roomGroup(svg, "Deck");
    const inside = roomGroup(svg, "Lounge");
    const edges = group => group.withClass("home-edge");
    assert.equal(edges(deck).length, 4);
    assert.ok(edges(deck).every(e => e.attributes.display === "none"));
    const boards = deck.withClass("home-boards")[0];
    assert.equal(boards.name, "path");
    assert.equal(boards.attributes.display, "inline");
    assert.match(boards.attributes.d, /^M/);
    assert.ok(deck.attributes.class.split(" ").includes("is-outdoors"));
    assert.equal(edges(inside).length, 4);
    assert.ok(edges(inside).every(e => e.attributes.display === "inline"));
    assert.equal(inside.withClass("home-boards")[0].attributes.display, "none");
});

test("boards run the long way of a deck whichever way it lies", () => {
    for (const [w, d] of [[5, 2], [2, 5]]) {
        const { svg } = open(home([room("a", 0, 0, { name: "Deck", outdoors: true, w, d })]));
        const boards = roomGroup(svg, "Deck").withClass("home-boards")[0];
        assert.ok((boards.attributes.d.match(/M/g) ?? []).length >= 5, `${w} x ${d}`);
    }
});

// --- Odd input ---

test("odd input never throws", () => {
    const odd = [
        null,
        undefined,
        {},
        { rooms: "none" },
        { rooms: [null, 4, "x", { id: "a" }, { id: null }, { name: "no id" }] },
        { rooms: [{ id: "a", w: NaN, d: Infinity, x: "left", y: -5, spots: [{ id: "s" }] }] },
        { rooms: [{ id: "a", spots: [{ id: "s", plants: "many" }, { id: "t", plants: null }, { id: "u", w: -1, d: 1e9, kind: 7 }] }] },
        { rooms: [{ id: "a", spots: [{ id: "s", plants: [plant("p"), plant("p"), plant("p", { x: "far", z: NaN, look: -7.5, shape: "cube" })] }] }] }
    ];
    for (const scene of odd)
        for (const looking of [null, undefined, {}, state({ view: "sideways", room: 5, spot: {}, plant: "p" })]) {
            const p = page();
            const drawing = attach(p.svg, scene, looking, p.dotnet);
            drawing.show(looking);
            drawing.turn();
            drawing.update(scene);
            p.tap(100, 100);
            drawing.dispose();
            assert.equal(p.svg.childNodes.length, 0);
        }
});

test("a plant given more than once is drawn once", () => {
    const scene = home([room("a", 0, 0, {
        spots: [
            spot("s", { plants: [plant("p"), plant("p"), plant("q")] }),
            spot("t", { plants: [plant("p")] }),
            spot("s", { plants: [plant("z")] })
        ]
    })]);
    const { svg } = open(scene);
    assert.equal(svg.all().filter(e => e.name === "use").length, 2);
    assert.equal(svg.withClass("home-spot").length, 2);
});

test("an svg with no size draws nothing and does not throw", () => {
    const p = page({ width: 0, height: 0 });
    const drawing = attach(p.svg, home(), state(), p.dotnet);
    drawing.show(state({ room: "a" }));
    p.tap(10, 10);
    assert.deepEqual(p.picks, []);
    drawing.dispose();
});

test("the parts of a plant carry their colours in their own style, since CSS doesn't reach into a copy", () => {
    const p = page();
    attach(p.svg, home(), state(), p.dotnet);
    const [defs] = p.svg.childNodes;
    const leaves = defs.withClass("map-leaf");
    assert.ok(leaves.length > 0);
    for (const leaf of leaves)
        assert.match(leaf.attributes.style, /var\(--map-green\)/);
    assert.match(styleOf("map-leaf map-leaf-3"), /stroke: var\(--map-leaf-edge\).*color-mix\(in srgb, var\(--map-green\) 88%, var\(--map-leaf-light\)\)/);
    assert.equal(styleOf("home-room"), "");
});

test("heights are drawn low, so a shelf high on a wall stays over its own room", () => {
    const [room] = tidyHome({ rooms: [{ id: "r", x: 0, y: 0, w: 4, d: 3, spots: [
        { id: "s", kind: "wallShelf", x: 1, y: 0, w: 1, d: 0.25, z0: 1.45, z1: 1.5, plants: [{ id: "p", x: 1.5, y: 0.1, z: 1.5 }] }
    ] }] }).rooms;
    const [shelf] = room.spots;
    assert.ok(shelf.z1 < 0.6, `${shelf.z1} is too high`);
    assert.ok(shelf.z0 <= shelf.z1);
    assert.equal(shelf.plants[0].z, shelf.z1);
});
