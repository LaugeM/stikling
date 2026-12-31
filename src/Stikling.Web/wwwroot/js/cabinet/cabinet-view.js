// The plant cabinet page: the drawing, the choices beside it and the check. Cabinet.razor makes the page with its text,
// and mount brings it to life, both in the app and on the plain page that is served without it. The rules are in
// planner.js, edit.js and checks.js, and the drawings in view-front.js and view-3d.js.

import { readCatalogue } from "./catalogue.js";
import { check, power } from "./checks.js";
import { find, move, record, redo, remove, setCabinet, setGlass, settle, startHistory, turn, undo, update } from "./edit.js";
import { DAY_STARTS, lightField } from "./light.js";
import { clamp, isNewer, tidyDesign } from "./model.js";
import {
    BACKS, CORNERS, FAN_SPOTS, FINISHES, LAMPS, SHELF_KINDS, addFan, addLamp, addShelf, chooseCabinet, chooseLamp, fanSpot, finishOf, firstDesign,
    lampOf, hasLampOnEach, lampOnEachShelf, lampReach, lampsInCorners, levels, moveShelf, plantRoom, putFan, putLamp, resize, resizeInside, setLampLength, shelfRange,
    shelfSuits, spotOf, spreadShelves
} from "./planner.js";
import { fromLink, keep, kept, placeOf, toLink } from "./share.js";
import { drawFront } from "./view-front.js";

const INCH = 2.54;
const HOURS = [6, 16];
const FAN_SIZES = [4, 6, 8, 12, 14, 20];
// The light in a shelf is worked out in this many points, and in fewer while something moves
const FINE = { columns: 18, rows: 6 }, COARSE = { columns: 9, rows: 3 };
const PARTS = { shelf: "shelves", light: "lamps", fan: "air" };

const upper = name => name[0].toUpperCase() + name.slice(1);
const camel = name => name.split(/[-.]/).map((word, i) => i ? upper(word) : word).join("");
const escape = text => String(text).replace(/[&<>"]/g, sign => `&#${sign.charCodeAt(0)};`);
const fill = (text, ...values) => text.replace(/\{(\d)\}/g, (_, i) => values[i]);

/** Starts the planner in an element Cabinet.razor has made. unit is "cm" or "in", or null to go by the language. */
export function mount(root, unit = null) {
    // The page can be gone before this script has come
    if (!root?.isConnected)
        return { dispose() { } };
    const $ = name => root.querySelector(`[data-part="${name}"]`);
    const text = JSON.parse(root.dataset.texts), language = root.dataset.language;
    const numbers = new Intl.NumberFormat(language, { maximumFractionDigits: 1 }), whole = new Intl.NumberFormat(language, { maximumFractionDigits: 0 });
    const stop = new AbortController(), on = (thing, name, act, more = {}) => thing.addEventListener(name, act, { signal: stop.signal, ...more });

    let history = startHistory(firstDesign()), models = readCatalogue({});
    let inches = (unit ?? (navigator.language === "en-US" ? "in" : "cm")) === "in";
    let look = "model", tab = "cabinet", selected = null, doors = false, price = null;
    // The realistic look starts without the colors of the light, since they hide the shelves
    const lit = { model: true, real: false };
    let suits = [], field = null, model3d = null, starting = null, hold = null, box = null;
    let queued = 0, later = 0, reader = 0, noted = 0, gone = false;

    const design = () => history.now;
    const size = cm => inches ? numbers.format(Math.round(cm / INCH * 4) / 4) : numbers.format(Math.round(cm * 10) / 10);
    const length = cm => `${size(cm)}\u00a0${inches ? "in" : "cm"}`;
    const shown = cm => inches ? Math.round(cm / INCH * 100) / 100 : Math.round(cm * 10) / 10;
    const typed = input => input.value.trim() === "" ? NaN : input.valueAsNumber * (inches ? INCH : 1);
    const isDark = () => document.documentElement.dataset.bsTheme === "dark";
    const icon = name => $("icons").querySelector(`[data-icon="${name}"]`).innerHTML;

    // --- What things are called ---

    const shelfNumber = id => design().shelves.length - design().shelves.findIndex(shelf => shelf.id === id);
    const nameOf = id => {
        const { shelves, lights, fans } = design();
        if (shelves.some(shelf => shelf.id === id))
            return fill(text.shelfNumber, shelfNumber(id));
        const lamp = lights.findIndex(light => light.id === id);
        return lamp >= 0 ? fill(text.lampNumber, lamp + 1) : fill(text.fanNumber, fans.findIndex(fan => fan.id === id) + 1);
    };
    const kindOf = id => ["shelf", "light", "fan"].find(kind => find(design(), kind, id) !== null) ?? null;
    const small = words => words[0].toLocaleLowerCase(language) + words.slice(1);
    const large = words => words[0].toLocaleUpperCase(language) + words.slice(1);
    const spotName = spot => spot === null ? text.ownPlace : spot === "top" ? text.underTop : CORNERS.includes(spot)
        ? text[camel(spot)] : fill(text.underShelf, shelfNumber(spot));
    const fanSpotName = spot => text[`fanAt${upper(spot)}`];

    const band = number => text[`light${number}`];
    // How the light is spread over a shelf, in one sentence
    function spreadOf({ parts: [left, middle, right] }) {
        return large(left === middle && middle === right ? fill(text.allOver, band(left)) : fill(text.threeParts, band(left), band(middle), band(right)));
    }
    // What most of it gets, for the drawing and the list of shelves
    const mostOf = ({ parts, most }) => parts.every(part => part === most) ? large(band(most)) : fill(text.mostly, band(most));
    // And what the rest gets, for the head of a row
    function shortOf(level) {
        const { parts, most } = level, other = parts.reduce((far, part) => Math.abs(part - most) > Math.abs(far - most) ? part : far, most);
        return other === most ? mostOf(level) : `${mostOf(level)}, ${fill(text.inPlaces, text[`band${other}`])}`;
    }

    // --- The drawing ---

    function light(coarse) {
        field = lightField(design(), coarse ? { apart: 6 } : {});
        suits = levels(design()).map(id => ({ ...shelfSuits(field, design(), id, coarse ? COARSE : FINE), free: plantRoom(design(), id) }));
    }

    const words = {
        number: size, length, name: nameOf,
        light: level => [...(design().lights.length ? [mostOf(level)] : []), fill(text.clear, length(level.free))]
    };

    const colors = () => {
        const style = getComputedStyle(root);
        return [0, 1, 2, 3, 4].map(number => style.getPropertyValue(`--light-${number}`).trim());
    };

    function modelOptions() {
        const paint = colors(), bright = lit[look] && design().lights.length > 0;
        return {
            look: look === "real" ? "lifelike" : "model", dark: isDark(), doors: doors ? "open" : "closed", selected,
            shades: bright ? suits.map(({ id, columns, rows, bands }) => ({ shelf: id, columns, rows, colors: bands.map(one => paint[one]) })) : [],
            onPick: id => pick(id)
        };
    }

    function draw() {
        const flat = look === "sizes";
        $("front").toggleAttribute("hidden", !flat);
        $("model").hidden = flat;
        root.classList.toggle("cp-flat", flat);
        if (flat)
            drawSizes();
        else if (model3d !== null)
            model3d.update(design(), modelOptions());
        else
            void startModel();
    }

    function drawSizes(handles = true) {
        const svg = $("front"), active = svg.contains(document.activeElement) ? document.activeElement.dataset.id : null;
        const what = { suits: design().lights.length ? suits : suits.map(level => ({ ...level, across: [] })), selected, words, handles };
        let drawing = drawFront(design(), what);
        // The letters are at least 12 pixels, also on a phone
        const { clientWidth, clientHeight } = svg.parentElement, least = 12 * Math.max(drawing.box[2] / clientWidth, drawing.box[3] / clientHeight);
        if (least > 3.2 && Number.isFinite(least))
            drawing = drawFront(design(), { ...what, least: Math.min(9, least * 1.05) });
        box = drawing.box;
        svg.setAttribute("viewBox", box.join(" "));
        svg.innerHTML = drawing.markup;
        for (const part of svg.querySelectorAll("[data-id]")) {
            part.setAttribute("tabindex", "0");
            part.setAttribute("role", "button");
            const level = suits.find(({ id }) => id === part.dataset.id);
            part.setAttribute("aria-label", level && design().lights.length ? `${nameOf(level.id)}, ${small(mostOf(level))}` : nameOf(part.dataset.id));
            part.setAttribute("aria-pressed", part.dataset.id === selected);
        }
        if (active)
            svg.querySelector(`[data-id="${active}"]`)?.focus({ preventScroll: true });
    }

    // The drawing in 3D is large, so it is only fetched when it is looked at
    async function startModel() {
        if (starting !== null)
            return starting;
        $("loading").hidden = false;
        starting = (async () => {
            try {
                const { open3d } = await import("./view-3d.js");
                if (gone)
                    return;
                model3d = open3d($("model"), design(), modelOptions());
                if (look !== "sizes")
                    model3d.update(design(), modelOptions());
            } catch (error) {
                if (gone)
                    return;
                console.warn("The cabinet can't be drawn in 3D", error);
                for (const name of ["model", "real"])
                    root.querySelector(`[name="cp-look"][value="${name}"]`).disabled = true;
                $("noModel").hidden = false;
                setLook("sizes");
            } finally {
                $("loading").hidden = true;
            }
        })();
        return starting;
    }

    function setLook(to) {
        look = to;
        root.querySelector(`[name="cp-look"][value="${to}"]`).checked = true;
        $("showLight").setAttribute("aria-pressed", lit[look] ?? true);
        show();
    }

    // --- The boxes and lists ---

    const option = (value, name, chosen) => `<option value="${escape(value)}"${chosen ? " selected" : ""}>${escape(name)}</option>`;
    const choice = (name, act, options) => `<label class="cp-field${act === "spot" || act === "fanSpot" ? " cp-grow" : ""}">${escape(name)}<select class="form-select" data-act="${act}">${options}</select></label>`;
    const number = (name, act, value, more = "") => `<label class="cp-field cp-number">${escape(name)}<input class="form-control" type="number" inputmode="decimal" step="any" min="0" data-act="${act}" value="${value ?? ""}" ${more}></label>`;
    const measure = (name, act, cm) => number(`${name} (${inches ? "in" : "cm"})`, act, shown(cm));
    const taking = id => `<button type="button" class="btn btn-link cp-remove" data-act="remove" aria-label="${escape(fill(text.removeThis, small(nameOf(id))))}">${escape(text.remove)}</button>`;

    // A row that opens. Only the picked one is open, so the list stays short and follows the drawing.
    function row(id, name, about, inner, swatch = "") {
        const open = id === selected;
        return `<li class="cp-row${open ? " cp-open" : ""}" data-row="${id}"><button type="button" class="cp-head" data-act="open" aria-expanded="${open}">`
            + `${swatch}<span><b>${escape(name)}</b><span>${escape(about)}</span></span>${icon("down")}</button>${open ? `<div class="cp-inner">${inner()}</div>` : ""}</li>`;
    }

    const swatch = level => design().lights.length ? `<i class="cp-swatch" style="background:var(--light-${level.most})"></i>` : "";
    function lightLines(level) {
        if (!design().lights.length)
            return `<p class="cp-quiet">${escape(text.noLampsYet)}</p>`;
        const says = [level.most ? fill(text.suited, small(text[`suits${level.most}`])) : text.needsDaylight], more = DAY_STARTS[1] / level.mean;
        // Cuttings are what most people have a cabinet for, so it says how far there is to them
        if (level.most < 2 && more > 1.1)
            says.push(more > 9.5 ? text.moreFar : fill(text.moreLight, numbers.format(Math.max(1.5, Math.round(more * 2) / 2))));
        return `<p class="cp-light">${escape(spreadOf(level))}</p><p class="cp-quiet">${escape(says.join(" "))}</p>`;
    }
    const aboutLevel = level => [fill(text.roomFor, length(level.free)), ...(design().lights.length ? [shortOf(level)] : [])].join(" · ");

    function shelfRows() {
        return suits.map(level => {
            if (level.id === null)
                return `<li class="cp-row cp-open"><div class="cp-head">${swatch(level)}<span><b>${escape(text.floor)}</b><span>${escape(fill(text.roomFor, length(level.free)))}</span></span></div>`
                    + `<div class="cp-inner">${lightLines(level)}</div></li>`;
            const shelf = find(design(), "shelf", level.id), [low, high] = shelfRange(design(), level.id);
            return row(level.id, nameOf(level.id), aboutLevel(level), () => `${lightLines(level)}<div class="cp-height"><label for="cp-z">${escape(text.shelfHeight)}</label>`
                + `<div><button type="button" class="btn btn-outline-primary" data-act="lower" aria-label="${escape(text.lower)}">${icon("minus")}</button>`
                + `<input type="range" id="cp-z" min="${low}" max="${high}" step="${inches ? INCH / 4 : 1}" value="${shelf.z}" data-act="slide" aria-valuetext="${length(shelf.z)}">`
                + `<button type="button" class="btn btn-outline-primary" data-act="higher" aria-label="${escape(text.higher)}">${icon("plus")}</button><output>${length(shelf.z)}</output></div></div>`
                + `<div class="cp-fields">${choice(text.shelfKind, "shelfKind", kindOptions(shelf.kind))}${measure(text.gapBack, "gapBack", shelf.gapBack)}${measure(text.gapFront, "gapFront", shelf.gapFront)}</div>${taking(level.id)}`, swatch(level));
        }).join("");
    }
    // A kind from a newer version is kept until another is chosen
    const kindOptions = kind => Object.keys(SHELF_KINDS).map(id => option(id, text[`kind${upper(id)}`], id === kind)).join("") + (Object.hasOwn(SHELF_KINDS, kind) ? "" : option(kind, kind, true));

    const lampName = (id, lamp) => id === null ? text.ordinary : models.lamps.get(id)?.name
        ?? (id.startsWith("panel") ? `${text.panel} ${size(lamp.length)} × ${length(lamp.width)}` : text[id]);
    const lampOptions = now => `<optgroup label="${escape(text.ordinary)}">${Object.entries(LAMPS).map(([id, lamp]) => option(id, lampName(id, lamp), id === now)).join("")}</optgroup>`
        + (models.lamps.size ? `<optgroup label="${escape(text.models)}">${[...models.lamps.values()].map(lamp => option(lamp.id, lamp.name, lamp.id === now)).join("")}</optgroup>` : "")
        + (now === null ? option("", text.ownPlace, true) : "");

    function lampRows() {
        return design().lights.map(lamp => {
            const spot = spotOf(design(), lamp), which = lampOf(lamp, models.lamps), upright = lamp.along === "z";
            const spots = ["top", ...levels(design()).filter(id => id !== null), ...CORNERS];
            return row(lamp.id, nameOf(lamp.id), [spotName(spot), length(lamp.length), ...(lamp.watts === null ? [] : [`${whole.format(lamp.watts)}\u00a0W`])].join(" · "), () =>
                `<div class="cp-fields">${choice(text.place, "spot", spots.map(id => option(id, spotName(id), id === spot)).join("") + (spot === null ? option("", spotName(null), true) : ""))}`
                + `${choice(text.lampKind, "lamp", lampOptions(which))}`
                + (which === null || LAMPS[which]?.wattsPerCm ? measure(text.lampLength, "lampLength", lamp.length) : "")
                + `${number(text.watts, "watts", lamp.watts, `max="1000"`)}</div>`
                + `<details class="cp-exact"${exact ? " open" : ""}><summary>${escape(text.exact)}</summary><div class="cp-fields">${measure(text.fromLeft, "x", lamp.x)}${measure(text.fromFront, "y", lamp.y)}`
                + (lamp.mount === "under" ? measure(text.hangsDown, "drop", lamp.drop) : measure(text.fromFloor, "z", lamp.z))
                + `<button type="button" class="btn btn-outline-primary" data-act="turn">${escape(text.turnLamp)}</button></div>`
                + `<div class="cp-fields">${number(text.output, "ppf", lamp.ppf)}</div><p class="cp-quiet">${escape(text.outputHow)}</p></details>${taking(lamp.id)}`);
        }).join("");
    }
    let exact = false;

    // How close the leaves must be to the picked lamp, or to the first one
    function reachRows() {
        const lamp = find(design(), "light", selected) ?? design().lights[0], reach = lamp === undefined ? null : lampReach(design(), lamp.id);
        $("reachBox").hidden = reach === null;
        if (reach === null)
            return;
        $("reachLamp").textContent = [nameOf(lamp.id), length(lamp.length), ...(lamp.watts === null ? [] : [`${whole.format(lamp.watts)}\u00a0W`]), fill(text.hoursADay, lamp.hours)].join(" · ");
        put($("reach"), reach.map((far, i) => `<li><i class="cp-swatch" style="background:var(--light-${i + 1})"></i><span><b>${escape(text[`suits${i + 1}`])}</b>`
            + `<span>${escape(far === null ? text.reachTooWeak : far === Infinity ? text.reachAll : fill(text.reachUpTo, length(far)))}</span></span></li>`).join(""));
    }

    function fanRows() {
        return design().fans.map(fan => {
            const spot = fanSpot(design(), fan), sizes = [...new Set([...FAN_SIZES, fan.size])].sort((a, b) => a - b);
            return row(fan.id, nameOf(fan.id), fanSpotName(spot), () => `<div class="cp-fields">${choice(text.place, "fanSpot", FAN_SPOTS.map(id => option(id, fanSpotName(id), id === spot)).join(""))}`
                + `${choice(text.fanSize, "fanSize", sizes.map(cm => option(cm, length(cm), cm === fan.size)).join(""))}${number(text.watts, "watts", fan.watts, `max="1000"`)}</div>${taking(fan.id)}`);
        }).join("");
    }

    // The lines of the check, with the same line for several parts shown once
    function checkRows() {
        const groups = new Map();
        let important = 0;
        for (const line of check(design(), field)) {
            const key = camel(line.code);
            // A line about something this page doesn't show yet, like a plant in a link, has no text
            if (text[key] === undefined)
                continue;
            important += line.level === "stop" && !groups.has(key) ? 1 : 0;
            const group = groups.get(key) ?? { ...line, names: [] }, id = line.about.shelf ?? line.about.light;
            groups.set(key, { ...group, names: id ? [...group.names, nameOf(id)] : group.names });
        }
        // Only what can go wrong is counted. The rest is good to know and is always there.
        $("checkCount").innerHTML = important ? `${important}<span class="visually-hidden"> ${escape(small(text.levelStop))}</span>` : "";
        return [...groups].map(([key, { level, names, values }]) => {
            const why = key === "lightTooLong" ? fill(text[`${key}Why`], length(values.length), length(values.room)) : text[`${key}Why`];
            // All of them, so there is no need to say which
            const many = key.startsWith("shelf") || key.startsWith("airShelf") ? design().shelves.length : design().lights.length;
            return `<li class="cp-check cp-${level}"><span class="cp-level">${escape(text[`level${upper(level)}`])}</span><h2>${escape(text[key])}</h2>`
                + `${names.length && names.length < Math.max(2, many) ? `<p class="cp-which">${escape([...new Set(names)].join(", "))}</p>` : ""}<p>${escape(why)}</p></li>`;
        }).join("");
    }

    // Puts new rows in a list and keeps the place of whoever is using it
    function put(list, markup) {
        const at = document.activeElement, inside = list.contains(at), row = inside ? at.closest("[data-row]")?.dataset.row : null;
        list.innerHTML = markup;
        if (inside)
            list.querySelector(`${row ? `[data-row="${row}"] ` : ""}[data-act="${at.dataset.act}"]`)?.focus({ preventScroll: true });
    }

    // What each shelf gets, which is what most people want to know. It is read out when it has changed.
    let told = null;
    function levelRows() {
        const lamps = design().lights.length > 0, name = level => level.id === null ? text.floor : nameOf(level.id);
        $("answer").hidden = !lamps;
        $("fixLight").hidden = hasLampOnEach(design()) || !suits.some(level => level.most === 0);
        const list = $("levels"), at = list.contains(document.activeElement) ? document.activeElement.dataset.level : null;
        list.innerHTML = lamps ? suits.map(level => `<li><button type="button" class="btn" data-level="${escape(level.id ?? "")}">${swatch(level)}`
            + `<span><b>${escape(name(level))}</b><span>${escape(mostOf(level))}</span></span></button></li>`).join("") : "";
        if (at !== null)
            list.querySelector(`[data-level="${at}"]`)?.focus({ preventScroll: true });
        const now = lamps ? suits.map(level => `${name(level)}: ${small(mostOf(level))}`).join(". ") : text.noLight;
        if (told !== null && told !== now)
            say([waiting, now].filter(Boolean).join(". "));
        told = now;
    }

    function lists() {
        levelRows();
        put($("shelves"), shelfRows());
        put($("lamps"), lampRows());
        reachRows();
        put($("fans"), fanRows());
        put($("checks"), checkRows() || `<li class="cp-check"><p>${escape(text.checkNone)}</p></li>`);
        const { shelves, lights, fans } = design();
        $("noLamps").hidden = lights.length > 0;
        $("noFans").hidden = fans.length > 0;
        $("spread").disabled = !shelves.length;
        $("onEachShelf").textContent = text.onEachShelf;
        $("hoursRow").hidden = !lights.length;
        const hours = clamp(lights[0]?.hours ?? 14, ...HOURS);
        $("hours").value = hours;
        hoursText(hours);
        const { kwhMonth, costMonth } = power(design(), price);
        $("power").textContent = fill(text.power, (kwhMonth < 10 ? numbers : whole).format(kwhMonth));
        $("cost").textContent = costMonth === null ? "" : fill(text.cost, (costMonth < 10 ? numbers : whole).format(costMonth));
    }

    function hoursText(hours) {
        $("hoursOut").textContent = fill(text.hours, hours);
        $("hours").setAttribute("aria-valuetext", fill(text.hours, hours));
    }

    // The boxes in the first tab are on the page all the time, so what someone is typing isn't touched
    function fields() {
        const { cabinet, name } = design(), set = (part, value) => { if (document.activeElement !== $(part) || $(part).matches("select")) $(part).value = value; };
        set("which", models.cabinets.has(cabinet.model) ? cabinet.model : "");
        for (const [side, part] of [["w", "W"], ["d", "D"], ["h", "H"]]) {
            set(`outside${part}`, shown(cabinet.outside[side]));
            set(`inside${part}`, shown(cabinet.inside[side]));
        }
        $("knowInside").checked = cabinet.measured;
        $("insideBoxes").hidden = !cabinet.measured;
        $("unit").value = inches ? "in" : "cm";
        const finish = finishOf(cabinet);
        for (const choice of root.querySelectorAll('[name="cp-finish"]'))
            choice.checked = choice.value === finish;
        const known = FINISHES.find(one => one.id === finish) ?? FINISHES.find(one => one.material === cabinet.material);
        $("color").value = cabinet.color ?? known?.color ?? "#aaa9a1";
        $("ownColor").classList.toggle("cp-chosen", finish === null);
        set("back", cabinet.glass.includes("back") ? "glass" : BACKS.includes(cabinet.back) ? cabinet.back : "other");
        for (const side of root.querySelectorAll('[name="cp-glass"]'))
            side.checked = cabinet.glass.includes(side.value);
        set("doors", String(Math.min(4, cabinet.doors)));
        set("legs", shown(cabinet.legs));
        set("name", name);
        $("openDoors").hidden = cabinet.doors === 0;
        $("openDoors").setAttribute("aria-pressed", doors);
        $("showLight").disabled = !design().lights.length;
        $("undo").disabled = !history.past.length;
        $("redo").disabled = !history.next.length;
    }

    // --- Changes ---

    // The lists wait for the finger or the mouse to let go. A box that is left by pressing a button would otherwise
    // take the button away before it is pressed.
    let full = false, pressed = false;
    function show(moving = false) {
        full ||= !moving;
        cancelAnimationFrame(queued);
        queued = requestAnimationFrame(() => {
            queued = 0;
            light(!full);
            draw();
            if (!full || pressed)
                return;
            full = false;
            fields();
            lists();
            clearTimeout(later);
            later = setTimeout(() => void remember(), 250);
        });
    }

    on(root, "pointerdown", () => pressed = true, { capture: true });
    for (const name of ["pointerup", "pointercancel"])
        on(window, name, () => setTimeout(() => { pressed = false; if (full && !gone) show(); }));

    // name joins changes in a row to one step back, like all of a drag
    function change(next, name = null, moving = false) {
        // A shelf that can't go higher gives a design like the one before, and that is no step to undo
        if (next === design() || JSON.stringify(next) === JSON.stringify(design()))
            return moving || show();
        touched = true;
        history = record(history, next, name);
        if (selected !== null && kindOf(selected) === null)
            selected = null;
        show(moving);
    }

    let waiting = "";
    function say(words) {
        clearTimeout(reader);
        waiting = words;
        reader = setTimeout(() => { $("live").textContent = words; waiting = ""; }, 500);
    }

    function openTab(name, focus = false) {
        tab = name;
        for (const button of root.querySelectorAll("[data-tab]")) {
            const mine = button.dataset.tab === name;
            button.setAttribute("aria-selected", mine);
            button.tabIndex = mine ? 0 : -1;
            $(`panel-${button.dataset.tab}`).hidden = !mine;
            if (mine && focus)
                button.focus();
        }
    }

    // A part that is picked in the drawing opens where it can be changed
    function pick(id) {
        const kind = id === null ? null : kindOf(id);
        selected = id === selected || kind === null ? null : id;
        if (selected !== null) {
            openTab(PARTS[kind]);
            say(nameOf(selected));
        }
        show();
        if (selected !== null)
            requestAnimationFrame(() => requestAnimationFrame(() => {
                const row = root.querySelector(`[data-row="${selected}"]`), view = root.querySelector(".cp-view").getBoundingClientRect(), at = row?.getBoundingClientRect();
                // Only when it is hidden under the drawing or below the screen
                if (at && (at.top < (view.right <= at.left ? 0 : view.bottom) || at.top > innerHeight - 160))
                    row.scrollIntoView({ block: "start", behavior: matchMedia("(prefers-reduced-motion: reduce)").matches ? "auto" : "smooth" });
            }));
    }

    const tabs = [...root.querySelectorAll("[data-tab]")];
    for (const button of tabs) {
        on(button, "click", () => openTab(button.dataset.tab));
        on(button, "keydown", event => {
            const step = { ArrowRight: 1, ArrowLeft: -1 }[event.key], to = event.key === "Home" ? 0 : event.key === "End" ? tabs.length - 1
                : step ? (tabs.indexOf(button) + step + tabs.length) % tabs.length : null;
            if (to === null)
                return;
            event.preventDefault();
            openTab(tabs[to].dataset.tab, true);
        });
    }

    // The cabinet
    const changeCabinet = more => change(setCabinet(design(), { ...design().cabinet, ...more }));
    on($("which"), "change", event => change(chooseCabinet(design(), models.cabinets.get(event.target.value) ?? null)));
    for (const [side, part] of [["w", "W"], ["d", "D"], ["h", "H"]]) for (const [where, act] of [["outside", resize], ["inside", resizeInside]])
        on($(where + part), "change", event => {
            const cm = typed(event.target), most = where === "inside" ? design().cabinet.outside[side] : 400;
            if (cm >= 5)
                change(act(design(), { [side]: Math.min(cm, most) }));
            // A number out of reach goes back to the last one that worked
            event.target.value = shown(design().cabinet[where][side]);
        });
    on($("knowInside"), "change", event => changeCabinet({ measured: event.target.checked }));
    on($("unit"), "change", event => { inches = event.target.value === "in"; show(); });
    for (const one of root.querySelectorAll('[name="cp-finish"]'))
        on(one, "change", () => {
            const { material, color } = FINISHES.find(finish => finish.id === one.value), { cabinet } = design();
            // The back follows as long as it was the same as the rest
            changeCabinet({ material, color, back: cabinet.back === cabinet.material && BACKS.includes(material) ? material : cabinet.back });
        });
    on($("color"), "input", event => change(tidyDesign({ ...design(), cabinet: { ...design().cabinet, color: event.target.value } }), "color", true));
    on($("color"), "change", () => { history = settle(history); show(); });
    on($("back"), "change", event => {
        const back = event.target.value, glass = setGlass(design(), "back", back === "glass");
        change(setCabinet(glass, { ...glass.cabinet, back: back === "glass" ? design().cabinet.back : back }));
    });
    for (const side of root.querySelectorAll('[name="cp-glass"]'))
        on(side, "change", () => change(setGlass(design(), side.value, side.checked)));
    on($("doors"), "change", event => changeCabinet({ doors: Number(event.target.value) }));
    on($("legs"), "change", event => {
        const cm = typed(event.target);
        if (cm >= 0) {
            // The legs are a part of the outside height, so the cabinet gets that much higher or lower
            const { cabinet } = design(), legs = Math.min(cm, 100);
            change(setCabinet(design(), { ...cabinet, legs, outside: { ...cabinet.outside, h: Math.min(400, Math.max(cabinet.inside.h, cabinet.outside.h - cabinet.legs + legs)) } }));
        }
        event.target.value = shown(design().cabinet.legs);
    });
    on($("startOver"), "click", () => { selected = null; change(firstDesign()); });

    // Everything in the lists. Each control says what it does, and the row it is in says to what.
    const rowOf = target => target.closest("[data-row]")?.dataset.row ?? null;
    const step = () => inches ? INCH / 2 : 1;
    function takeAway(id) {
        const name = nameOf(id);
        change(remove(design(), kindOf(id), id));
        say(`${text.remove}: ${name}`);
    }

    const acts = {
        open: id => { selected = selected === id ? null : id; show(); },
        remove: id => {
            const list = root.querySelector(`[data-row="${id}"]`).parentElement;
            takeAway(id);
            // The button is gone, so the keyboard goes on from the list
            requestAnimationFrame(() => requestAnimationFrame(() => (list.querySelector("button") ?? $(`panel-${tab}`).querySelector("button"))?.focus({ preventScroll: true })));
        },
        lower: id => change(moveShelf(design(), id, find(design(), "shelf", id).z - step())),
        higher: id => change(moveShelf(design(), id, find(design(), "shelf", id).z + step())),
        turn: id => change(turn(design(), "light", id))
    };
    const sets = {
        slide: id => { history = settle(history); show(); },
        shelfKind: (id, value) => change(update(design(), "shelf", id, { kind: value, thick: SHELF_KINDS[value] ?? find(design(), "shelf", id).thick })),
        spot: (id, value) => value && change(putLamp(design(), id, value)),
        lamp: (id, value) => change(chooseLamp(design(), id, value, models.lamps)),
        fanSpot: (id, value) => change(putFan(design(), id, value)),
        fanSize: (id, value) => { const fan = find(design(), "fan", id); change(putFan(update(design(), "fan", id, { size: Number(value) }), id, fanSpot(design(), fan))); }
    };
    // Boxes with a number: the field, whether it is a length, and whether it can be left empty
    const boxes = { gapBack: [true], gapFront: [true], lampLength: [true], x: [true], y: [true], z: [true], drop: [true], watts: [false, true], ppf: [false, true] };

    for (const name of ["shelves", "lamps", "fans"]) {
        on($(name), "click", event => {
            const button = event.target.closest("button[data-act]");
            if (button)
                acts[button.dataset.act]?.(rowOf(button));
        });
        on($(name), "change", event => {
            const { act } = event.target.dataset, id = rowOf(event.target);
            if (sets[act])
                return sets[act](id, event.target.value);
            const [isLength, canBeEmpty] = boxes[act] ?? [];
            if (isLength === undefined)
                return;
            const value = isLength ? typed(event.target) : event.target.value.trim() === "" ? null : event.target.valueAsNumber;
            if ((value === null && canBeEmpty) || value >= (act === "lampLength" ? 2 : 0))
                change(act === "lampLength" ? setLampLength(design(), id, value) : update(design(), kindOf(id), id, { [act]: value }));
            else
                show();
        });
    }
    on($("lamps"), "toggle", event => { exact = event.target.open; }, { capture: true });
    on($("shelves"), "input", event => {
        if (event.target.dataset.act !== "slide")
            return;
        const id = rowOf(event.target);
        change(moveShelf(design(), id, event.target.valueAsNumber), `slide ${id}`, true);
        const at = length(find(design(), "shelf", id).z);
        event.target.setAttribute("aria-valuetext", at);
        event.target.closest(".cp-height").querySelector("output").textContent = at;
    });

    const added = ({ design: next, id }) => { if (id !== null) selected = id; change(next); };
    on($("addShelf"), "click", () => added(addShelf(design())));
    on($("spread"), "click", () => change(spreadShelves(design())));
    // The first place without a lamp
    on($("addLamp"), "click", () => {
        const taken = design().lights.map(lamp => spotOf(design(), lamp)), free = ["top", ...levels(design()).filter(id => id !== null), ...CORNERS].find(spot => !taken.includes(spot));
        added(addLamp(design(), free ?? "top"));
    });
    for (const name of ["onEachShelf", "fixLight"])
        on($(name), "click", () => { selected = null; change(lampOnEachShelf(design())); });
    on($("levels"), "click", event => {
        const button = event.target.closest("[data-level]");
        if (button === null)
            return;
        openTab("shelves");
        if (button.dataset.level !== "" && button.dataset.level !== selected)
            pick(button.dataset.level);
    });
    on($("inCorners"), "click", () => { selected = null; change(lampsInCorners(design())); });
    on($("hours"), "input", event => {
        const hours = event.target.valueAsNumber;
        hoursText(hours);
        change({ ...design(), lights: design().lights.map(lamp => ({ ...lamp, hours })) }, "hours", true);
    });
    on($("hours"), "change", () => { history = settle(history); show(); });
    on($("addFan"), "click", () => {
        const taken = design().fans.map(fan => fanSpot(design(), fan));
        added(addFan(design(), FAN_SPOTS.find(spot => !taken.includes(spot)) ?? "bottom"));
    });
    on($("price"), "input", event => { price = event.target.valueAsNumber >= 0 ? event.target.valueAsNumber : null; lists(); });

    // The drawing
    for (const one of root.querySelectorAll('[name="cp-look"]'))
        on(one, "change", () => setLook(one.value));
    on($("turnLeft"), "click", () => model3d?.turn(-20));
    on($("turnRight"), "click", () => model3d?.turn(20));
    on($("openDoors"), "click", () => { doors = !doors; show(); });
    on($("showLight"), "click", () => { lit[look] = !lit[look]; setLook(look); });
    const back = way => { if (way(history) === history) return; history = way(history); touched = true; if (selected !== null && kindOf(selected) === null) selected = null; show(); };
    on($("undo"), "click", () => back(undo));
    on($("redo"), "click", () => back(redo));
    on(root, "keydown", event => {
        if (!(event.ctrlKey || event.metaKey) || event.altKey || event.target.matches('input:not([type="range"], [type="radio"], [type="checkbox"])'))
            return;
        const key = event.key.toLowerCase();
        if (key !== "z" && key !== "y")
            return;
        event.preventDefault();
        back(key === "y" || event.shiftKey ? redo : undo);
    });

    // In the drawing with sizes a part can be pulled, or moved with the arrow keys
    const front = $("front"), partOf = target => target.closest?.("[data-id]")?.dataset.id ?? null;
    const perPixel = () => { const { width, height } = front.getBoundingClientRect(); return Math.max(box[2] / width, box[3] / height); };
    function shift(id, from, dx, dz, name) {
        const kind = kindOf(id);
        if (kind === "shelf")
            return change(moveShelf(from, id, Math.round(find(from, "shelf", id).z + dz)), name, name !== null);
        const lamp = kind === "light" && find(from, "light", id);
        change(move(from, kind, id, { dx, dz: lamp && lamp.mount === "under" ? 0 : dz }, 1), name, name !== null);
    }
    on(front, "pointerdown", event => {
        const id = partOf(event.target);
        if (id === null || !event.isPrimary || event.button !== 0)
            return;
        hold = { id, x: event.clientX, y: event.clientY, from: design(), moved: false };
        front.setPointerCapture(event.pointerId);
        event.preventDefault();
    });
    // A finger on a part moves it, and a finger anywhere else scrolls the page
    on(front, "touchstart", event => partOf(event.target) !== null && event.preventDefault(), { passive: false });
    on(front, "pointermove", event => {
        if (hold === null)
            return;
        const dx = event.clientX - hold.x, dy = event.clientY - hold.y;
        hold.moved ||= Math.hypot(dx, dy) > 5;
        if (hold.moved)
            shift(hold.id, hold.from, dx * perPixel(), -dy * perPixel(), `pull ${hold.id}`);
    });
    const letGo = event => {
        if (hold === null)
            return;
        const { id, moved } = hold;
        hold = null;
        history = settle(history);
        if (moved)
            show();
        else if (event.type === "pointerup")
            pick(id);
    };
    on(front, "pointerup", letGo);
    on(front, "pointercancel", letGo);
    // A screen reader presses without a finger or a mouse, which comes as a click with no count
    on(front, "click", event => { if (event.detail === 0 && partOf(event.target) !== null) pick(partOf(event.target)); });
    on(front, "keydown", event => {
        const id = partOf(event.target), way = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, 1], ArrowDown: [0, -1] }[event.key];
        const press = event.key === "Enter" || event.key === " ";
        if (id === null || (way === undefined && !press && event.key !== "Delete"))
            return;
        event.preventDefault();
        event.stopPropagation();
        if (event.key === "Delete") {
            takeAway(id);
            // The part is gone, so the keyboard goes on from another one
            requestAnimationFrame(() => requestAnimationFrame(() => (front.querySelector("[data-id][tabindex]") ?? $("undo")).focus({ preventScroll: true })));
            return;
        }
        if (press)
            return pick(id);
        const far = event.shiftKey ? 5 : 1;
        shift(id, design(), way[0] * far, way[1] * far, null);
        const now = find(design(), kindOf(id), id);
        say(`${nameOf(id)}, ${length(now.z)}`);
    });

    // --- The link, and what this browser keeps ---

    // place is where changes are kept: someone's own cabinet, or their copy of one from a link. openings counts the
    // cabinets that have been opened, so a slow step for one of them never writes over the next.
    let address = "", touched = false, place = "own", openings = 0;
    async function remember() {
        // A page nobody has touched keeps its plain address
        if (!touched)
            return;
        const at = place, opened = openings, link = await toLink(design());
        if (opened === openings && `#${link}` === address)
            return;
        keep(at, link);
        // Another cabinet can have been opened in the meantime, and then the address is its
        if (gone || opened !== openings)
            return;
        address = `#${link}`;
        notices();
        window.history.replaceState(window.history.state, "", location.pathname + location.search + address);
        for (const other of document.querySelectorAll(".static-page .language-links a, .static-page .language-suggest a"))
            other.hash = address;
    }

    // Whichever of the two is open, the other one can be opened
    function notices() {
        const { own, copy } = kept();
        $("foreign").hidden = place === "own" || own === null;
        $("hasCopy").hidden = place === "copy" || copy === null || own === null;
    }

    const note = words => { $("note").textContent = words; clearTimeout(noted); noted = setTimeout(() => $("note").textContent = "", 6000); };
    on($("name"), "change", event => change(tidyDesign({ ...design(), name: event.target.value })));
    on($("copy"), "click", async () => {
        // The address gets the link too, for whoever can't copy
        touched = true;
        const link = toLink(design()).then(packed => `${location.origin}${location.pathname}#${packed}`);
        void remember();
        try {
            // Safari only copies when it is asked at once, and then waits for the text
            await navigator.clipboard.write([new ClipboardItem({ "text/plain": link.then(address => new Blob([address], { type: "text/plain" })) })])
                .catch(async () => navigator.clipboard.writeText(await link));
            note(text.copied);
        } catch {
            note(text.copyFailed);
        }
    });
    on($("save"), "click", async () => {
        try {
            const { picture } = await import("./cabinet-picture.js"), before = selected;
            if (look !== "sizes")
                await startModel();
            selected = null;
            light(false);
            draw();
            if (look === "sizes")
                drawSizes(false);
            const { cabinet } = design(), { w, d, h } = cabinet.outside;
            const blob = await picture({
                root, drawing: look === "sizes" ? front : await model3d.picture(), title: design().name || text.pageTitle,
                line: [`${size(w)} × ${size(d)} × ${length(h)}`, ...(design().lights.length ? [fill(text.hoursADay, design().lights[0].hours)] : [])].join(" · "),
                rows: suits.map(level => ({ band: design().lights.length ? level.most : null, name: level.id === null ? text.floor : nameOf(level.id), about: aboutLevel(level) })),
                foot: `${design().lights.length ? `${text.rough} ` : ""}stikling.app/cabinet`
            });
            selected = before;
            show();
            const link = Object.assign(document.createElement("a"), { href: URL.createObjectURL(blob), download: text.fileName });
            link.click();
            setTimeout(() => URL.revokeObjectURL(link.href), 10000);
            note(text.saved);
        } catch (error) {
            console.warn("The cabinet couldn't be saved as a picture", error);
            note(text.saveFailed);
        }
    });

    function start(next) {
        openings++;
        notices();
        history = startHistory(next);
        selected = null;
        $("newer").hidden = !isNewer(next);
        show();
    }

    async function open(hash) {
        const saved = remember(), mine = ++openings;
        await saved;
        const linked = await fromLink(hash), links = kept();
        if (gone || mine !== openings)
            return;
        const isLink = /^#(cabinet|plain)=/.test(hash);
        $("badLink").hidden = !isLink || linked !== null;
        if (linked !== null) {
            address = hash;
            touched = false;
            place = placeOf(hash, links);
            start(linked);
        } else
            await openKept(links.last);
    }

    async function openKept(which) {
        const next = await fromLink(kept()[which] ?? "");
        if (gone || next === null)
            return false;
        place = which;
        touched = false;
        start(next);
        return true;
    }
    const swap = which => async () => {
        await remember();
        if (!await openKept(which))
            return;
        // It is the one to open next time too, and the address follows
        touched = true;
        // The button is gone with its line, so the keyboard goes on from the other one
        (["openOwn", "openCopy"].map($).find(button => button.offsetParent !== null) ?? root.querySelector(`[data-tab="${tab}"]`)).focus({ preventScroll: true });
    };
    on($("openOwn"), "click", swap("own"));
    on($("openCopy"), "click", swap("copy"));

    // --- Start ---

    openTab("cabinet");
    light(false);
    fields();
    lists();
    root.classList.add("cp-ready");
    void open(location.hash).then(() => gone || draw());
    // The models come after the page, so a slow line never holds the drawing back
    fetch(new URL("../../data/cabinets.json", import.meta.url), { signal: stop.signal }).then(answer => answer.json()).then(data => {
        models = readCatalogue(data);
        $("cabinetModels").replaceChildren(...data.cabinets.map(cabinet => new Option(cabinet.name, cabinet.id)));
        $("cabinetModels").hidden = false;
        show();
    }).catch(error => stop.signal.aborted || console.warn("The models couldn't be fetched", error));

    on(window, "hashchange", () => { if (location.hash !== address) void open(location.hash); });
    // Someone who leaves right after a change still finds it again
    on(document, "visibilitychange", () => document.visibilityState === "hidden" && void remember());
    const themes = new MutationObserver(() => show()), sizes = new ResizeObserver(() => look === "sizes" && requestAnimationFrame(() => gone || draw()));
    sizes.observe($("stage"));
    themes.observe(document.documentElement, { attributes: true, attributeFilter: ["data-bs-theme", "data-contrast"] });

    return {
        dispose() {
            void remember();
            gone = true;
            stop.abort();
            themes.disconnect();
            sizes.disconnect();
            for (const timer of [later, reader, noted])
                clearTimeout(timer);
            cancelAnimationFrame(queued);
            model3d?.dispose();
        }
    };
}
