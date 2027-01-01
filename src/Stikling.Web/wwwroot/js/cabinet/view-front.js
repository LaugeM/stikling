// The cabinet from the front with its measurements, as SVG. It is drawn in centimetres, so a line in the design is
// the same length here, and it prints as sharp as it looks. The page's stylesheet decides the colors.

import { floorOf, lampLine } from "./model.js";

const escape = text => String(text).replace(/[&<>"]/g, sign => `&#${sign.charCodeAt(0)};`);
const n = value => Math.round(value * 100) / 100;

/**
 * Gives the markup and the box it fills. suits is what shelfSuits says about each level. words.light gives the lines
 * to write over a shelf, words.length a measurement with its unit, and words.name what a part is called. least is the
 * smallest letters that can be read, in centimetres of the drawing. handles shows that a shelf can be pulled.
 */
export function drawFront(design, { suits = [], selected = null, words, least = 3.2, handles = true }) {
    const { inside: { w, h }, outside, legs, material } = design.cabinet;
    // The legs are a part of the height, and the walls share what is left around the inside
    const wall = Math.max(1, (outside.w - w) / 2), W = w + 2 * wall;
    const H = Math.max(outside.h, h + legs + 2), body = H - legs, thick = Math.max(1, (body - h) / 2);
    const floor = body - thick, X = wall;
    const size = Math.max(least, Math.min(5, W / 17)), gap = size * 2.4;
    const text = (x, y, value, kind = "", turned = false) => `<text class="cp-text ${kind}" font-size="${n(kind === "cp-strong" ? size * 1.08 : size)}" `
        + `transform="translate(${n(x)} ${n(y)})${turned ? " rotate(-90)" : ""}" dy=".34em">${escape(value)}</text>`;
    const rect = (x, y, wide, high, kind, more = "") => `<rect x="${n(x)}" y="${n(y)}" width="${n(wide)}" height="${n(high)}" class="${kind}" ${more}/>`;
    const line = d => `<path d="${d}" class="cp-thin"/>`;
    const tick = (x, y) => `<path d="M${n(x - 1.1)} ${n(y + 1.1)}l2.2 -2.2" class="cp-tick"/>`;

    // The cabinet
    const board = `cp-board cp-${material === "wood" ? "wood" : "plain"}`;
    let g = `<defs><pattern id="cp-grain" width="1.6" height="1.6" patternUnits="userSpaceOnUse"><path d="M0 1.6L1.6 0" class="cp-hatch"/></pattern></defs>`;
    g += rect(X, thick, w, h, "cp-room");
    for (const x of [0, W - wall]) g += rect(x, 0, wall, body, board);
    for (const y of [0, floor]) g += rect(X, y, w, thick, board);
    if (legs > 0) for (const x of [W * 0.04, W * 0.96 - 3]) g += rect(x, body, 3, legs, board);

    // How far there is between everything, at the right
    const heights = [h, ...design.shelves.map(shelf => shelf.z).reverse(), 0].map(z => floor - z), right = W + gap;
    g += line(`M${n(right)} ${n(heights[0] - 2)}V${n(heights.at(-1) + 2)}`);
    heights.forEach((y, i) => {
        g += tick(right, y) + line(`M${n(W + 1)} ${n(y)}H${n(right + 1.5)}`);
        const room = i ? y - heights[i - 1] : 0;
        if (room >= size * 1.6)
            g += text(right + size * 0.95, y - room / 2, words.number(room), "", true);
    });
    g += line(`M0 -1.5V${n(-gap - 2)}M${n(W)} -1.5V${n(-gap - 2)}M-2 ${n(-gap)}H${n(W + 2)}`) + tick(0, -gap) + tick(W, -gap)
        + text(W / 2, -gap - size * 0.95, words.length(outside.w));
    g += line(`M-1.5 0H${n(-gap - 2)}M-1.5 ${n(H)}H${n(-gap - 2)}M${n(-gap)} -2V${n(H + 2)}`) + tick(-gap, 0) + tick(-gap, H)
        + text(-gap - size * 0.95, H / 2, words.length(outside.h), "", true);

    // Each shelf with a strip of the light over it, and what that means in words
    const part = (id, kind, inner) => `<g data-id="${escape(id)}" data-kind="${kind}" class="cp-part${id === selected ? " cp-picked" : ""}"><title>${escape(words.name(id))}</title>${inner}</g>`;
    for (const level of suits) {
        const y = floor - floorOf(design, level.id), wide = w / level.columns;
        g += level.across.map((band, i) => rect(X + i * wide, y - 1.4, wide + 0.05, 1.4, `cp-light${band}`)).join("");
        const lines = words.light(level), step = size * 1.4, over = y - Math.max(2, level.room / 2) + (level.room > step * 5 ? 0 : 1);
        // Too low a space for the words says it in the list instead
        if (level.room >= step * lines.length + 3)
            lines.forEach((value, i) => g += text(X + w / 2, over + (i - (lines.length - 1) / 2) * step, value, i < lines.length - 1 ? "cp-strong" : "cp-soft"));
    }
    // Room for a finger, which follows the letters since they are as large as the screen needs
    const reach = Math.max(3, size * 1.1);
    for (const shelf of design.shelves) {
        const y = floor - shelf.z, lamp = design.lights.some(light => light.mount === "under" && light.shelf === shelf.id);
        // A lamp right under a shelf has the room below it, and the shelf gets more above instead
        const above = lamp ? reach * 1.7 : reach, below = lamp ? 0.3 : reach;
        g += part(shelf.id, "shelf", rect(X, y - above, w, above + shelf.thick + below, "cp-reach") + rect(X, y, w, shelf.thick, `cp-shelf cp-${shelf.kind === "wood" ? "wood" : "clear"}`)
            + (handles ? rect(X + w / 2 - 7, y + shelf.thick / 2 - 1.5, 14, 3, "cp-handle", `rx="1.5"`) : ""));
    }
    for (const light of design.lights) {
        const { from, to } = lampLine(design, light), upright = light.along === "z", wide = Math.max(1.6, Math.min(4, light.width));
        const x0 = upright ? from[0] - wide / 2 : Math.min(from[0], to[0]), x1 = upright ? from[0] + wide / 2 : Math.max(from[0], to[0]);
        const top = upright ? to[2] : from[2] + 1.6, low = from[2];
        const across = Math.max(1.6, x1 - x0), hangs = light.mount === "under", above = hangs ? 0 : 1.5, below = hangs ? reach * 1.4 : 1.5;
        g += part(light.id, "light", rect(X + x0 - 1.5, floor - top - above, across + 3, top - low + above + below, "cp-reach") + rect(X + x0, floor - top, across, top - low, "cp-lamp"));
    }
    for (const fan of design.fans) {
        const x = X + fan.x, y = floor - fan.z, r = fan.size / 2;
        g += part(fan.id, "fan", rect(x - r, y - r, 2 * r, 2 * r, "cp-fan") + `<circle cx="${n(x)}" cy="${n(y)}" r="${n(r * 0.8)}" class="cp-blade"/>`
            + [0, 120, 240].map(angle => `<path d="M0 0q${n(-r * 0.45)} ${n(-r * 0.75)} ${n(r * 0.2)} ${n(-r * 0.62)}Q${n(r * 0.6)} ${n(-r * 0.4)} 0 0" class="cp-blade" transform="translate(${n(x)} ${n(y)}) rotate(${angle})"/>`).join(""));
    }
    const edge = gap + size * 1.8;
    return { markup: g, box: [-edge, -edge, W + 2 * edge, H + edge + 3], floor };
}
