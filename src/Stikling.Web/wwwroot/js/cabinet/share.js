// A design as the part of an address after the #. The whole design is in the link, so nothing is sent anywhere, and
// opening one gives a design of your own. It is packed when the browser can, and plain when it can't.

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

/** The design in a link, tidied, or null when there is none that can be read. */
export async function fromLink(hash) {
    const [, name, value] = /^#?(cabinet|plain)=([\w-]+)$/.exec(hash) ?? [];
    if (!name || value.length > LONGEST)
        return null;
    try {
        const bytes = name === "plain" ? toBytes(value) : await through(toBytes(value), new DecompressionStream("deflate-raw"), LARGEST);
        const raw = JSON.parse(new TextDecoder().decode(bytes));
        return typeof raw === "object" && raw !== null && !Array.isArray(raw) ? tidyDesign(raw) : null;
    } catch {
        return null;
    }
}

// --- The cabinet this browser keeps ---

// The last cabinet someone drew, and the one before when it was from a link. It is only the link of each, so what is
// kept is read as carefully as a link from a stranger.
const KEY = "stikling-cabinet";

/** The links that are kept, or none when the browser keeps nothing. */
export function kept() {
    try {
        const { own, before } = JSON.parse(localStorage.getItem(KEY)) ?? {};
        return { own: typeof own === "string" ? own : null, before: typeof before === "string" ? before : null };
    } catch {
        return { own: null, before: null };
    }
}

export function keep(links) {
    try {
        localStorage.setItem(KEY, JSON.stringify(links));
    } catch {
        // A browser that keeps nothing still has the link in the address
    }
}
