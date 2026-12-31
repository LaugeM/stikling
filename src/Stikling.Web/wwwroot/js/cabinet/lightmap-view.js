// The light map page: the drawing, the controls and the words under it. LightMap.razor makes the page with its text,
// and mount brings it to life, both in the app and on the plain page that is served without it. The sums are in
// lightmap.js.
//
// The colors of the light are drawn on a canvas, and the lamp, the measurements and everything that can be taken hold
// of are an SVG on top. The upper drawing is the shelf cut through from the front, the lower one is seen from above.

import { bandOf } from "./light.js";
import { drawBands, wordPlaces } from "./contours.js";
import {
    LIMITS, START, best, correction, facing, fromLink, lampOf, lampsFrom, lightOver, luxAt, measured, seat, spreadOut, tidyMap, toEdge, toLink, verdict
} from "./lightmap.js";

// How far the upper drawing goes over and under the leaves, in centimetres
const TOP = 67, UNDER = 9;
// The points the light is worked out in: across, and up in each of the drawings
const COLUMNS = 64, PLAN_ROWS = 36, CUT_ROWS = 62;
// Room for the row with the size of the shelf between the drawings, in pixels
const GAP = 60;
const INCH = 2.54;

const clamp = (value, low, high) => Math.max(low, Math.min(high, value));
const range = (from, to) => Array.from({ length: to - from + 1 }, (_, i) => from + i);
const escape = text => String(text).replace(/[&<>"]/g, sign => `&#${sign.charCodeAt(0)};`);
const fill = (text, ...values) => text.replace(/\{(\d)\}/g, (_, i) => values[i]);

/** Starts the light map in an element LightMap.razor has made. unit is "cm" or "in", or null to go by the language. */
export function mount(root, unit = null) {
    // The page can be gone before this script has come
    if (!root?.isConnected)
        return { dispose() { } };
    const $ = name => root.querySelector(`[data-part="${name}"]`);
    const text = JSON.parse(root.dataset.texts), language = root.dataset.language;
    const bands = [0, 1, 2, 3, 4].map(band => text[`band${band}`]);
    const numbers = new Intl.NumberFormat(language, { maximumFractionDigits: 1 }), whole = new Intl.NumberFormat(language, { maximumFractionDigits: 0 });
    const canvas = $("paint"), ctx = canvas.getContext("2d"), svg = $("draw"), stage = $("stage");
    const stop = new AbortController(), on = (thing, name, act, more = {}) => thing.addEventListener(name, act, { signal: stop.signal, ...more });

    let lamps = lampsFrom(), map = tidyMap(START, lamps);
    let inches = (unit ?? (navigator.language === "en-US" ? "in" : "cm")) === "in";
    // picked is the number of the lamp that is ready to be moved, or "pin" for the cross. moved says where it went.
    let measuring = false, picked = null, hold = null, moved = null;
    let scale = 4, planTop = 0, slow = false, plan, cut;
    let queued = 0, later = 0, reader = 0, gliding = 0;

    const length = cm => inches ? `${numbers.format(Math.round(cm / INCH * 2) / 2)} in` : `${whole.format(cm)} cm`;
    const limits = () => map.side ? LIMITS.side : LIMITS.over;

    // --- The drawing ---

    function draw(dragging) {
        const from = performance.now();
        const width = stage.clientWidth;
        if (width === 0)
            return;
        const lamp = lampOf(map, lamps), { factor } = correction(map, lamp), style = getComputedStyle(root);
        const colors = [0, 1, 2, 3, 4].map(band => style.getPropertyValue(`--light-${band}`).trim()), line = style.getPropertyValue("--light-line").trim();
        scale = width / map.W;
        const cutHeight = (TOP + UNDER) * scale, planHeight = map.D * scale;
        planTop = cutHeight + GAP;
        const height = planTop + planHeight, sharp = Math.min(2, devicePixelRatio || 1);
        if (canvas.width !== Math.round(width * sharp) || canvas.height !== Math.round(height * sharp)) {
            canvas.width = Math.round(width * sharp);
            canvas.height = Math.round(height * sharp);
            canvas.style.height = svg.style.height = `${height}px`;
        }
        ctx.setTransform(sharp, 0, 0, sharp, 0, 0);
        ctx.clearRect(0, 0, width, height);
        $("size").style.top = `${cutHeight}px`;

        // A slow phone gets a coarser grid while a finger moves, and the fine one when it lets go
        const part = dragging && slow ? 0.6 : 1, columns = Math.round(COLUMNS * part), planRows = Math.round(PLAN_ROWS * part), cutRows = Math.round(CUT_ROWS * part);
        const slice = map.side ? clamp(map.places[0][1], map.D * 0.2, map.D * 0.8) : map.places[0][1];
        if (plan?.length !== columns * planRows)
            [plan, cut] = [new Float32Array(columns * planRows), new Float32Array(columns * cutRows)];
        lightOver(map, lamp, columns, planRows, (c, r) => [c * map.W / (columns - 1), r * map.D / (planRows - 1), 0], factor, plan);
        lightOver(map, lamp, columns, cutRows, (c, r) => [c * map.W / (columns - 1), slice, r * (TOP + UNDER) / (cutRows - 1) - UNDER], factor, cut);
        smoothUnder(lamp, columns, cutRows);
        drawBands(ctx, cut, columns, cutRows, { x: 0, y: 0, width, height: cutHeight }, colors, line);
        drawBands(ctx, plan, columns, planRows, { x: 0, y: planTop, width, height: planHeight }, colors, line);

        const upY = z => cutHeight - (z + UNDER) * scale, planY = y => planTop + planHeight - y * scale;
        const leaves = upY(0), leafRow = Math.round(UNDER / (TOP + UNDER) * (cutRows - 1)) + 1;
        const leafBand = bandOf(cut[leafRow * columns + (map.side ? columns >> 1 : columns - 3)]);
        svg.setAttribute("viewBox", `0 0 ${width} ${height}`);
        const active = svg.contains(document.activeElement) ? document.activeElement.dataset.lamp : null;
        svg.innerHTML = `<rect y="${cutHeight - 3}" width="${width}" height="3" class="lm-shelf"/>`
            + `<path d="M0 ${leaves}H${width}" class="lm-halo"/><path d="M0 ${leaves}H${width}" class="lm-leaves"/>`
            + (map.side ? standing(lamp, width, upY) : hanging(lamp, upY))
            + distance(width, upY)
            + `<text x="${map.side ? width / 2 : width - 8}" y="${leaves - 9}" class="lm-note lm-on${leafBand}" text-anchor="${map.side ? "middle" : "end"}">${escape(text.leaves)}</text>`
            + grips(lamp, width, cutHeight, upY)
            + words(lamp, columns, planRows, width, planHeight)
            + `<path class="lm-cut" d="M0 ${planY(slice) - 7}l10 7l-10 7ZM${width} ${planY(slice) - 7}l-10 7l10 7Z"/>`
            + (map.side ? sidesFromAbove(lamp, planY) : fromAbove(lamp, planY))
            + (measuring ? pin(lamp, factor, planY, planTop + planHeight) : "")
            + `<rect x=".5" y="${planTop + 0.5}" width="${width - 1}" height="${planHeight - 1}" class="lm-frame"/><rect x=".5" y=".5" width="${width - 1}" height="${cutHeight - 1}" class="lm-frame"/>`;
        if (active)
            svg.querySelector(`[data-lamp="${active}"]`)?.focus({ preventScroll: true });
        if (dragging)
            slow ||= performance.now() - from > 22;
    }

    // Right at the face of a lamp the points it is made of would show as a row of small bows, so the light a little
    // under it is carried up behind the lamp
    function smoothUnder(lamp, columns, rows) {
        if (map.side)
            return;
        const step = (TOP + UNDER) / (rows - 1), under = Math.floor((map.height - 1.5 + UNDER) / step), half = (map.across ? lamp.width : lamp.length) / 2;
        for (let c = 0; c < columns; c++) {
            const x = c * map.W / (columns - 1);
            if (map.places.some(([at]) => Math.abs(at - x) < half))
                for (let r = under + 1; r < rows && r * step - UNDER < map.height + 1.5; r++)
                    cut[r * columns + c] = cut[under * columns + c];
        }
    }

    // Lamps over the shelf, from the front. The furthest is drawn first.
    function hanging(lamp, upY) {
        const y = upY(map.height), wide = (map.across ? lamp.width : lamp.length) * scale, tall = Math.max(7, (lamp.kind === "bar" || lamp.kind === "panel" ? 2.4 : 7) * scale);
        return [...map.places].sort((a, b) => b[1] - a[1]).map(([x]) => {
            const at = x * scale;
            return lamp.kind === "bar" || lamp.kind === "panel"
                ? `<path d="M${at - wide * 0.36} 0V${y - tall}M${at + wide * 0.36} 0V${y - tall}" class="lm-cord"/><rect x="${at - wide / 2}" y="${y - tall}" width="${wide}" height="${tall}" class="lm-lamp"/>`
                : `<path d="M${at} 0V${y - tall}" class="lm-cord"/><circle cx="${at}" cy="${y - tall / 2}" r="${tall / 2}" class="lm-lamp"/>`;
        }).join("");
    }

    // Lamps at the side, from the front. One on the back wall shows its whole width and one on a side wall only its edge.
    function standing(lamp, width, upY) {
        const y = upY(map.height), tall = (map.across ? lamp.width : lamp.length) * scale, thick = 3 * scale;
        return [...map.places].sort((a, b) => b[1] - a[1]).map(place => {
            const [aim] = facing(map, place), broad = Math.max(thick, (map.across ? lamp.length : lamp.width) * scale * Math.sqrt(1 - aim * aim));
            const at = clamp(seat(map, lamp, place)[0] * scale, broad / 2, width - broad / 2);
            return lamp.kind === "bar" || lamp.kind === "panel"
                ? `<rect x="${at - broad / 2}" y="${y - tall / 2}" width="${broad}" height="${tall}" class="lm-lamp"/>`
                : `<circle cx="${at}" cy="${y}" r="${Math.max(7, 7 * scale) / 2}" class="lm-lamp"/>`;
        }).join("");
    }

    // The height of the lamp, written as on a furniture drawing
    function distance(width, upY) {
        const y = upY(map.height), zero = upY(0), right = map.places[0][0] > map.W / 2;
        const x = map.side ? (right ? width - 17 - 3 * scale : 17 + 3 * scale) : clamp(map.places[0][0] * scale, 16, width - 70);
        const beside = map.side || zero - y < 46, middle = (y + zero) / 2, label = length(map.height), half = label.length * 5 + 9;
        const tagX = beside ? x + (map.side && right ? -half - 14 : half + 14) : x, tagY = beside ? Math.min(zero - 16, Math.max(y + 14, middle)) : middle;
        const line = `M${x} ${y}V${zero}`, ticks = `M${x - 5} ${y + 5}l10 -10M${x - 5} ${zero + 5}l10 -10`;
        return `<path d="${line}${ticks}" class="lm-halo"/><path d="${line}" class="lm-line"/><path d="${ticks}" class="lm-tick"/>`
            + `<rect x="${tagX - half}" y="${tagY - 14}" width="${half * 2}" height="28" class="lm-tag"/><text x="${tagX}" y="${tagY}" class="lm-number">${label}</text>`;
    }

    // The parts of the upper drawing a finger can take hold of to move the lamp up and down
    function grips(lamp, width, cutHeight, upY) {
        const y = upY(map.height);
        if (!map.side)
            return `<rect class="lm-grip" data-height="1" x="0" y="${y - 30}" width="${width}" height="${Math.min(58, 30 + Math.max(16, upY(0) - y))}"/>`;
        const half = Math.max(24, (map.across ? lamp.width : lamp.length) * scale / 2);
        return map.places.map(([x]) => `<rect class="lm-grip" data-height="1" x="${x > map.W / 2 ? width - 90 : 0}" y="${y - half}" width="90" height="${Math.min(cutHeight - y + half, half * 2)}"/>`).join("");
    }

    function words(lamp, columns, rows, width, height) {
        ctx.font = "600 13px 'Bricolage Grotesque', system-ui, sans-serif";
        const wide = (map.across ? lamp.width : lamp.length) * scale / 2, deep = (map.across ? lamp.length : lamp.width) * scale / 2;
        const avoid = map.places.map(([x, y]) => map.side ? [x * scale, y * scale, 30, 30] : [x * scale, y * scale, wide, deep]);
        if (measuring)
            avoid.push([map.pin[0] * scale, map.pin[1] * scale, 50, 30]);
        return wordPlaces(plan, columns, rows, width, height, bands.map(word => ctx.measureText(word).width), avoid)
            .map(([band, x, y]) => `<text x="${x}" y="${planTop + height - y}" class="lm-word lm-on${band}">${escape(bands[band])}</text>`).join("");
    }

    const handle = (at, inner) => `<g class="lm-move${picked === at ? " lm-picked" : ""}" tabindex="0" role="button" aria-pressed="${picked === at}" aria-label="${escape(fill(map.side ? text.moveAtSide : text.moveOver, at + 1))}" data-lamp="${at}">${inner}</g>`;

    function fromAbove(lamp, planY) {
        const wide = (map.across ? lamp.width : lamp.length) * scale, deep = (map.across ? lamp.length : lamp.width) * scale, round = lamp.kind === "bar" || lamp.kind === "panel" ? 0 : wide / 2;
        return map.places.map(([x, y], at) => {
            const box = (w, h, more) => `<rect x="${x * scale - w / 2}" y="${planY(y) - h / 2}" width="${w}" height="${h}" ${more}/>`;
            return handle(at, box(Math.max(wide, 44), Math.max(deep, 44), `fill="transparent"`) + box(wide, deep, `class="lm-outline" rx="${round}"`));
        }).join("");
    }

    function sidesFromAbove(lamp, planY) {
        const round = !(lamp.kind === "bar" || lamp.kind === "panel");
        const deep = (round ? lamp.width : 3) * scale, broad = Math.max(3, map.across ? lamp.length : lamp.width) * scale;
        return map.places.map((place, at) => {
            const [x, y] = seat(map, lamp, place), [ax, ay] = facing(map, place);
            return handle(at, `<g transform="translate(${x * scale} ${planY(y)}) rotate(${Math.atan2(-ay, ax) * 180 / Math.PI})"><circle r="30" cx="8" fill="transparent"/>`
                + `<rect class="lm-outline lm-solid" y="${-broad / 2}" width="${deep}" height="${broad}" rx="${round ? broad / 2 : 0}"/><path class="lm-way" d="M${deep + 5} 0h20m-6 -5l6 5l-6 5"/></g>`);
        }).join("");
    }

    function pin(lamp, factor, planY, bottom) {
        const x = map.pin[0] * scale, y = planY(map.pin[1]), band = bandOf(lightOver(map, lamp, 1, 1, () => [...map.pin, 0], factor)[0]);
        return `<g class="lm-pin${picked === "pin" ? " lm-picked" : ""}" data-pin="1" tabindex="0" role="button" aria-pressed="${picked === "pin"}" aria-label="${escape(text.movePin)}" data-lamp="pin"><circle cx="${x}" cy="${y}" r="24" fill="transparent"/><circle cx="${x}" cy="${y}" r="7" class="lm-dot"/>`
            + `<path d="M${x - 13} ${y}H${x + 13}M${x} ${y - 13}V${y + 13}"/><text x="${clamp(x, 40, map.W * scale - 40)}" y="${y + (y > bottom - 34 ? -22 : 24)}" class="lm-word lm-on${band}">${escape(text.measuredHere)}</text></g>`;
    }

    // --- The words ---

    const percent = share => share < 0.005 ? "0 %" : share < 0.05 ? "< 5 %" : `${Math.round(share * 20) * 5} %`;

    function say(result) {
        const { share, top, times } = result, light = text[`light${top}`];
        return share[top] > 0.94 ? fill(text.sayAll, light) : share[top] >= 0.55 ? fill(text.sayMost, light) : fill(text.sayMixed, light);
    }

    // One or two sentences on what to do about it
    function advice({ share, times, more, aboveIsBetter }) {
        if (more !== null) {
            const lines = [more < 1.15 ? text.moreLittle : more > 9.5 ? text.moreFar : fill(text.moreTimes, (more < 3 ? numbers : whole).format(more))];
            if (aboveIsBetter)
                lines.push(text.moreAbove);
            if (map.side)
                lines.push(text.moreClose);
            else if (more > 1.15)
                lines.push(text.moreLower);
            return lines.join(" ");
        }
        if (times <= 3)
            return text.even;
        const uneven = times > 9.5 ? text.unevenFar : fill(text.uneven, whole.format(times));
        return `${uneven} ${map.side ? map.places.length < 2 ? text.unevenBothSides : text.unevenPlace : text.unevenOver}`;
    }

    function tell(dragging) {
        const lamp = lampOf(map, lamps), { factor, odd } = correction(map, lamp), result = verdict(map, lamp, lamps, factor);
        $("say").textContent = say(result);
        $("advice").textContent = advice(result);
        result.share.forEach((share, band) => {
            $(`share${band}`).textContent = percent(share);
            $(`row${band}`).classList.toggle("lm-most", band === result.top);
        });
        $("height").value = map.height;
        $("heightOut").textContent = length(map.height);
        $("height").setAttribute("aria-valuetext", length(map.height));
        $("hours").value = map.hours;
        $("hoursOut").textContent = fill(text.hours, map.hours);
        $("hours").setAttribute("aria-valuetext", fill(text.hours, map.hours));
        $("corrected").textContent = map.lux === null ? "" : odd ? text.readingOdd
            : fill(factor > 1.05 ? text.readingMore : factor < 0.95 ? text.readingLess : text.readingSame, whole.format(Math.round(luxAt(map, lamp, map.pin, factor) / 100) * 100));
        const kwh = map.watts * map.places.length * map.hours / 1000 * 30.4;
        $("power").textContent = fill(text.power, (kwh < 10 ? numbers : whole).format(kwh));

        $("nudge").hidden = picked === null;
        $("nudgeName").textContent = picked === "pin" ? text.cross : picked === null ? "" : fill(text.lampNumber, picked + 1);

        if (dragging)
            return;
        // The column of best distances is the slow part, so it waits until nothing moves
        clearTimeout(later);
        later = setTimeout(() => suggest(lamp, factor), $("best1").textContent ? 140 : 0);
        clearTimeout(reader);
        reader = setTimeout(() => {
            const said = [moved === null ? "" : place(moved), $("say").textContent, $("advice").textContent, $("corrected").textContent].filter(Boolean).join(" ");
            moved = null;
            if ($("live").textContent !== said)
                $("live").textContent = said;
        }, 900);
        keepInAddress();
    }

    // Where a lamp or the cross is, for someone who can't see the drawing
    function place(what) {
        const [x, y] = what === "pin" ? map.pin : map.places[what] ?? map.pin;
        return fill(text.placeSaid, what === "pin" ? text.cross : fill(text.lampNumber, what + 1), length(x), length(y));
    }

    function suggest(lamp, factor) {
        const name = map.side ? "hours" : "height";
        const found = best(map, lamp, name, map.side ? range(...LIMITS.hours) : range(8, LIMITS.over[1]).reverse(), factor);
        for (let band = 1; band < 5; band++) {
            const button = $(`best${band}`), to = found[band];
            button.disabled = to === null;
            button.dataset.to = to ?? "";
            button.textContent = to === null ? text.outOfReach : map.side ? fill(text.hours, to) : length(to);
            button.setAttribute("aria-label", fill(to === null ? text.outOfReachLabel : map.side ? text.bestHoursLabel : text.bestDistanceLabel, text[`light${band}`], button.textContent));
            button.setAttribute("aria-pressed", to !== null && to === Math.round(map[name]));
        }
    }

    // --- Changes ---

    function show(dragging = false) {
        if (queued)
            cancelAnimationFrame(queued);
        queued = requestAnimationFrame(() => {
            queued = 0;
            draw(dragging);
            tell(dragging);
        });
    }

    // Only the address changes, so the link in it is always the map on the screen
    let address = "";
    function keepInAddress() {
        const link = `#${toLink(map)}`;
        if (link === address)
            return;
        // The first one is left out, so a page nobody has touched keeps its plain address
        if (address !== "")
            history.replaceState(history.state, "", location.pathname + location.search + link);
        address = link;
        for (const other of document.querySelectorAll(".static-page .language-links a, .static-page .language-suggest a"))
            other.hash = link;
    }

    // Puts the map into the boxes and choices
    function fields() {
        $("lamp").value = map.lamp;
        $("watts").value = map.watts;
        $("many").value = map.places.length;
        root.querySelector(`[name="lm-sits"][value="${map.side ? "side" : "over"}"]`).checked = true;
        $("across").checked = map.across;
        $("around").value = map.around;
        $("unit").value = inches ? "in" : "cm";
        const size = cm => inches ? Math.round(cm / INCH * 10) / 10 : Math.round(cm);
        $("width").value = size(map.W);
        $("depth").value = size(map.D);
        root.style.setProperty("--lm-tall", (TOP + UNDER + map.D) / map.W);
        $("lux").value = map.lux ?? "";
        const lamp = lamps.get(map.lamp);
        $("turn").hidden = lamp.length === lamp.width;
        [$("height").min, $("height").max] = limits();
        $("heightName").textContent = map.side ? text.middleOfLamp : text.distance;
        $("bestHead").textContent = map.side ? text.bestHours : text.bestDistance;
        $("turned").hidden = !map.side;
        $("measured").hidden = !measuring;
        $("measure").textContent = measuring ? text.removeReading : text.haveMeasured;
        for (const option of $("lamp").options) if (option.dataset.name)
            option.textContent = fill(option.dataset.name, ...option.dataset.size.split("x").map((cm, i, all) => i === all.length - 1 ? length(cm) : length(cm).replace(/ \D+$/, "")));
    }

    // A new lamp or a new way to hang it gives new places, and what was measured was another lamp
    function change(to, places = true) {
        const many = to.many ?? map.places.length;
        cancelAnimationFrame(gliding);
        map = { ...map, ...to, lux: null, gives: null };
        delete map.many;
        if (places)
            map.places = spreadOut(map, lamps, many);
        picked = null;
        fields();
        show();
    }

    const startHeight = side => {
        const lamp = lamps.get(map.lamp);
        return side ? clamp(Math.round(map.across ? 15 : lamp.length / 2 - UNDER + 1), 8, LIMITS.side[1]) : START.height;
    };

    on($("lamp"), "change", event => { map.lamp = event.target.value; change({ watts: lamps.get(map.lamp).watts, height: map.side ? startHeight(true) : map.height }); });
    on($("many"), "change", event => change({ many: Number(event.target.value) }));
    on($("across"), "change", event => { map.across = event.target.checked; change({ height: map.side ? startHeight(true) : map.height }); });
    on($("around"), "change", event => change({ around: event.target.value }, false));
    for (const choice of root.querySelectorAll('[name="lm-sits"]'))
        on(choice, "change", () => { map.side = choice.value === "side"; change({ height: startHeight(map.side) }); });
    on($("watts"), "input", event => {
        const watts = event.target.valueAsNumber;
        if (watts >= LIMITS.watts[0] && watts <= LIMITS.watts[1]) {
            map = { ...map, watts, lux: null, gives: null };
            $("lux").value = "";
            show();
        }
    });
    const resize = () => {
        const [W, D] = ["width", "depth"].map(name => $(name).valueAsNumber * (inches ? INCH : 1));
        const fine = (value, [low, high]) => value >= low && value <= high;
        $("width").setAttribute("aria-invalid", !fine(W, LIMITS.W));
        $("depth").setAttribute("aria-invalid", !fine(D, LIMITS.D));
        if (!fine(W, LIMITS.W) || !fine(D, LIMITS.D))
            return;
        map = { ...map, pin: [map.pin[0] / map.W * W, map.pin[1] / map.D * D], W, D };
        map.places = spreadOut(map, lamps, map.places.length);
        root.style.setProperty("--lm-tall", (TOP + UNDER + D) / W);
        show();
    };
    on($("width"), "input", resize);
    on($("depth"), "input", resize);
    // A number out of reach goes back to the last one that worked
    for (const name of ["width", "depth", "watts"])
        on($(name), "change", () => { fields(); $(name).removeAttribute("aria-invalid"); });
    on($("unit"), "change", event => { inches = event.target.value === "in"; fields(); show(); });
    on($("height"), "input", event => { cancelAnimationFrame(gliding); map.height = event.target.valueAsNumber; show(true); });
    on($("hours"), "input", event => { map.hours = event.target.valueAsNumber; show(true); });
    for (const name of ["height", "hours"])
        on($(name), "change", () => show());
    on($("measure"), "click", () => {
        measuring = !measuring;
        map.lux = map.gives = null;
        if (picked === "pin")
            picked = null;
        fields();
        show();
        if (measuring) {
            $("lux").focus({ preventScroll: true });
            $("measured").scrollIntoView({ block: "center" });
        }
    });
    on($("lux"), "input", event => {
        const lux = event.target.valueAsNumber;
        map.lux = lux >= LIMITS.lux[0] && lux <= LIMITS.lux[1] ? lux : null;
        map = measured(map, lampOf(map, lamps));
        show();
    });
    for (let band = 1; band < 5; band++)
        on($(`best${band}`), "click", event => event.currentTarget.dataset.to && glide(Number(event.currentTarget.dataset.to)));

    // The lamp moves to its new height, so it is easy to see what changed
    function glide(to) {
        if (map.side) {
            map.hours = to;
            return show();
        }
        const from = map.height, start = performance.now(), time = matchMedia("(prefers-reduced-motion: reduce)").matches ? 0 : 420;
        cancelAnimationFrame(gliding);
        const step = now => {
            const part = time ? clamp((now - start) / time, 0, 1) : 1;
            map.height = part === 1 ? to : from + (to - from) * (1 - (1 - part) ** 4);
            draw(part < 1);
            tell(part < 1);
            if (part < 1)
                gliding = requestAnimationFrame(step);
        };
        gliding = requestAnimationFrame(step);
    }

    // --- Fingers, the mouse and the keyboard ---

    const spot = event => { const box = svg.getBoundingClientRect(); return [event.clientX - box.x, event.clientY - box.y]; };
    const onShelf = ([x, y]) => [clamp(x / scale, 0, map.W), clamp(map.D - (y - planTop) / scale, 0, map.D)];
    const put = (at, place) => { map.places = map.places.map((old, i) => i === at ? map.side ? toEdge(place, map.W, map.D) : place : old); };
    const putPin = place => { map = measured({ ...map, pin: place }, lampOf(map, lamps)); };
    const toggle = what => { picked = picked === what ? null : what; show(); };
    // One step with the keyboard or the buttons
    function step(what, [right, up], far = 1) {
        const from = what === "pin" ? map.pin : map.places[what];
        const to = [clamp(from[0] + right * far, 0, map.W), clamp(from[1] + up * far, 0, map.D)];
        if (what === "pin")
            putPin(to);
        else if (!map.side || to[0] === 0 || to[0] === map.W || to[1] === 0 || to[1] === map.D)
            put(what, to);
        moved = what;
        show();
    }
    const gripOf = event => event.target.closest("[data-height],[data-lamp]");

    on(svg, "pointerdown", event => {
        const grip = gripOf(event), at = spot(event);
        if (grip === null) {
            // A tap on the shelf puts what was picked there, for anyone who can't drag. It waits for the finger to lift,
            // since it can be the start of scrolling the page.
            if (at[1] > planTop && (picked !== null || measuring))
                hold = { at, tap: true };
            return;
        }
        cancelAnimationFrame(gliding);
        const pinned = grip.dataset.pin !== undefined, lamp = grip.dataset.height || pinned ? null : Number(grip.dataset.lamp);
        hold = { at, height: map.height, lamp, pinned, from: pinned ? map.pin : lamp === null ? null : map.places[lamp], moved: false };
        svg.setPointerCapture(event.pointerId);
        event.preventDefault();
    });
    // A finger on a lamp moves the lamp, and a finger anywhere else scrolls the page. touch-action on a part of an SVG
    // isn't enough for that.
    on(svg, "touchstart", event => gripOf(event) && event.preventDefault(), { passive: false });
    on(svg, "pointermove", event => {
        if (hold === null || hold.tap)
            return;
        const [x, y] = spot(event), dx = x - hold.at[0], dy = y - hold.at[1];
        hold.moved ||= Math.hypot(dx, dy) > 4;
        if (!hold.moved)
            return;
        if (hold.from === null)
            map.height = Math.round(clamp(hold.height - dy / scale, ...limits()));
        else {
            const to = [clamp(hold.from[0] + dx / scale, 0, map.W), clamp(hold.from[1] - dy / scale, 0, map.D)];
            if (hold.pinned)
                putPin(to);
            else
                put(hold.lamp, to);
        }
        show(true);
    });
    const letGo = event => {
        if (hold === null)
            return;
        const { at, tap, moved: dragged, lamp, pinned } = hold, cancelled = event.type === "pointercancel";
        hold = null;
        if (tap) {
            const to = spot(event);
            if (cancelled || Math.hypot(to[0] - at[0], to[1] - at[1]) > 8)
                return;
            if (picked === null || picked === "pin")
                putPin(onShelf(at));
            else
                put(picked, onShelf(at));
            picked = null;
        } else if (dragged)
            picked = null;
        else if (!cancelled && (pinned || lamp !== null))
            return toggle(pinned ? "pin" : lamp);
        show();
    };
    on(svg, "pointerup", letGo);
    on(svg, "pointercancel", letGo);
    const partOf = target => { const name = target.closest?.("[data-lamp]")?.dataset.lamp; return name === undefined ? null : name === "pin" ? "pin" : Number(name); };
    // A screen reader presses without a finger or a mouse, which comes as a click with no count
    on(svg, "click", event => { if (event.detail === 0 && partOf(event.target) !== null) toggle(partOf(event.target)); });
    for (const button of $("nudge").querySelectorAll("button"))
        on(button, "click", () => picked !== null && step(picked, button.dataset.way.split(",").map(Number)));
    on(svg, "keydown", event => {
        const what = partOf(event.target), way = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, 1], ArrowDown: [0, -1] }[event.key];
        const press = event.key === "Enter" || event.key === " ";
        if (what === null || (way === undefined && !press))
            return;
        event.preventDefault();
        event.stopPropagation();
        if (press)
            toggle(what);
        else
            step(what, way, event.shiftKey ? 5 : 1);
    });

    // --- Sharing ---

    let noted = 0;
    const note = words => { $("note").textContent = words; clearTimeout(noted); noted = setTimeout(() => $("note").textContent = "", 5000); };
    const page = () => `${location.origin}${location.pathname}#${toLink(map)}`;
    on($("copy"), "click", async () => {
        try {
            await navigator.clipboard.writeText(page());
            note(text.copied);
        } catch {
            note(text.copyFailed);
        }
    });
    on($("save"), "click", async () => {
        try {
            const { picture } = await import("./lightmap-picture.js"), lamp = lampOf(map, lamps), { factor } = correction(map, lamp);
            picked = null;
            draw(false);
            const result = verdict(map, lamp, lamps, factor);
            const blob = await picture({
                root, canvas, svg, bands: [4, 3, 2, 1, 0].map(band => ({ band, name: bands[band], share: percent(result.share[band]) })), title: say(result),
                gap: { top: planTop - GAP, height: GAP, text: text.fromAbove },
                line: [`${map.places.length} × ${$("lamp").selectedOptions[0].textContent}, ${whole.format(map.watts)} W`, fill(text.hoursADay, map.hours), `${length(map.W)} × ${length(map.D)}`].join(" · ").replace(/(\d) (?=[\p{L}×])/gu, "$1\u00a0"),
                foot: `${text.rough} stikling.app/light-map`
            });
            const link = Object.assign(document.createElement("a"), { href: URL.createObjectURL(blob), download: text.fileName });
            link.click();
            setTimeout(() => URL.revokeObjectURL(link.href), 10000);
            note(text.saved);
        } catch (error) {
            console.warn("The light map couldn't be saved as a picture", error);
            note(text.saveFailed);
        }
    });

    // --- Start ---

    function open(hash) {
        const linked = fromLink(hash, lamps);
        if (linked === null)
            return false;
        map = linked;
        measuring = map.lux !== null;
        address = `#${toLink(map)}`;
        return true;
    }

    // The models come after the page, so a slow line never holds the map back
    const asked = location.hash;
    // The map shows an ordinary lamp when the one in the link isn't there, and has to say so
    const missing = () => { const lamp = new URLSearchParams(asked.slice(1)).get("lamp"); if (lamp && !lamps.has(lamp)) $("missing").hidden = false; };
    open(asked);
    fields();
    draw(false);
    tell(false);
    root.classList.add("lm-ready");
    fetch(new URL("../../data/cabinets.json", import.meta.url), { signal: stop.signal }).then(answer => answer.json()).then(data => {
        lamps = lampsFrom(data.lamps);
        $("models").replaceChildren(...data.lamps.map(lamp => new Option(lamp.name, lamp.id)));
        $("models").hidden = false;
        // A link to a model couldn't be opened before the models were there
        if (asked !== "" && location.hash === asked)
            open(asked);
        fields();
        show();
        missing();
    }).catch(error => {
        if (stop.signal.aborted)
            return;
        console.warn("The lamp models couldn't be fetched", error);
        missing();
    });

    on(window, "hashchange", () => { if (location.hash !== address && open(location.hash)) { picked = null; fields(); show(); } });
    const watching = new ResizeObserver(() => show()), themes = new MutationObserver(() => show());
    watching.observe(stage);
    themes.observe(document.documentElement, { attributes: true, attributeFilter: ["data-bs-theme", "data-contrast"] });
    document.fonts?.ready.then(() => stop.signal.aborted || show());

    return {
        dispose() {
            stop.abort();
            watching.disconnect();
            themes.disconnect();
            for (const timer of [later, reader, noted])
                clearTimeout(timer);
            cancelAnimationFrame(queued);
            cancelAnimationFrame(gliding);
        }
    };
}
