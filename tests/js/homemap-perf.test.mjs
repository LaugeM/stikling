import test from "node:test";
import assert from "node:assert/strict";

import { cameraFor, drawingOrder, eyeOf, tapped } from "../../src/Stikling.Web/wwwroot/js/homemap.js";

function mulberry32(seed) {
    return () => {
        let t = (seed += 0x6d2b79f5);
        t = Math.imul(t ^ (t >>> 15), t | 1);
        t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
}

// Reference O(N^2) implementation matching the original mathematical specification
function referenceDrawingOrder(boxes, eye) {
    const { towards } = eye;
    const middle = box => towards.reduce((sum, v, i) => sum + v * (box.lo[i] + box.hi[i]) / 2, 0);
    const compare = (a, b) => {
        let behind = false, before = false;
        for (let i = 0; i < 3; i++) {
            if (Math.abs(towards[i]) < 1e-6) continue;
            const under = a.hi[i] <= b.lo[i] + 0.005;
            if (!under && b.hi[i] > a.lo[i] + 0.005) continue;
            if (under === (towards[i] > 0)) behind = true;
            else before = true;
        }
        return behind && before ? 0 : behind ? -1 : before ? 1 : null;
    };
    const meet = (a, b, air = 0.12) => {
        const edges = [eye.flat(1, 0, 0), eye.flat(0, 1, 0), eye.flat(0, 0, 1)];
        return edges.every(([ex, ey]) => {
            const long = Math.hypot(ex, ey);
            if (long < 1e-6) return true;
            const across = edges.map(([x, y]) => (y * ex - x * ey) / long);
            const span = box => across.reduce(([low, high], k, i) => {
                const ends = [k * box.lo[i], k * box.hi[i]];
                return [low + Math.min(...ends), high + Math.max(...ends)];
            }, [0, 0]);
            const [one, two] = [span(a), span(b)];
            return one[0] < two[1] + air && two[0] < one[1] + air;
        });
    };

    const first = boxes.map(() => new Set());
    const orderOf = (a, b) => {
        const ord = compare(a, b) ?? compare(a.solid ?? a, b.solid ?? b);
        if (ord !== null) return ord;
        const gap = middle(a.solid ?? a) - middle(b.solid ?? b);
        return Math.abs(gap) < 0.005 ? -1 : gap;
    };
    for (let i = 0; i < boxes.length; i++) {
        for (let j = i + 1; j < boxes.length; j++) {
            if (!meet(boxes[i], boxes[j])) continue;
            const ord = orderOf(boxes[i], boxes[j]);
            if (ord < 0) first[j].add(i);
            else if (ord > 0) first[i].add(j);
        }
    }
    const left = boxes.map((_, i) => i);
    const order = [];
    while (left.length) {
        let next = left.findIndex(i => first[i].size === 0);
        if (next < 0)
            next = left.reduce((best, i, at) => middle(boxes[i]) < middle(boxes[left[best]]) ? at : best, 0);
        const [index] = left.splice(next, 1);
        order.push(index);
        left.forEach(i => first[i].delete(index));
    }
    return order;
}

function referenceTapped(targets, x, y, { touch = false, zoomed = null } = {}) {
    const clamp = v => Math.max(0, Math.min(1, v));
    const edgesOf = shape => shape.map((from, i) => [from, shape[(i + 1) % shape.length]]);
    const distance = shape => {
        let nearest = Infinity, sides = 0;
        for (const [[ax, ay], [bx, by]] of edgesOf(shape)) {
            const [dx, dy] = [bx - ax, by - ay];
            const along = clamp(((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy || 1));
            nearest = Math.min(nearest, Math.hypot(x - ax - dx * along, y - ay - dy * along));
            sides += Math.sign(dx * (y - ay) - dy * (x - ax));
        }
        return shape.length > 2 && Math.abs(sides) === shape.length ? 0 : nearest;
    };
    const reach = shape => {
        const ways = edgesOf(shape).map(([[ax, ay], [bx, by]]) => {
            const long = Math.hypot(bx - ax, by - ay);
            return long < 0.01 ? Infinity : Math.max(...shape.map(([px, py]) => Math.abs((bx - ax) * (py - ay) - (by - ay) * (px - ax)) / long));
        });
        const thinnest = Math.min(...ways);
        return Math.max(0, (44 - (Number.isFinite(thinnest) ? thinnest : 0)) / 2);
    };

    let best = null, plant = null, onZoomed = false;
    const closer = (target, far, other) => !other || far < other.far - 0.01
        || (far <= other.far + 0.01 && (!target.faint || other.target.faint));
    for (const target of targets) {
        const far = distance(target.shape);
        if (!(far <= reach(target.shape))) continue;
        if (zoomed === null || target.spot !== zoomed) {
            if (closer(target, far, best)) best = { target, far };
        } else if (target.plant === null) {
            onZoomed ||= far === 0;
        } else if (closer(target, far, plant)) {
            plant = { target, far };
        }
    }
    if (plant && (onZoomed || !best || plant.far <= best.far))
        return { spot: plant.target.spot, plant: plant.target.plant };
    if (onZoomed || !best) return null;
    return { spot: best.target.spot, plant: touch || zoomed !== null ? null : best.target.plant };
}

function randomBoxes(n, seed) {
    const rng = mulberry32(seed);
    return Array.from({ length: n }, () => {
        const x = rng() * 8, y = rng() * 6, z = rng() < 0.4 ? rng() * 1.5 : 0;
        const w = 0.2 + rng() * 1.3, d = 0.2 + rng() * 1.0, h = 0.15 + rng() * 1.0;
        const box = { lo: [x, y, z], hi: [x + w, y + d, z + h] };
        if (rng() < 0.35) box.solid = { lo: [x, y, z], hi: [x + w, y + d, z + h * 0.6] };
        return box;
    });
}

test("drawingOrder matches the reference algorithm on randomized rooms across every view", () => {
    const cameras = [
        cameraFor("d3", 0),
        cameraFor("d3", 0.37),
        cameraFor("d3", 2.65),
        cameraFor("flat", 0),
        cameraFor("wall", 1),
        cameraFor("wall", 3)
    ];

    for (const n of [0, 1, 2, 15, 80, 150]) {
        const boxes = randomBoxes(n, 700 + n);
        for (const cam of cameras) {
            const eye = eyeOf(cam);
            assert.deepEqual(drawingOrder(boxes, eye), referenceDrawingOrder(boxes, eye), `N=${n}`);
        }
    }
});

test("drawingOrder matches the reference algorithm when cycles are mixed with regular boxes", () => {
    const eye = eyeOf(cameraFor("d3", 0));
    const ring = [
        { lo: [0, 0, 1], hi: [1, 3, 2] },
        { lo: [1, 0, 0], hi: [2, 1, 2] },
        { lo: [0, 1, 0], hi: [3, 2, 1] }
    ];
    const boxes = [...randomBoxes(40, 99), ...ring, ...randomBoxes(40, 101)];
    assert.deepEqual(drawingOrder(boxes, eye), referenceDrawingOrder(boxes, eye));
});

test("tapped matches the reference algorithm across randomized large target sets and edge cases", () => {
    const rng = mulberry32(2026);
    const targets = [
        { spot: "empty", plant: null, shape: [], faint: false },
        { spot: "point", plant: "p-pt", shape: [[100, 100]], faint: false },
        { spot: "line", plant: null, shape: [[200, 200], [260, 200]], faint: false }
    ];
    for (let i = 0; i < 200; i++) {
        const cx = rng() * 900, cy = rng() * 650;
        const w = 4 + rng() * 90, h = 4 + rng() * 70;
        const shape = i % 3 === 0
            ? [[cx, cy], [cx + w, cy + 20], [cx + w, cy + 20 + h * 0.25], [cx, cy + h * 0.25]]
            : [[cx, cy], [cx + w, cy], [cx + w, cy + h], [cx, cy + h]];
        targets.push({ spot: `s-${i % 25}`, plant: i < 25 ? null : `p-${i}`, shape, faint: rng() < 0.25 });
    }

    const queries = [
        [NaN, 100, false, null],
        [100, 100, false, null],
        [230, 210, true, null],
        ...Array.from({ length: 400 }, () => [rng() * 950, rng() * 700, rng() < 0.3, rng() < 0.25 ? "s-0" : null])
    ];

    for (const [x, y, touch, zoomed] of queries) {
        assert.deepEqual(
            tapped(targets, x, y, { touch, zoomed }),
            referenceTapped(targets, x, y, { touch, zoomed })
        );
    }
});
