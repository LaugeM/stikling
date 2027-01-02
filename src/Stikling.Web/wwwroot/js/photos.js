// Photo handling that stays in the browser: resizing, compressing (WebP, or JPEG where the
// browser can't make WebP), storing, displaying,
// and sending to and fetching from the sync API. Full-size camera photos (often 5-10 MB)
// never cross into .NET.

import { getBlob, hasBlob, putPhotoImages, putFetchedImage, removePhotoImages, queuePhotoUpload, freeDeletedPhotoImages, onForgetData, openDatabaseName } from "./db.js";

const FULL_SIZE = 1600;   // longest side in pixels
const THUMB_SIZE = 360;
const WEBP_QUALITY = 0.8;  // WebP quality: about the same look as JPEG at 0.82, in a smaller file
const JPEG_QUALITY = 0.82; // JPEG quality, for browsers that can't make WebP: small files, no visible loss on a phone

// Object URLs for <img src>. An image further down a long page is only loaded once it is scrolled
// to, so a URL stays good until its photo is removed or another collection's data takes over
const urlCache = new Map();
onForgetData(() => {
    for (const url of urlCache.values()) URL.revokeObjectURL(url);
    urlCache.clear();
});

const thumbKey = id => `${id}:thumb`;

async function encodeCanvas(canvas, webpQuality, jpegQuality) {
    const toBlob = (type, quality) => new Promise(resolve => canvas.toBlob(resolve, type, quality));

    // A browser that can't make WebP quietly gives back a PNG (or null), so check what came back
    let blob = await toBlob("image/webp", webpQuality);
    if (blob?.type !== "image/webp")
        blob = await toBlob("image/jpeg", jpegQuality);
    return blob;
}

// Shrinks an image so its longest side is at most maxSide (never enlarging it) and encodes it as WebP,
// or as JPEG where the browser can't make WebP. attachments.js uses it with its own qualities.
export async function resize(bitmap, maxSide, webpQuality = WEBP_QUALITY, jpegQuality = JPEG_QUALITY) {
    const scale = Math.min(1, maxSide / Math.max(bitmap.width, bitmap.height));
    const width = Math.round(bitmap.width * scale);
    const height = Math.round(bitmap.height * scale);

    const canvas = document.createElement("canvas");
    try {
        canvas.width = width;
        canvas.height = height;
        const ctx = canvas.getContext("2d");
        ctx.imageSmoothingQuality = "high";
        ctx.drawImage(bitmap, 0, 0, width, height);

        const blob = await encodeCanvas(canvas, webpQuality, jpegQuality);
        return { blob, width, height };
    } finally {
        // Release GPU backing memory immediately to avoid OOM on iOS and low-RAM phones during bulk imports
        canvas.width = canvas.height = 0;
    }
}

// Resizes a camera bitmap to full size first, closes the source bitmap right away, then scales the
// thumbnail from the already-resized full canvas so the 12MP source is never downscaled twice.
async function resizeFullAndThumb(bitmap) {
    const scale = Math.min(1, FULL_SIZE / Math.max(bitmap.width, bitmap.height));
    const width = Math.round(bitmap.width * scale);
    const height = Math.round(bitmap.height * scale);

    const fullCanvas = document.createElement("canvas");
    try {
        fullCanvas.width = width;
        fullCanvas.height = height;
        const ctx = fullCanvas.getContext("2d");
        ctx.imageSmoothingQuality = "high";
        ctx.drawImage(bitmap, 0, 0, width, height);
        bitmap.close?.();

        const [fullBlob, thumb] = await Promise.all([
            encodeCanvas(fullCanvas, WEBP_QUALITY, JPEG_QUALITY),
            resize(fullCanvas, THUMB_SIZE)
        ]);
        return { full: { blob: fullBlob, width, height }, thumb };
    } finally {
        fullCanvas.width = fullCanvas.height = 0;
    }
}

// The type of an image from how its bytes start: WebP is "RIFF", four size bytes, then "WEBP".
// Anything else is taken to be a JPEG, which is what photos saved before WebP are.
function imageType(bytes) {
    const at = (offset, text) => [...text].every((c, i) => bytes[offset + i] === c.charCodeAt(0));
    return bytes.length >= 12 && at(0, "RIFF") && at(8, "WEBP") ? "image/webp" : "image/jpeg";
}

// The date the camera saved in a JPEG, as the text it wrote, e.g. "2023:05:14 10:22:31".
// That is EXIF DateTimeOriginal, or the plain DateTime when a phone only wrote that one.
// Null for other formats and for photos without a date, e.g. ones sent through a chat app.
async function readCameraDate(file) {
    try {
        // EXIF sits before the image data, well inside the first 256 KB
        const view = new DataView(await file.slice(0, 256 * 1024).arrayBuffer());
        if (view.getUint16(0) !== 0xFFD8) return null;

        let offset = 2;
        while (offset + 10 <= view.byteLength) {
            const marker = view.getUint16(offset);
            if ((marker & 0xFF00) !== 0xFF00 || marker === 0xFFDA) return null;

            const isExif = marker === 0xFFE1 && view.getUint32(offset + 4) === 0x45786966; // "Exif"
            if (isExif) return readExifDate(view, offset + 10);

            offset += 2 + view.getUint16(offset + 2);
        }
    } catch {
        // A damaged or cut-off header reads past the end; treat it as having no date
    }
    return null;
}

function readExifDate(view, tiff) {
    const little = view.getUint16(tiff) === 0x4949; // "II"
    const u16 = at => view.getUint16(at, little);
    const u32 = at => view.getUint32(at, little);

    const tags = at => {
        const found = new Map();
        const count = u16(at);
        for (let i = 0; i < count; i++) {
            const entry = at + 2 + i * 12;
            found.set(u16(entry), entry);
        }
        return found;
    };

    const text = entry => {
        const length = u32(entry + 4);
        const at = length > 4 ? tiff + u32(entry + 8) : entry + 8;
        let value = "";
        for (let i = 0; i < length; i++) {
            const c = view.getUint8(at + i);
            if (c === 0) break;
            value += String.fromCharCode(c);
        }
        return value || null;
    };

    const main = tags(tiff + u32(tiff + 4));
    const exifPointer = main.get(0x8769);
    if (exifPointer !== undefined) {
        const original = tags(tiff + u32(exifPointer + 8)).get(0x9003);
        if (original !== undefined) return text(original);
    }

    const plain = main.get(0x0132);
    return plain !== undefined ? text(plain) : null;
}

// Stores a compressed copy and a thumbnail of one image file and returns its details, or null
// when the file isn't a readable image. With queue off the images are kept without going on the
// list to send, until a record is written for them.
export async function saveFile(file, queue = true) {
    try {
        // "from-image" applies the camera's rotation info so photos aren't sideways
        const bitmap = await createImageBitmap(file, { imageOrientation: "from-image" });
        let full, thumb;
        try {
            ({ full, thumb } = await resizeFullAndThumb(bitmap));
        } finally {
            bitmap.close();
        }

        const id = crypto.randomUUID();
        await putPhotoImages(id, full.blob, thumb.blob, queue);

        // The date is picked in .NET from these three
        return {
            id,
            width: full.width,
            height: full.height,
            cameraDate: await readCameraDate(file),
            fileName: file.name,
            fileDate: new Date(file.lastModified || Date.now()).toISOString()
        };
    } catch (e) {
        // Running out of room isn't an unreadable file, so it isn't counted as one
        if (e && e.name === "QuotaExceededError") throw e;
        return null;
    }
}

// Reads the files chosen in an <input type="file"> and saves each one with saveFile. Files that
// aren't readable images are skipped and counted in "failed". With queue off the images are kept
// without being put on the list to send, until a record is written for them.
export async function saveFromInput(input, queue = true) {
    const saved = [];
    let failed = 0;

    for (const file of Array.from(input.files ?? [])) {
        const details = await saveFile(file, queue);
        if (details) saved.push(details);
        else failed++;
    }

    input.value = ""; // allow choosing the same file again
    return { saved, failed };
}

// Fetches an image the app ships with (the example family's), stores it under this id the same
// way a chosen file is, and returns its size. Throws when it can't be fetched or read, e.g. offline.
export async function saveFromUrl(url, id) {
    const response = await fetch(url);
    if (!response.ok)
        throw new Error(`Couldn't fetch ${url}: ${response.status}`);

    const bitmap = await createImageBitmap(await response.blob(), { imageOrientation: "from-image" });
    try {
        const { full, thumb } = await resizeFullAndThumb(bitmap);
        await putPhotoImages(id, full.blob, thumb.blob);
        return { width: full.width, height: full.height };
    } finally {
        bitmap.close();
    }
}

// Returns an object URL for <img src>, or null if the photo is missing.
export async function getUrl(id, thumb) {
    const key = thumb ? thumbKey(id) : id;
    if (urlCache.has(key)) return urlCache.get(key);

    const blob = await getBlob(key);
    if (!blob) return null;

    // Another call may have made one while the image was read
    if (urlCache.has(key)) return urlCache.get(key);
    const url = URL.createObjectURL(blob);
    urlCache.set(key, url);
    return url;
}

export async function remove(id) {
    forgetUrls(id);
    await removePhotoImages(id);
}

export async function queueUpload(id) {
    await queuePhotoUpload(id);
}

export async function queueUploads(ids) {
    if (!ids || ids.length === 0) return;
    await Promise.all(ids.map(id => queuePhotoUpload(id)));
}

// Frees the images of photos deleted before the cutoff. Their addresses on screen are old by then.
export async function freeOldDeleted(cutoff) {
    await freeDeletedPhotoImages(cutoff);
}

function forgetUrls(id) {
    for (const key of [id, thumbKey(id)]) {
        const url = urlCache.get(key);
        if (url) {
            URL.revokeObjectURL(url);
            urlCache.delete(key);
        }
    }
}

// Backup and restore work on raw bytes: the photo itself and its thumbnail.
export async function getBytes(id, thumbnail) {
    const blob = await getBlob(thumbnail ? thumbKey(id) : id);
    return blob ? new Uint8Array(await blob.arrayBuffer()) : null;
}

export function hasBytes(id) {
    return hasBlob(id);
}

// Either can be null, for a backup that only has the other one.
export async function putBytes(id, bytes, thumbBytes) {
    const blob = data => data ? new Blob([data], { type: imageType(data) }) : null;
    await putPhotoImages(id, blob(bytes), blob(thumbBytes));

    // Drop any object URL made before the photo came back
    forgetUrls(id);
}

// Sync. SyncRunner and StiklingApi give the address and a fresh sign-in token, and the image
// goes straight between the device database and the API. Each returns the HTTP status and the
// Retry-After the API sent (0 when it didn't), 0 status when the image isn't on this device, or
// -1 when the API couldn't be reached.

function answered(response) {
    return { status: response.status, retryAfter: Number(response.headers.get("Retry-After")) || 0 };
}

export async function upload(address, token, id, thumbnail) {
    const blob = await getBlob(thumbnail ? thumbKey(id) : id);
    if (!blob) return { status: 0, retryAfter: 0 };

    try {
        const response = await fetch(address, {
            method: "PUT",
            headers: { "Authorization": `Bearer ${token}`, "Content-Type": imageType(new Uint8Array(await blob.slice(0, 12).arrayBuffer())) },
            body: blob
        });
        return answered(response);
    } catch {
        return { status: -1, retryAfter: 0 };
    }
}

// Keeps the image once it has arrived, and doesn't put it on the list to send back
export async function download(address, token, id, thumbnail) {
    const database = openDatabaseName();
    let blob;
    try {
        const response = await fetch(address, { headers: { "Authorization": `Bearer ${token}` } });
        if (!response.ok) return answered(response);
        const bytes = new Uint8Array(await response.arrayBuffer());
        blob = new Blob([bytes], { type: imageType(bytes) });
    } catch {
        return { status: -1, retryAfter: 0 };
    }

    // A safety copy may still be fetching media when sign-out switches collections.
    if (database !== openDatabaseName()) return { status: -1, retryAfter: 0 };
    await putFetchedImage(id, thumbnail ? thumbKey(id) : id, blob);
    forgetUrls(id);
    return { status: 200, retryAfter: 0 };
}

// An image fetched from a public share link, when someone keeps a copy of a plant's history. The
// giver's device already resized it to the full size, so it is kept as it arrived and only the
// thumbnail is made here. No sign-in is sent. Returns false when it couldn't be fetched or read.
export async function fetchShared(address, id) {
    try {
        let response;
        for (let attempt = 1; attempt <= 4; attempt++) {
            response = await fetchUncached(address);
            if (response.status !== 429 || attempt === 4) break;

            // The API asks for a pause when many photos are fetched at once
            const asked = Number(response.headers.get("Retry-After"));
            const seconds = Math.min(Number.isFinite(asked) && asked > 0 ? asked : 2, 10);
            await new Promise(resolve => setTimeout(resolve, seconds * 1000));
        }
        if (!response.ok) return false;

        const bytes = new Uint8Array(await response.arrayBuffer());
        const full = new Blob([bytes], { type: imageType(bytes) });
        const bitmap = await createImageBitmap(full);
        let thumb;
        try {
            thumb = await resize(bitmap, THUMB_SIZE);
        } finally {
            bitmap.close();
        }

        await putPhotoImages(id, full, thumb.blob);
        forgetUrls(id);
        return true;
    } catch {
        return false;
    }
}

// The preview loads the same images with crossorigin, so the cached copy can be used. A copy cached
// without CORS headers, say from opening the share page, fails here, so then it is fetched again.
async function fetchUncached(address) {
    try {
        return await fetch(address);
    } catch {
        return await fetch(address, { cache: "reload" });
    }
}
