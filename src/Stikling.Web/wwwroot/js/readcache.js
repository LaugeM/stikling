// Tells the tabs open on the same collection which stores have changed, so none of them goes on using records
// it holds in memory after another one wrote to them. IndexedDbReadCache is the only caller.

import { openDatabaseName } from "./db.js";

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
    channel.onmessage = event => drop(event.data);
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

export function forget() {
    document.removeEventListener("visibilitychange", shown);
    channel?.close();
    channel = null;
    cache = null;
}
