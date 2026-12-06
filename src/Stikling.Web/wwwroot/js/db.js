// Thin wrapper around IndexedDB, the browser's built-in database.
// Imported as an ES module from C# (see Services/IndexedDb.cs). Values are plain
// JSON objects with an "id" property as the key.

// The main database. A collection someone is invited into has a database of its own, "stikling-<id>",
// with every store and the same upgrade code below. Which one is open is chosen once, when it is first
// opened, from the id in localStorage (the key DeviceFiles calls "open-collection"). Anything that isn't
// a lower case GUID with dashes means the main one. Switching sets the key and reloads the app.
const MAIN_DB = "stikling";
const OPEN_KEY = "stikling-open-collection";
const GUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const DB_VERSION = 36;

// The stores the first version created. Later versions add theirs in their own
// upgrade block below, so don't add to this list.
const STORES_V1 = ["plants", "propagations", "timeline", "photos", "photoBlobs"];

// Stores that don't hold records. Every other store is synced, so a write to it also goes on
// the change list, the "changes" store, in the same step.
const NOT_RECORDS = new Set(["photoBlobs", "changes", "syncState", "photoUploads", "photoDownloads", "fileBlobs", "fileUploads"]);

let dbPromise;
let openName;

// The name of the database in use. It stays the same for as long as the app runs.
export function openDatabaseName() {
    if (openName) return openName;
    let id = null;
    try {
        id = localStorage.getItem(OPEN_KEY);
    } catch {
        // Blocked storage means the main database
    }
    openName = id && GUID.test(id) ? `${MAIN_DB}-${id}` : MAIN_DB;
    return openName;
}

function openDb() {
    dbPromise ??= openNamed(openDatabaseName()).catch(error => {
        dbPromise = undefined;
        throw error;
    });
    return dbPromise;
}

function openNamed(name) {
    return new Promise((resolve, reject) => {
        const request = indexedDB.open(name, DB_VERSION);

        // Runs when the database is created or DB_VERSION goes up. Each version's changes
        // go in their own "if (event.oldVersion < N)" block, and the blocks run in order:
        // a new device runs all of them, an existing one only the blocks it hasn't yet.
        // Never change an old block, or devices that already ran it won't get the fix.
        request.onupgradeneeded = event => {
            const db = request.result;
            if (event.oldVersion < 1) {
                for (const name of STORES_V1) {
                    if (name === "photoBlobs") db.createObjectStore(name); // key given on put
                    else db.createObjectStore(name, { keyPath: "id" });
                }
            }
            if (event.oldVersion < 2) {
                db.createObjectStore("careLogs", { keyPath: "id" });
            }
            if (event.oldVersion < 3) {
                db.createObjectStore("pestCases", { keyPath: "id" });
                db.createObjectStore("pestTreatments", { keyPath: "id" });
            }
            if (event.oldVersion < 4) {
                db.createObjectStore("pots", { keyPath: "id" });
            }
            if (event.oldVersion < 5) {
                db.createObjectStore("soilMixes", { keyPath: "id" });
            }
            if (event.oldVersion < 6) {
                db.createObjectStore("products", { keyPath: "id" });
            }
            if (event.oldVersion < 7) {
                db.createObjectStore("feeds", { keyPath: "id" });
            }
            if (event.oldVersion < 8) {
                db.createObjectStore("treatmentRecipes", { keyPath: "id" });
            }
            if (event.oldVersion < 9) {
                db.createObjectStore("places", { keyPath: "id" });
            }
            if (event.oldVersion < 10) {
                db.createObjectStore("settings", { keyPath: "id" });
                db.createObjectStore("putOffs", { keyPath: "id" });
            }
            if (event.oldVersion < 11) {
                // Records changed here that the server hasn't had yet, keyed "kind/id"
                db.createObjectStore("changes", { keyPath: "key" });
                // How far this device has got with syncing, under the id "state"
                db.createObjectStore("syncState", { keyPath: "id" });
            }
            if (event.oldVersion < 12) {
                // Photos whose images may not have reached the server, and photos with no thumbnail here yet
                db.createObjectStore("photoUploads", { keyPath: "id" });
                db.createObjectStore("photoDownloads", { keyPath: "id" });
            }
            if (event.oldVersion < 13) {
                db.createObjectStore("growLights", { keyPath: "id" });
            }
            if (event.oldVersion < 14) {
                // What a plant or cutting was given with: who from and the history it came with
                db.createObjectStore("receivedHistories", { keyPath: "id" });
            }
            if (event.oldVersion < 15) {
                // Stretches away or quiet, and the choices behind the plant-sitter sheet
                db.createObjectStore("awayStretches", { keyPath: "id" });
                db.createObjectStore("sitterSheets", { keyPath: "id" });
            }
            if (event.oldVersion < 16) {
                // Watering, moisture readings and water changes logged on a propagation
                db.createObjectStore("propagationCareLogs", { keyPath: "id" });
            }
            if (event.oldVersion < 17) {
                // When a plant had buds, was in flower and finished, one mark per stage
                db.createObjectStore("floweringMarks", { keyPath: "id" });
            }
            if (event.oldVersion < 18) {
                // Problems on a plant, and the updates added to them as they go
                db.createObjectStore("problems", { keyPath: "id" });
                db.createObjectStore("problemUpdates", { keyPath: "id" });
            }
            if (event.oldVersion < 19) {
                // Plants wanted, and the ones got
                db.createObjectStore("wishes", { keyPath: "id" });
            }
            if (event.oldVersion < 20) {
                // Where plants came from: shops, online sellers, people and swap events
                db.createObjectStore("sellers", { keyPath: "id" });
            }
            if (event.oldVersion < 21) {
                // Kinds of care people added themselves, like misted or bottom watered
                db.createObjectStore("ownCareKinds", { keyPath: "id" });
            }
            if (event.oldVersion < 22) {
                // Care that comes back by itself: fertilise every 2 weeks, repot every 2 years
                db.createObjectStore("careIntervals", { keyPath: "id" });
            }
            if (event.oldVersion < 23) {
                // Treatment plans: the steps to follow on a pest case
                db.createObjectStore("treatmentPlans", { keyPath: "id" });
            }
            if (event.oldVersion < 24) {
                // Fields people added themselves, like clone name or awards, which plants fill in
                db.createObjectStore("ownFields", { keyPath: "id" });
            }
            if (event.oldVersion < 25) {
                // Orders of plants bought online while they are on the way, and the items on them
                db.createObjectStore("orders", { keyPath: "id" });
                db.createObjectStore("orderItems", { keyPath: "id" });
            }
            if (event.oldVersion < 26) {
                // New leaves of variegated plants and cuttings, with how variegated each is
                db.createObjectStore("leaves", { keyPath: "id" });
            }
            if (event.oldVersion < 27) {
                // Dots on shelf photos, one record for each plant marked on a photo of a room or spot
                db.createObjectStore("photoMarks", { keyPath: "id" });
            }
            if (event.oldVersion < 28) {
                // Loose supplies and what happened to their stock, and the lines on the shopping list
                db.createObjectStore("supplies", { keyPath: "id" });
                db.createObjectStore("supplyEntries", { keyPath: "id" });
                db.createObjectStore("shoppingItems", { keyPath: "id" });
            }
            if (event.oldVersion < 29) {
                // Heights, widths, leaf counts and the like written down with a history entry, and the kinds people added themselves
                db.createObjectStore("measurements", { keyPath: "id" });
                db.createObjectStore("ownMeasureKinds", { keyPath: "id" });
            }
            if (event.oldVersion < 30) {
                // Circles and arrows drawn on a photo, one record each. The photo's image is never changed
                db.createObjectStore("photoMarkups", { keyPath: "id" });
            }
            if (event.oldVersion < 31) {
                // Light, temperature and humidity readings typed in for a room or a spot, one record each
                db.createObjectStore("placeReadings", { keyPath: "id" });
            }
            if (event.oldVersion < 32) {
                // The person's own notes on a genus, species or cultivar, one record per name
                db.createObjectStore("nameNotes", { keyPath: "id" });
            }
            if (event.oldVersion < 33) {
                // Receipts, plant tags and care cards attached to a plant, cutting or order. The record is
                // synced. Its bytes are in fileBlobs by the file's id, and the ones that may not have
                // reached the server yet are listed in fileUploads
                db.createObjectStore("files", { keyPath: "id" });
                db.createObjectStore("fileBlobs"); // key given on put
                db.createObjectStore("fileUploads", { keyPath: "id" });
            }
            if (event.oldVersion < 34) {
                // Crosses (a pollination and what came of it) and seed lots (seeds before they are sown), one record each
                db.createObjectStore("crosses", { keyPath: "id" });
                db.createObjectStore("seedLots", { keyPath: "id" });
            }
            if (event.oldVersion < 35) {
                // Pollen kept for crosses, one record each
                db.createObjectStore("pollen", { keyPath: "id" });
            }
            if (event.oldVersion < 36) {
                // Batches of soil mixed from a mix, each mixing and top-up as a record of its own, and
                // the cans of feed that were mixed. Mixing takes supplies off the stock with entries
                db.createObjectStore("soilBatches", { keyPath: "id" });
                db.createObjectStore("batchMixings", { keyPath: "id" });
                db.createObjectStore("feedMixings", { keyPath: "id" });
            }
        };

        request.onsuccess = () => {
            const db = request.result;
            // Another tab upgraded the database: close so it isn't blocked
            db.onversionchange = () => db.close();
            resolve(db);
        };
        request.onerror = () => reject(request.error);
    });
}

// Runs work in one transaction over the stores, and resolves once it has committed. The work
// returns a function that gives the result, since requests only have theirs by then.
async function transact(storeNames, mode, work) {
    const db = await openDb();
    return new Promise((resolve, reject) => {
        const tx = db.transaction(storeNames, mode);
        const result = work(tx);
        tx.oncomplete = () => resolve(result?.());
        tx.onerror = () => reject(tx.error);
        tx.onabort = () => reject(tx.error);
    });
}

// Runs one request in its own transaction and resolves with its result
function run(storeName, mode, action) {
    return transact(storeName, mode, tx => {
        const request = action(tx.objectStore(storeName));
        return () => request.result;
    });
}

// Puts a record on the change list. The mark is new on every change, so a record changed again
// while a sync is sending it stays on the list.
function noteChange(tx, kind, id) {
    tx.objectStore("changes").put({ key: `${kind}/${id}`, kind, id, mark: crypto.randomUUID() });
}

export function getAll(storeName) {
    return run(storeName, "readonly", store => store.getAll());
}

export async function get(storeName, key) {
    // IndexedDB returns undefined for a missing key; null maps cleanly to C# null
    return (await run(storeName, "readonly", store => store.get(key))) ?? null;
}

export function count(storeName) {
    return run(storeName, "readonly", store => store.count());
}

export async function put(storeName, value) {
    if (NOT_RECORDS.has(storeName)) {
        await run(storeName, "readwrite", store => store.put(value));
        return;
    }

    // A file written deleted frees its bytes in the same step
    const files = storeName === "files";
    await transact(files ? [storeName, "changes", "fileBlobs", "fileUploads"] : [storeName, "changes"], "readwrite", tx => {
        const store = tx.objectStore(storeName);
        const request = store.get(value.id);
        request.onsuccess = () => {
            // Fields this version of the app doesn't know are kept, so a device that hasn't updated
            // yet doesn't erase what a newer version added on another device. The fields it knows
            // are always written, even when empty, so this never brings back a cleared value.
            const stored = request.result;
            if (stored)
                for (const [name, field] of Object.entries(stored))
                    if (!(name in value)) value[name] = field;

            store.put(value);
            noteChange(tx, storeName, value.id);
            if (files && value.deletedAt) forgetFile(tx, value.id);
        };
    });
}

export async function remove(storeName, key) {
    if (NOT_RECORDS.has(storeName)) {
        await run(storeName, "readwrite", store => store.delete(key));
        return;
    }

    await transact([storeName, "changes"], "readwrite", tx => {
        tx.objectStore(storeName).delete(key);
        noteChange(tx, storeName, key);
    });
}

// Binary data (photos) lives in its own store with the key given explicitly. It is written
// together with the photo lists, in putPhotoImages and putFetchedImage below.
export async function getBlob(key) {
    return (await run("photoBlobs", "readonly", store => store.get(key))) ?? null;
}

export async function hasBlob(key) {
    return (await run("photoBlobs", "readonly", store => store.count(key))) > 0;
}

// A photo's images, stored together with its place on the list to send to the server. The
// thumbnail is under "<id>:thumb", the key photos.js keeps it by.
export async function putPhotoImages(id, full, thumb) {
    await transact(["photoBlobs", "photoUploads"], "readwrite", tx => {
        tx.objectStore("photoBlobs").put(full, id);
        if (thumb) tx.objectStore("photoBlobs").put(thumb, `${id}:thumb`);
        tx.objectStore("photoUploads").put({ id });
    });
}

// An image fetched from the server, kept only if its photo is still here and not deleted, since
// it may have been deleted while the image was on its way
export async function putFetchedImage(id, key, blob) {
    await transact(["photos", "photoBlobs"], "readwrite", tx => {
        const request = tx.objectStore("photos").get(id);
        request.onsuccess = () => {
            if (request.result && !request.result.deletedAt) tx.objectStore("photoBlobs").put(blob, key);
        };
    });
}

// Frees a photo's images, and takes it off both photo lists
export async function removePhotoImages(id) {
    await transact(["photoBlobs", "photoUploads", "photoDownloads"], "readwrite", tx => forgetPhoto(tx, id));
}

// Puts a photo that was put back on the list to send, when its full image is still here
export async function queuePhotoUpload(id) {
    await transact(["photoBlobs", "photoUploads"], "readwrite", tx => {
        const request = tx.objectStore("photoBlobs").count(id);
        request.onsuccess = () => {
            if (request.result > 0) tx.objectStore("photoUploads").put({ id });
        };
    });
}

// A deleted photo keeps its images for 30 days so it can be put back. This frees the images of the ones
// deleted before the cutoff, and takes them off both photo lists. The photo records stay.
export async function freeDeletedPhotoImages(cutoff) {
    const before = Date.parse(cutoff);
    await transact(["photos", "photoBlobs", "photoUploads", "photoDownloads"], "readwrite", tx => {
        const request = tx.objectStore("photos").getAll();
        request.onsuccess = () => {
            for (const photo of request.result)
                if (photo.deletedAt && Date.parse(photo.deletedAt) < before) forgetPhoto(tx, photo.id);
        };
    });
}

function forgetPhoto(tx, id) {
    tx.objectStore("photoBlobs").delete(id);
    tx.objectStore("photoBlobs").delete(`${id}:thumb`);
    tx.objectStore("photoUploads").delete(id);
    tx.objectStore("photoDownloads").delete(id);
}

// Attached files. The bytes are in fileBlobs by the file's id, and a file added or restored here is listed in
// fileUploads in the same transaction, until the server has it. There is no list to download: a file from
// another device is fetched when it is opened.
export async function getFileBlob(id) {
    return (await run("fileBlobs", "readonly", store => store.get(id))) ?? null;
}

export async function hasFileBlob(id) {
    return (await run("fileBlobs", "readonly", store => store.count(id))) > 0;
}

export async function putFileBytes(id, blob) {
    await transact(["fileBlobs", "fileUploads"], "readwrite", tx => {
        tx.objectStore("fileBlobs").put(blob, id);
        tx.objectStore("fileUploads").put({ id });
    });
}

// Bytes fetched from the server, kept only if the file's record is still here and not deleted, since it may
// have been deleted while they were on their way. They aren't listed to send back.
export async function putFetchedFile(id, blob) {
    await transact(["files", "fileBlobs"], "readwrite", tx => {
        const request = tx.objectStore("files").get(id);
        request.onsuccess = () => {
            if (request.result && !request.result.deletedAt) tx.objectStore("fileBlobs").put(blob, id);
        };
    });
}

export async function removeFileBytes(id) {
    await transact(["fileBlobs", "fileUploads"], "readwrite", tx => forgetFile(tx, id));
}

function forgetFile(tx, id) {
    tx.objectStore("fileBlobs").delete(id);
    tx.objectStore("fileUploads").delete(id);
}

// Asks the browser not to clear our data when the device is low on space.
// Installed PWAs usually get this automatically. Returns true when granted.
export async function requestPersistence() {
    if (!navigator.storage?.persist) return false;
    if (await navigator.storage.persisted()) return true;
    return navigator.storage.persist();
}

// Storage use in bytes, for the Settings page
export async function estimate() {
    if (!navigator.storage?.estimate) return null;
    const { usage, quota } = await navigator.storage.estimate();
    return { usage: usage ?? 0, quota: quota ?? 0, persisted: (await navigator.storage.persisted?.()) ?? false };
}

// What sync needs from the device. IndexedDbSyncStore in C# is the only caller.

export async function getSyncState() {
    return (await run("syncState", "readonly", store => store.get("state"))) ?? null;
}

export async function saveSyncState(state) {
    await run("syncState", "readwrite", store => store.put({ ...state, id: "state" }));
}

export async function forgetSyncState() {
    await run("syncState", "readwrite", store => store.delete("state"));
}

// Up to max entries from the change list, of the given kinds, each with the record as it is now,
// or null when it is no longer here
export function getPending(kinds, max) {
    const wanted = new Set(kinds);
    return transact(["changes", ...wanted], "readonly", tx => {
        const found = [];
        const cursorRequest = tx.objectStore("changes").openCursor();
        cursorRequest.onsuccess = () => {
            const cursor = cursorRequest.result;
            if (!cursor || found.length >= max) return;

            const { kind, id, mark } = cursor.value;
            if (wanted.has(kind)) {
                const pending = { kind, id, data: null, mark };
                found.push(pending);
                const request = tx.objectStore(kind).get(id);
                request.onsuccess = () => pending.data = request.result ?? null;
            }
            cursor.continue();
        };
        return () => found;
    });
}

export async function countPending() {
    return await run("changes", "readonly", store => store.count());
}

// Takes sent records off the change list, unless they changed again since they were read
export async function markSent(sent) {
    await transact("changes", "readwrite", tx => {
        const changes = tx.objectStore("changes");
        for (const { kind, id, mark } of sent) {
            const key = `${kind}/${id}`;
            const request = changes.get(key);
            request.onsuccess = () => {
                if (request.result?.mark === mark) changes.delete(key);
            };
        }
    });
}

// Puts every record of these kinds on the change list, and the photos on their lists
export async function queueAll(kinds) {
    const photos = kinds.includes("photos");
    const files = kinds.includes("files");
    const stores = ["changes", ...kinds];
    if (photos) stores.push("photoBlobs", "photoUploads", "photoDownloads");
    if (files) stores.push("fileBlobs", "fileUploads");
    await transact(stores, "readwrite", tx => {
        for (const kind of kinds) {
            const request = tx.objectStore(kind).getAllKeys();
            request.onsuccess = () => {
                for (const id of request.result) noteChange(tx, kind, id);
            };
        }
        if (photos) queuePhotos(tx);
        if (files) queueFiles(tx);
    });
}

export function getMany(kind, ids) {
    return transact(kind, "readonly", tx => {
        const found = [];
        for (const id of ids) {
            const request = tx.objectStore(kind).get(id);
            request.onsuccess = () => {
                if (request.result) found.push(request.result);
            };
        }
        return () => found;
    });
}

// Saves records from the server, each only if the copy here still has the updatedAt it was
// compared with (or is still missing, when replaces is null). They don't go on the change list,
// and a change here that lost to them comes off it. A photo or a file deleted on another device frees its
// images or bytes here too, and a photo with no thumbnail here goes on the list to fetch.
export async function saveFromServer(kind, copies) {
    const photos = kind === "photos";
    const files = kind === "files";
    const stores = photos ? [kind, "changes", "photoBlobs", "photoUploads", "photoDownloads"]
        : files ? [kind, "changes", "fileBlobs", "fileUploads"]
        : [kind, "changes"];
    await transact(stores, "readwrite", tx => {
        const store = tx.objectStore(kind);
        for (const { data, replaces } of copies) {
            const request = store.get(data.id);
            request.onsuccess = () => {
                if ((request.result?.updatedAt ?? null) !== replaces) return;

                store.put(data);
                tx.objectStore("changes").delete(`${kind}/${data.id}`);
                if (photos && data.deletedAt) forgetPhoto(tx, data.id);
                else if (photos) queueDownloadIfMissing(tx, data.id);
                else if (files && data.deletedAt) forgetFile(tx, data.id);
            };
        }
    });
}

function queueDownloadIfMissing(tx, id) {
    const request = tx.objectStore("photoBlobs").count(`${id}:thumb`);
    request.onsuccess = () => {
        if (request.result === 0) tx.objectStore("photoDownloads").put({ id });
    };
}

// Puts every photo with images here on the list to send, and every one without a thumbnail on
// the list to fetch, for when the device starts over with a collection
function queuePhotos(tx) {
    const keys = tx.objectStore("photoBlobs").getAllKeys();
    keys.onsuccess = () => {
        for (const key of keys.result)
            if (!String(key).endsWith(":thumb")) tx.objectStore("photoUploads").put({ id: key });
    };

    const photos = tx.objectStore("photos").getAll();
    photos.onsuccess = () => {
        for (const photo of photos.result)
            if (!photo.deletedAt) queueDownloadIfMissing(tx, photo.id);
    };
}

// Puts every file with bytes here on the list to send, for when the device starts over with a collection
function queueFiles(tx) {
    const keys = tx.objectStore("fileBlobs").getAllKeys();
    keys.onsuccess = () => {
        for (const key of keys.result) tx.objectStore("fileUploads").put({ id: key });
    };
}

// Up to max ids from one of the photo lists, in key order, after the given id
function listPhotos(storeName, after, max) {
    return transact(storeName, "readonly", tx => {
        const range = after ? IDBKeyRange.lowerBound(after, true) : null;
        const request = tx.objectStore(storeName).getAllKeys(range, max);
        return () => request.result;
    });
}

async function unlistPhotos(storeName, ids) {
    if (ids.length === 0) return;
    await transact(storeName, "readwrite", tx => {
        for (const id of ids) tx.objectStore(storeName).delete(id);
    });
}

export const getPhotoUploads = (after, max) => listPhotos("photoUploads", after, max);
export const removePhotoUploads = ids => unlistPhotos("photoUploads", ids);
export const getPhotoDownloads = (after, max) => listPhotos("photoDownloads", after, max);
export const removePhotoDownloads = ids => unlistPhotos("photoDownloads", ids);

export const getFileUploads = (after, max) => listPhotos("fileUploads", after, max);
export const removeFileUploads = ids => unlistPhotos("fileUploads", ids);

// How many photos taken or restored here haven't reached the server yet
export async function countPhotoUploads() {
    return await run("photoUploads", "readonly", store => store.count());
}

// How many attached files taken or restored here haven't reached the server yet
export async function countFileUploads() {
    return await run("fileUploads", "readonly", store => store.count());
}

// Empties every store of the main database, for signing out and removing the data from this device.
// The databases of other collections are deleted instead, see deleteCollectionDatabase.
export async function clearAll() {
    const inUse = openDatabaseName() === MAIN_DB;
    const db = inUse ? await openDb() : await openNamed(MAIN_DB);
    const names = Array.from(db.objectStoreNames);
    await new Promise((resolve, reject) => {
        const tx = db.transaction(names, "readwrite");
        for (const name of names) tx.objectStore(name).clear();
        tx.oncomplete = () => resolve();
        tx.onerror = () => reject(tx.error);
        tx.onabort = () => reject(tx.error);
    });
    if (!inUse) db.close();
}

// Deletes the database of a collection, with everything in it. Never the main one. Resolves when it is
// done, or when another tab keeps it open, which closes its connection by itself and lets it go after.
// If it is the one open here, the app goes on with the main database until it is reloaded.
export async function deleteCollectionDatabase(collectionId) {
    const id = String(collectionId).toLowerCase();
    if (!GUID.test(id)) return;

    const name = `${MAIN_DB}-${id}`;
    if (openName === name) {
        const db = await dbPromise?.catch(() => null);
        db?.close();
        dbPromise = undefined;
        openName = MAIN_DB;
    }

    await new Promise(resolve => {
        const request = indexedDB.deleteDatabase(name);
        request.onsuccess = request.onerror = request.onblocked = () => resolve();
    });
}
