// Parts use the same axes and centimetres as the design. Positions are centres.
import { shelfBox, lampLine } from "./model.js";
import { WALLS, SHELVES, LIGHTS } from "./catalogue.js";

const known = (table, name, fallback) => Object.hasOwn(table, name) ? name : fallback;

export function cabinetParts(design, open = false) {
    const { cabinet, shelves, lights, fans } = design;
    const { w, d, h } = cabinet.inside;
    const body = known(WALLS, cabinet.material, "other");
    const frame = body === "glass" || body === "mirror" ? "metal" : body;
    const side = name => cabinet.glass.includes(name) ? "glass"
        : name === "back" ? known(WALLS, cabinet.back, "other") : body;
    const parts = [];
    let id = null;
    const add = (material, position, size, details = {}) => {
        if (size.every(n => n > 0)) parts.push({ id, material, position, size, ...details });
    };

    // The inside is the reference even when only the outside was measured.
    const t = Math.min(frame === "wood" ? 1.8 : 1.2, w / 6, d / 6, h / 6);
    const base = cabinet.legs ? Math.min(t, cabinet.legs) : t;
    add(frame, [w / 2, d / 2, -base / 2], [w + 2 * t, d + 2 * t, base]);
    for (const x of [t, w - t]) for (const y of [t, d - t]) {
        const length = cabinet.legs - base;
        add(frame, [x, y, -base - length / 2], [1.7 * t, 1.7 * t, length]);
    }

    // Each panel has two local axes across its face and a third through its thickness.
    function panel(name, centre, axes, width, height) {
        const put = (material, x, y, a, b, depth) => {
            const position = [...centre], size = [];
            size[axes[0]] = a;
            size[axes[1]] = b;
            size[axes[2]] = depth;
            position[axes[0]] += x;
            position[axes[1]] += y;
            add(material, position, size);
        };
        if (side(name) !== "glass") {
            put(side(name), 0, 0, width, height, t);
            return;
        }
        for (const sign of [-1, 1]) {
            put(frame, sign * (width - t) / 2, 0, t, height, t);
            put(frame, 0, sign * (height - t) / 2, width - 2 * t, t, t);
        }
        put("glass", 0, 0, width - 2 * t, height - 2 * t, t / 5);
    }
    panel("left", [-t / 2, d / 2, h / 2], [1, 2, 0], d, h);
    panel("right", [w + t / 2, d / 2, h / 2], [1, 2, 0], d, h);
    panel("back", [w / 2, d + t / 2, h / 2], [0, 2, 1], w + 2 * t, h);
    panel("top", [w / 2, d / 2, h + t / 2], [0, 1, 2], w + 2 * t, d + 2 * t);

    for (let i = 0; i < cabinet.doors; i++) {
        const span = w / cabinet.doors;
        const sign = i % 2 ? -1 : 1;
        const thickness = Math.min(t, span / 6);
        const inset = open ? thickness / 2 : 0;
        const hinge = (i + (sign < 0 ? 1 : 0)) * span + sign * inset;
        const rail = Math.min(span / 5, t * 1.3);
        const angle = open ? -sign * 1.52 : 0;
        const put = (material, x, y, z, a, b, c) => add(material, [
            hinge + sign * x * Math.cos(angle) - y * Math.sin(angle),
            -thickness / 2 + sign * x * Math.sin(angle) + y * Math.cos(angle), z
        ], [a, b, c], { angle });
        const width = span - rail * .12;
        for (const edge of [rail / 2, width - rail / 2]) {
            put(frame, edge, 0, h / 2, rail, thickness, h);
        }
        for (const z of [rail / 2, h - rail / 2])
            put(frame, width / 2, 0, z, width - 2 * rail, thickness, rail);
        put(side("front"), width / 2, 0, h / 2, width - 2 * rail, thickness / 4, h - 2 * rail);
        for (const z of [h * .14, h * .86])
            put("hardware", rail * .25, -thickness / 2, z, rail * .5, thickness * .45, Math.min(3, h / 8));
        const pull = Math.min(h / 8, 7);
        for (const z of [(h - pull) / 2, (h + pull) / 2])
            put("hardware", width - rail / 2, -thickness, z, rail * .35, thickness, .45);
        put("hardware", width - rail / 2, -1.5 * thickness, h / 2, rail * .42, .7, pull + .5);
    }

    for (const shelf of shelves) {
        id = shelf.id;
        const { y0, y1, z0, z1 } = shelfBox(design, shelf);
        const depth = y1 - y0, y = (y0 + y1) / 2, z = (z0 + z1) / 2;
        if (depth <= 0) continue;
        const kind = known(SHELVES, shelf.kind, "metal");
        if (kind === "wire") {
            const count = Math.min(60, Math.ceil(w / 2.6));
            for (let i = 0; i < count; i++)
                add("metal", [w * (i + .5) / count, y, z], [.24, depth, Math.min(.32, shelf.thick)], { fine: true });
            const rim = Math.min(depth / 3, .7);
            for (const edge of [y0 + rim / 2, y1 - rim / 2])
                add("metal", [w / 2, edge, z], [w, rim, shelf.thick]);
        } else {
            add(kind, [w / 2, y, z], [w, depth, shelf.thick]);
            if (kind === "glass" || kind === "acrylic")
                add("edge", [w / 2, y0, z], [w, .08, shelf.thick], { fine: true });
        }
        for (const x of [.8, w - .8]) for (const offset of [.1, .9])
            add("hardware", [x, y0 + depth * offset, z0 - .26], [1.6, Math.min(depth, 1), .52], { fine: true });
    }

    for (const lamp of lights) {
        id = lamp.id;
        const { from, to, aim } = lampLine(design, lamp);
        const position = from.map((n, i) => (n + to[i]) / 2);
        const kind = known(LIGHTS, lamp.kind, "bar");
        const width = lamp.width || LIGHTS[kind].width;
        const round = kind === "spot" || kind === "bulb";
        const thick = round ? lamp.length : kind === "strip" ? .3 : 1.2;
        const size = [round ? width : lamp.length, width, thick];
        const mount = { aim, along: round ? null : lamp.along };
        add("channel", position, size, { ...mount, shape: round ? "cylinder" : "box" });
        if (!round && kind !== "strip") {
            for (const sign of [-1, 1]) {
                const end = [...position];
                end["xyz".indexOf(lamp.along)] += sign * lamp.length * .46;
                add("hardware", end, [Math.min(.8, lamp.length * .08), width * 1.08, thick * 1.1], mount);
            }
        }
        add("led", position, [size[0] * .96, width * 1.04, kind === "bulb" ? width : thick * .8],
            { ...mount, offset: thick / 2, shape: kind === "bulb" ? "ball" : round ? "cylinder" : "box" });
    }
    for (const fan of fans) {
        id = fan.id;
        add("fan", [fan.x, fan.y, fan.z], [fan.size, fan.size, fan.size * .22], { aim: fan.aim });
    }
    return parts;
}

export function shadeBox(design, shelf) {
    const { w, d } = design.cabinet.inside;
    if (shelf === null) return { x0: 0, x1: w, y0: 0, y1: d, z1: 0 };
    const item = design.shelves.find(s => s.id === shelf);
    return item && shelfBox(design, item);
}
