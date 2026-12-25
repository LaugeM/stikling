// Tells the tabs open on the same collection which stores have changed, so none of them goes on using records
// it holds in memory after another one wrote to them. IndexedDbReadCache is the only caller.

import { nameOf, openDatabaseName } from "./db.js";

// Said instead of a store's name when the whole copy is removed
const REMOVED = "*removed";

let cache = null;
let channel = null;
let name = null;

function drop(store) {
    cache?.invokeMethodAsync("OnChangedElsewhere", store ?? null);
}

// A tab that was in the background may have missed a message while the browser had it paused
function shown() {
    if (document.visibilityState === "visible") drop(null);
}

function open() {
    channel?.close();
    channel = null;
    name = `stikling-records-${openDatabaseName()}`;
    channel = new BroadcastChannel(name);
    channel.onmessage = event => {
        if (event.data === REMOVED) cache?.invokeMethodAsync("OnRemovedElsewhere");
        else drop(event.data);
    };
}

// Starts listening. False when the browser has no way to hear the other tabs, and then nothing may be held
export function watch(dotnet) {
    forget();
    try {
        open();
    } catch {
        return false;
    }
    cache = dotnet;
    document.addEventListener("visibilitychange", shown);
    return true;
}

// Something in the store was written here, or in all of them when it is null
export function changed(store) {
    // The main database can open in place of a shared collection that was taken off this device
    if (channel && name !== `stikling-records-${openDatabaseName()}`) open();
    channel?.postMessage(store ?? null);
}

// The records of a copy were removed. It can be another one than this tab has open, and the tabs that have it
// open listen under its name
export function removed(id) {
    const about = `stikling-records-${nameOf(id)}`;
    // This tab's own channel, when it has one with the name, doesn't hear what it says itself
    if (channel && name === about) {
        channel.postMessage(REMOVED);
        return;
    }
    const copy = new BroadcastChannel(about);
    copy.postMessage(REMOVED);
    copy.close();
}

export function forget() {
    document.removeEventListener("visibilitychange", shown);
    channel?.close();
    channel = null;
    cache = null;
}
