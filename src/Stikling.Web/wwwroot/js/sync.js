// The browser's moments to sync: the connection coming back, switching back to the app, and
// every few minutes while it is on screen. SyncRunner is the only caller.

import { openDatabaseName } from "./db.js";

const EVERY = 12 * 60 * 1000;

let runner = null;
let timer = null;
let channel = null;
let sessions = null;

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

// The bus between every tab, whatever it has open: one that ends the session asks the others to stop syncing
function sessionBus() {
    if (sessions) return sessions;
    try {
        sessions = new BroadcastChannel(sessionLock);
        sessions.onmessage = () => runner?.invokeMethodAsync("OnSessionEnding");
    } catch {
        sessions = null;
    }
    return sessions;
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

const sessionLock = "stikling-session";

// How long another tab gets to answer before it is asked to stop syncing again
const ASK_AGAIN = 2000;

// Signing out, deleting an account and removing a copy change or delete the databases other tabs sync. Hold the
// exclusive lock until that is done or has failed. A sync in another tab is asked to stop, so this only waits for
// the step it is in the middle of, not for the rest of its records and photos.
let release;
export async function beginSessionEnd() {
    if (!navigator.locks?.request) return;
    let asking;
    try {
        await new Promise((resolve, reject) => {
            navigator.locks.request(sessionLock, () => new Promise(done => {
                release = done;
                resolve();
            })).catch(reject);

            // After the request, so a tab that starts over waits behind it
            const ask = () => sessionBus()?.postMessage("ending");
            ask();
            asking = setInterval(ask, ASK_AGAIN);
        });
    } finally {
        clearInterval(asking);
    }
}

export function endSessionEnd() {
    release?.();
    release = null;
}

// Runs the sync under the Web Lock for this collection, so two tabs on the same collection
// don't sync at once and race on the cursor or double up the rate-limited traffic. Where the
// browser has no locks (Firefox private mode), it runs directly. When it is done, the other
// tabs are told, so what one synced shows in them.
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

// Gives up this tab's wait for the lock, for a sync another tab is ahead of. One that already has the lock is
// ended from .NET. Signing out then waits for the other tabs too, see beginSessionEnd.
export function cancelWaiting() {
    for (const waiter of waiters) waiter.abort();
}

export function watch(dotnet) {
    runner = dotnet;
    bus();
    sessionBus();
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
    if (sessions) {
        sessions.close();
        sessions = null;
    }
}
