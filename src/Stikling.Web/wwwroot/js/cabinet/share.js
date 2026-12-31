// A design as the part of an address after the #. The whole design is in the link, so nothing is sent anywhere, and
// opening one gives a design of your own. It is packed when the browser can, and plain when it can't.

import { setCabinet } from "./edit.js";
import { tidyDesign } from "./model.js";

// A link longer than this wasn't made here, and neither was a design this large when it is unpacked
const LONGEST = 40000;
const LARGEST = 400000;

const toText = bytes => btoa(Array.from(bytes, byte => String.fromCharCode(byte)).join(""))
    .replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
const toBytes = text => Uint8Array.from(atob(text.replaceAll("-", "+").replaceAll("_", "/")), letter => letter.charCodeAt(0));

// Numbers nobody knows are left out, and the rest get two decimals, which is finer than anyone can build
const short = design => JSON.stringify(design, (_, value) => value === null ? undefined
    : typeof value === "number" ? Math.round(value * 100) / 100 : value);

async function through(bytes, stream, most = Infinity) {
    const reader = new Blob([bytes]).stream().pipeThrough(stream).getReader(), parts = [];
    let size = 0;
    for (;;) {
        const { done, value } = await reader.read();
        if (done)
            return new Uint8Array(await new Blob(parts).arrayBuffer());
        size += value.length;
        if (size > most) {
            await reader.cancel();
            throw new Error("The design is too large");
        }
        parts.push(value);
    }
}

export async function toLink(design) {
    const bytes = new TextEncoder().encode(short(design));
    if (typeof CompressionStream === "undefined")
        return `plain=${toText(bytes)}`;
    return `cabinet=${toText(await through(bytes, new CompressionStream("deflate-raw")))}`;
}

// Someone can have written a link by hand, so what stands outside the cabinet is moved inside as after any other change
function read(raw) {
    const design = tidyDesign(raw);
    return setCabinet(design, design.cabinet);
}

/** The design in a link, tidied, or null when there is none that can be read. */
export async function fromLink(hash) {
    const [, name, value] = /^#?(cabinet|plain)=([\w-]+)$/.exec(hash) ?? [];
    if (!name || value.length > LONGEST)
        return null;
    try {
        const bytes = name === "plain" ? toBytes(value) : await through(toBytes(value), new DecompressionStream("deflate-raw"), LARGEST);
        const raw = JSON.parse(new TextDecoder().decode(bytes));
        return typeof raw === "object" && raw !== null && !Array.isArray(raw) ? read(raw) : null;
    } catch {
        return null;
    }
}

// --- The cabinet this browser keeps ---

// Someone's own cabinet, and their copy of one from a link when they have changed it. A copy never takes the place of
// their own. last says which of them they changed last. It is only the link of each, so what is kept is read as
// carefully as a link from a stranger.
const KEY = "stikling-cabinet";

/** The links that are kept, or none when the browser keeps nothing. */
export function kept() {
    try {
        const { own, copy, last } = JSON.parse(localStorage.getItem(KEY)) ?? {}, link = value => typeof value === "string" ? value : null;
        return { own: link(own), copy: link(copy), last: last === "copy" && link(copy) !== null ? "copy" : "own" };
    } catch {
        return { own: null, copy: null, last: "own" };
    }
}

/** Where the changes of a cabinet from a link are kept. The first cabinet in a browser is someone's own, and so is theirs opened again. */
export const placeOf = (hash, { own }) => own === null || hash === `#${own}` ? "own" : "copy";

export function keep(place, link) {
    try {
        localStorage.setItem(KEY, JSON.stringify({ ...kept(), [place]: link, last: place }));
    } catch {
        // A browser that keeps nothing still has the link in the address
    }
}
