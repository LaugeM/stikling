// The browser's moments to sync: the connection coming back, switching back to the app, and
// every few minutes while it is on screen. SyncRunner is the only caller.

import { openDatabaseName } from "./db.js";

const EVERY = 12 * 60 * 1000;

let runner = null;
let timer = null;
let channel = null;

// The bus between tabs open on the same collection: one tab says "synced", the others reload
function bus() {
    if (channel) return channel;
    try {
        channel = new BroadcastChannel(`stikling-${openDatabaseName()}`);
        channel.onmessage = event => {
            if (event.data === "synced") runner?.invokeMethodAsync("OnSyncedElsewhere");
        };
    } catch {
        channel = null;
    }
    return channel;
}

function nudge() {
    if (document.visibilityState === "visible") runner?.invokeMethodAsync("OnBrowserNudge");
}

function connection() {
    runner?.invokeMethodAsync("OnConnectionChanged", navigator.onLine !== false);
    nudge();
}

// The requests for the lock that haven't been given yet, so they can be given up
const waiters = new Set();

// Runs the sync under the Web Lock for this collection, so two tabs on the same collection
// don't sync at once and race on the cursor or double up the rate-limited traffic. Where the
// browser has no locks (Firefox private mode), it runs directly. When it is done, the other
// tabs are told, so what one synced shows in them.
const sessionLock = "stikling-session";

// Signing out or deleting an account changes the main database and can remove every shared
// database. Hold the exclusive lock until the session has ended or the operation has failed.
let release;
export function beginSessionEnd() {
    if (!navigator.locks?.request) return;
    return new Promise((resolve, reject) => {
        navigator.locks.request(sessionLock, () => new Promise(done => {
            release = done;
            resolve();
        })).catch(reject);
    });
}

export function endSessionEnd() {
    release?.();
    release = null;
}

export async function runLocked(dotnet, method) {
    const name = `stikling-sync-${openDatabaseName()}`;
    const waiter = new AbortController();
    let ran = false;
    const work = () => {
        ran = true;
        return dotnet.invokeMethodAsync(method);
    };

    waiters.add(waiter);
    try {
        if (navigator.locks?.request) {
            const signal = waiter.signal;
            await navigator.locks.request(name, { signal }, () =>
                navigator.locks.request(sessionLock, { mode: "shared", signal }, work));
        }
        else await work();
    } catch (error) {
        // Given up while another tab held the lock, which isn't a failure
        if (ran || !waiter.signal.aborted) throw error;
    } finally {
        waiters.delete(waiter);
        if (ran) bus()?.postMessage("synced");
    }
}

// Gives up waiting for the lock, so signing out or a restore never waits on another tab's sync.
// A sync that already has the lock carries on, and is ended from .NET
export function cancelWaiting() {
    for (const waiter of waiters) waiter.abort();
}

export function watch(dotnet) {
    runner = dotnet;
    bus();
    if (timer !== null) return;

    window.addEventListener("online", connection);
    window.addEventListener("offline", connection);
    document.addEventListener("visibilitychange", nudge);
    timer = setInterval(nudge, EVERY);
    runner.invokeMethodAsync("OnConnectionChanged", navigator.onLine !== false);
}

// Clears the files shared to the app through the share target, for signing out and removing
// the data from this device
export async function clearShareInbox() {
    try {
        if (typeof caches !== "undefined") await caches.delete("stikling-share-inbox");
    } catch {
        // A cache that can't be cleared is left as it is
    }
}

export function forget() {
    runner = null;
    if (timer !== null) {
        clearInterval(timer);
        timer = null;
        window.removeEventListener("online", connection);
        window.removeEventListener("offline", connection);
        document.removeEventListener("visibilitychange", nudge);
    }
    if (channel) {
        channel.close();
        channel = null;
    }
}
