// The shapes the room's map (homemap.js) and the home's map (homeview.js) both draw: a plant in its pot, and a
// cutting in a glass, a clear box or a small pot. All their colours are in the drawings' CSS.

export const SVG = "http://www.w3.org/2000/svg";

// The leaves of the two kinds of plant, as [degrees, length, half as wide], the ones at the back first
const LEAFY = [[-62, 13, 4.6], [62, 13, 4.6], [-32, 17, 4.8], [32, 17, 4.8], [0, 19, 4.8]];
const UPRIGHT = [[-24, 15, 2.5], [24, 14, 2.4], [9, 20, 2.5], [-9, 23, 2.6]];

// Draws a plant or a cutting into two empty groups: as seen from above, and from the front. Both have the pot's
// foot at 0, 0 and are about 30 units tall. make(name, className, parent) makes an svg element in a parent.
// form is leafy, upright or trailing, and look picks how the leaves lie, so a plant looks the same every time.
export function drawThing(make, above, front, shape, form, look) {
    const put = (element, name, value) => element.setAttribute(name, String(value));
    const makeLeaf = (parent, [degrees, long, wide], at, tone) => {
        const leaf = make("ellipse", `map-leaf map-leaf-${tone}`, parent);
        put(leaf, "cy", -long / 2);
        put(leaf, "rx", wide);
        put(leaf, "ry", long / 2);
        put(leaf, "transform", `translate(0 ${at}) rotate(${degrees})`);
    };

    if (shape !== "plant") {
        drawCutting(make, put, makeLeaf, above, front, shape, look);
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
function drawCutting(make, put, makeLeaf, above, front, shape, look) {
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
