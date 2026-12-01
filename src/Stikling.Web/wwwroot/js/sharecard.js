// The share card: one picture of a plant or a propagation, drawn on a canvas and handed to the
// phone's share menu, or saved when the browser can't share a file. The photo is read here and
// never crosses into .NET; C# only sends the words to put on the card.
//
// The card is always light, whatever theme the app is in, because it is posted somewhere else.
// The colours are the light ones from DESIGN.md.

import { getBlob } from "./db.js";
import { download } from "./files.js";

export const SIZES = {
    square: { width: 1080, height: 1080, name: 66, latin: 38, line: 40, figure: 300, nameLines: 2, lineLines: 3 },
    portrait: { width: 1080, height: 1350, name: 76, latin: 42, line: 44, figure: 360, nameLines: 2, lineLines: 4 },
    // Pinterest's tall pin, 2:3. Nothing covers its bottom, so the text can use all of it
    pin: { width: 1000, height: 1500, name: 76, latin: 41, line: 43, figure: 380, nameLines: 2, lineLines: 4 },
    // Stories and TikTok cover the bottom of the picture with their own buttons, so everything
    // that is read stays above the last fifth
    story: { width: 1080, height: 1920, name: 84, latin: 46, line: 48, figure: 420, nameLines: 2, lineLines: 5, safeBottom: 0.8 },
};

export const PAPER = "#f6f7f4";
export const SURFACE = "#ffffff";
export const BORDER = "#dde3dc";
export const INK = "#1d2520";
export const MUTED = "#5f6b63";
export const DEEP_MOSS = "#1f5a37";
export const POTTING_GREEN = "#2f7d4f";
export const LEAF_TINT = "#e6f2ea";
export const CLAY = "#b85c38";
export const CLAY_SOFT = "#f6e6dc";

export const DISPLAY = '"Bricolage Grotesque", system-ui, sans-serif';
export const BODY = 'system-ui, -apple-system, "Segoe UI", Roboto, sans-serif';

export const MARGIN = 72;
export const PAIR_GAP = 8; // between the two photos of a before and after card
export const PILL_INSET = 24;

// The stroked icons from the app, for a card with neither photo nor number
export const ICONS = {
    plant: ["M12 21v-9", "M12 12C12 7 8 4 4 4c0 4 3 8 8 8Z", "M12 14c0-4 3-7 8-7 0 4-3 7-8 7Z"],
    propagation: ["M8 3h8l-1 6v9a3 3 0 0 1-6 0V9Z", "M12 12v4M12 16l-2 2M12 16l2 2"],
};

// The photos that were drawn last, at most two (the two of a before and after card), so changing
// the words doesn't decode them again
const cache = new Map();
const retired = []; // replaced bitmaps, closed by the next keepOnly

// Draws the card on the canvas. Returns { photo, small } saying whether the photo made it onto the
// card and whether only its small version was on this device, or null when a newer draw has taken
// over before this one finished. A before and after card also gets photos and smallPhotos, the ids
// of the photos that made it onto the card and of those that are only small.
// spec: { format, tone, name, latin, cultivar, line, figure: { value, caption } | null,
//         photoId: string | null, frame: { x, y, zoom } | null,
//         pair: { before, after } | null, marks: [mark] | null,
//         method: { photos: [side], rows: [{ label, value }] } | null }, each side { photoId, frame, label, marks }.
// A method card (the 2:3 card of a cutting) has up to three photos, oldest first, and also gets photos and smallPhotos.
// A mark is { shape: "circle" | "arrow", x1, y1, x2, y2, label }, the points from 0 to 1 across the photo.
// The before side is the older photo. The labels are the dates, formatted by the caller.
export async function draw(canvas, spec) {
    const token = canvas.stiklingToken = (canvas.stiklingToken ?? 0) + 1;
    const size = SIZES[spec.format] ?? SIZES.square;

    await loadFonts();
    if (spec.method)
        return await drawMethod(canvas, spec, size, token);
    if (spec.pair)
        return await drawPair(canvas, spec, size, token);

    const photo = spec.photoId ? await readPhoto(spec.photoId) : null;
    const bitmap = photo?.bitmap ?? null;
    if (canvas.stiklingToken !== token)
        return null;
    keepOnly(photo ? [photo] : []);

    canvas.width = size.width;
    canvas.height = size.height;
    const ctx = canvas.getContext("2d");
    ctx.textBaseline = "alphabetic";

    if (bitmap)
        paintPhotoCard(ctx, size, spec, bandTop => {
            const placed = drawCover(ctx, bitmap, spec.frame, 0, 0, size.width, bandTop);
            paintMarks(ctx, spec.marks, placed, { x: 0, y: 0, w: size.width, h: bandTop });
        });
    else
        paintTextCard(ctx, size, spec);
    // The picture is made now, so sharing has nothing to wait for while the tap's permission to open
    // the share menu is still valid
    canvas.stiklingBlob = toBlob(canvas);
    return { photo: bitmap !== null, small: photo?.small ?? false };
}

async function drawPair(canvas, spec, size, token) {
    const { before, after } = spec.pair;
    const first = await readPhoto(before.photoId);
    // The same photo on both sides is read once, so a small one isn't decoded twice
    const second = after.photoId === before.photoId ? first : await readPhoto(after.photoId);
    if (canvas.stiklingToken !== token)
        return null;
    keepOnly([first, second].filter(Boolean));

    canvas.width = size.width;
    canvas.height = size.height;
    const ctx = canvas.getContext("2d");
    ctx.textBaseline = "alphabetic";

    paintPhotoCard(ctx, size, spec, bandTop => {
        // Side by side, but stacked on a story, which is tall and narrow
        const stacked = size.height >= size.width * 1.5;
        const boxW = stacked ? size.width : Math.floor((size.width - PAIR_GAP) / 2);
        const boxH = stacked ? Math.floor((bandTop - PAIR_GAP) / 2) : bandTop;
        const boxes = stacked
            ? [[0, 0, boxW, boxH], [0, boxH + PAIR_GAP, boxW, bandTop - boxH - PAIR_GAP]]
            : [[0, 0, boxW, boxH], [boxW + PAIR_GAP, 0, size.width - boxW - PAIR_GAP, boxH]];

        // The gap shows the band's colour
        ctx.fillStyle = SURFACE;
        ctx.fillRect(0, 0, size.width, bandTop);
        [[before, first], [after, second]].forEach(([side, photo], i) => {
            const [x, y, w, h] = boxes[i];
            if (photo) {
                const placed = drawCover(ctx, photo.bitmap, side.frame, x, y, w, h);
                paintMarks(ctx, side.marks, placed, { x, y, w, h });
            } else {
                ctx.fillStyle = PAPER;
                ctx.fillRect(x, y, w, h);
            }
            // A stacked photo is the card's full width, so its date is set larger to match
            const scale = stacked ? 1.25 : 1;
            paintDatePill(ctx, side.label, x + PILL_INSET * scale, y + h - PILL_INSET * scale, w - 2 * PILL_INSET * scale, scale);
        });
    });
    canvas.stiklingBlob = toBlob(canvas);

    const present = [[before, first], [after, second]].filter(([, photo]) => photo);
    const small = present.filter(([, photo]) => photo.small);
    return {
        photo: present.length === 2,
        small: small.length > 0,
        photos: present.map(([side]) => side.photoId),
        smallPhotos: small.map(([side]) => side.photoId),
    };
}

// The method card of a cutting, on the 2:3 size: up to three photos across the top, then the name and
// rows of words (how it started, the medium) with the days-to-root number at the right when there is one.
// spec.method: { photos: [{ photoId, frame, label }], rows: [{ label, value }] }, the photos oldest first.
// Returns the same shape as drawPair.
async function drawMethod(canvas, spec, size, token) {
    const sides = (spec.method.photos ?? []).slice(0, 3);
    const entries = [];
    for (const side of sides) {
        // The same photo twice is read once
        const again = entries.find(e => e.side.photoId === side.photoId);
        entries.push({ side, photo: again ? again.photo : await readPhoto(side.photoId) });
    }
    if (canvas.stiklingToken !== token)
        return null;
    keepOnly(entries.map(e => e.photo).filter(Boolean));

    canvas.width = size.width;
    canvas.height = size.height;
    const ctx = canvas.getContext("2d");
    ctx.textBaseline = "alphabetic";
    paintMethodCard(ctx, size, spec, entries);
    canvas.stiklingBlob = toBlob(canvas);

    const present = entries.filter(e => e.photo);
    const small = present.filter(e => e.photo.small);
    return {
        photo: present.length === entries.length,
        small: small.length > 0,
        photos: present.map(e => e.side.photoId),
        smallPhotos: small.map(e => e.side.photoId),
    };
}

function paintMethodCard(ctx, size, spec, entries) {
    const { width, height } = size;
    const textWidth = width - 2 * MARGIN;
    const photoH = Math.round(height * 0.52);

    ctx.fillStyle = SURFACE;
    ctx.fillRect(0, 0, width, height);

    // The photos, side by side in equal columns with the gap showing the card's colour
    if (entries.length === 0) {
        ctx.fillStyle = LEAF_TINT;
        ctx.fillRect(0, 0, width, photoH);
        const extent = Math.round(photoH * 0.4);
        paintIcon(ctx, ICONS.propagation, (width - extent) / 2, (photoH - extent) / 2, extent, POTTING_GREEN);
    } else {
        const count = entries.length;
        const colW = Math.floor((width - PAIR_GAP * (count - 1)) / count);
        // A pill is made for a full width photo, so it is scaled down to fit a narrow column
        const scale = count === 1 ? 1 : count === 2 ? 0.85 : 0.6;
        entries.forEach(({ side, photo }, i) => {
            const x = i * (colW + PAIR_GAP);
            const w = i === count - 1 ? width - x : colW;
            if (photo) {
                drawCover(ctx, photo.bitmap, side.frame, x, 0, w, photoH);
            } else {
                ctx.fillStyle = PAPER;
                ctx.fillRect(x, 0, w, photoH);
            }
            const inset = PILL_INSET * scale;
            paintDatePill(ctx, side.label, x + inset, photoH - inset, w - 2 * inset, scale);
        });
    }

    // The name and the botanical name under the photos
    const top = photoH + 56;
    const blocks = layoutText(ctx, size, { name: spec.name, latin: spec.latin, cultivar: spec.cultivar }, textWidth);
    paintBlocks(ctx, blocks, MARGIN, top);

    const footer = 32;
    const footerBaseline = height - 56;
    const ruleY = top + blocks.height + 30;
    ctx.fillStyle = BORDER;
    ctx.fillRect(MARGIN, ruleY, textWidth, 2);
    paintFooter(ctx, width - MARGIN, footerBaseline, footer);

    // The rows take the left 60% when there is a number to put at the right
    const rowsTop = ruleY + 34;
    const rowsBottom = footerBaseline - footer - 16;
    const rowsWidth = spec.figure ? Math.round(textWidth * 0.6) : textWidth;
    const rows = (spec.method.rows ?? []).filter(r => r.value);
    paintMethodRows(ctx, rows, MARGIN, rowsTop, rowsWidth, rowsBottom - rowsTop);

    if (spec.figure) {
        const left = MARGIN + rowsWidth + 24;
        const room = MARGIN + textWidth - left;
        let fontSize = 220;
        const text = String(spec.figure.value);
        setFont(ctx, `800 ${fontSize}px ${DISPLAY}`, "-0.02em", "condensed");
        while (ctx.measureText(text).width > room && fontSize > 80) {
            fontSize -= 10;
            setFont(ctx, `800 ${fontSize}px ${DISPLAY}`, "-0.02em", "condensed");
        }
        const baseline = rowsTop + ctx.measureText(text).actualBoundingBoxAscent;
        ctx.fillStyle = DEEP_MOSS;
        ctx.fillText(text, left, baseline);

        let captionSize = 32;
        setFont(ctx, `600 ${captionSize}px ${DISPLAY}`, "0", "normal");
        const caption = wrap(ctx, spec.figure.caption, room, 2);
        ctx.fillStyle = INK;
        caption.forEach((line, i) => ctx.fillText(line, left + 4, baseline + captionSize * 1.6 + i * captionSize * 1.25));
    }
}

// Each row is a small muted label over its value, one under the other. The values shrink a little when
// the rows would run into the footer.
function paintMethodRows(ctx, rows, x, top, maxWidth, maxHeight) {
    const labelSize = 26;
    let valueSize = 46;
    const layout = size => {
        setFont(ctx, `600 ${size}px ${DISPLAY}`, "0", "normal");
        return rows.map(row => wrap(ctx, row.value, maxWidth, 2));
    };
    const heightOf = (lines, size) => lines.reduce((sum, l) => sum + labelSize * 1.5 + l.length * size * 1.2 + 26, 0);

    let lines = layout(valueSize);
    while (heightOf(lines, valueSize) > maxHeight && valueSize > 30) {
        valueSize -= 2;
        lines = layout(valueSize);
    }

    let y = top;
    rows.forEach((row, i) => {
        setFont(ctx, `600 ${labelSize}px ${BODY}`, "0.06em", "normal");
        ctx.fillStyle = MUTED;
        ctx.fillText(row.label.toUpperCase(), x, y + labelSize);
        y += labelSize * 1.5;

        setFont(ctx, `600 ${valueSize}px ${DISPLAY}`, "0", "normal");
        ctx.fillStyle = INK;
        lines[i].forEach((text, j) => ctx.fillText(text, x, y + valueSize * 0.95 + j * valueSize * 1.2));
        y += lines[i].length * valueSize * 1.2 + 26;
    });
}

// The date in a small white pill in the bottom left corner of a photo. The time-lapse reuses this and
// the card drawing below, so it fades with the photo when the caller has set a globalAlpha.
export function paintDatePill(ctx, text, x, bottom, maxWidth, scale = 1) {
    if (!text)
        return;
    const padX = Math.round(22 * scale);
    const height = Math.round(62 * scale);
    // A long label ("28 September 2026 · day 124") shrinks to fit rather than running out of the pill
    let fontSize = Math.round(36 * scale);
    setFont(ctx, `600 ${fontSize}px ${BODY}`, "0", "normal");
    while (ctx.measureText(text).width + 2 * padX > maxWidth && fontSize > 18) {
        fontSize -= 1;
        setFont(ctx, `600 ${fontSize}px ${BODY}`, "0", "normal");
    }
    const width = Math.min(maxWidth, ctx.measureText(text).width + 2 * padX);
    ctx.save();
    ctx.globalAlpha *= 0.92; // on top of any fade the caller has set
    ctx.fillStyle = SURFACE;
    ctx.beginPath();
    ctx.roundRect(x, bottom - height, width, height, height / 2);
    ctx.fill();
    ctx.restore();
    ctx.fillStyle = INK;
    ctx.fillText(text, x + padX, bottom - Math.round(18 * scale));
}

// Whether the browser can share a picture as a file
export function canShare() {
    try {
        const file = new File([new Blob()], "card.jpg", { type: "image/jpeg" });
        return typeof navigator.share === "function" && navigator.canShare?.({ files: [file] }) === true;
    } catch {
        return false;
    }
}

// "shared", "cancelled" (closed the share menu), "saved" (it couldn't share, so it was saved) or "failed"
export async function share(canvas, fileName) {
    const blob = await (canvas.stiklingBlob ?? toBlob(canvas));
    if (!blob)
        return "failed";

    const file = new File([blob], fileName, { type: "image/jpeg" });
    if (canShare()) {
        try {
            await navigator.share({ files: [file] });
            return "shared";
        } catch (error) {
            if (error?.name === "AbortError")
                return "cancelled";
            // Something else went wrong with sharing, so fall back to saving it
        }
    }
    return await keep(blob, fileName);
}

// Whether the browser can share a link through the phone's share menu
export function canShareLink() {
    return typeof navigator.share === "function";
}

// "shared", "cancelled" (closed the share menu) or "failed"
export async function shareLink(title, url) {
    try {
        await navigator.share({ title, url });
        return "shared";
    } catch (error) {
        return error?.name === "AbortError" ? "cancelled" : "failed";
    }
}

// True when the text is on the clipboard
export async function copyText(text) {
    try {
        await navigator.clipboard.writeText(text);
        return true;
    } catch {
        return copyWithSelection(text);
    }
}

// For a browser that won't give the page the clipboard directly
function copyWithSelection(text) {
    const field = document.createElement("textarea");
    field.value = text;
    field.setAttribute("readonly", "");
    field.style.position = "fixed";
    field.style.opacity = "0";
    document.body.appendChild(field);
    field.select();
    try {
        return document.execCommand("copy");
    } catch {
        return false;
    } finally {
        field.remove();
    }
}

export async function save(canvas, fileName) {
    const blob = await (canvas.stiklingBlob ?? toBlob(canvas));
    return blob ? await keep(blob, fileName) : "failed";
}

export async function keep(blob, fileName) {
    download(fileName, new Uint8Array(await blob.arrayBuffer()), "image/jpeg");
    return "saved";
}

export function toBlob(canvas) {
    return new Promise(resolve => canvas.toBlob(resolve, "image/jpeg", 0.92));
}

export async function loadFonts() {
    try {
        await Promise.all([
            document.fonts.load(`800 100px ${DISPLAY}`),
            document.fonts.load(`700 100px ${DISPLAY}`),
            document.fonts.load(`600 100px ${DISPLAY}`),
        ]);
    } catch {
        // The card still draws, in the fallback face
    }
}

// The full photo, or its thumbnail when the full one isn't on this device yet (small is true then).
// Null when neither is.
async function readPhoto(id) {
    // A small one is read again, since the full photo may have arrived since
    const kept = cache.get(id);
    if (kept && !kept.small)
        return kept;

    const full = await getBlob(id);
    const blob = full ?? (await getBlob(`${id}:thumb`));
    if (!blob)
        return null;

    try {
        // The bitmap it replaces isn't closed here, since a draw still waiting may hold it.
        // keepOnly closes it once the newest draw has finished reading
        const bitmap = await createImageBitmap(blob);
        if (kept)
            retired.push(kept.bitmap);
        const entry = { id, bitmap, small: full === null };
        cache.set(id, entry);
        return entry;
    } catch {
        return null;
    }
}

// Closes the photos that aren't on the card any more. Only the newest draw calls this, once it has
// read its photos, and the drawing that follows doesn't wait on anything, so no other draw is
// still using what is closed
function keepOnly(entries) {
    const used = new Set(entries.map(e => e.bitmap));
    for (const [id, entry] of cache) {
        if (!entries.includes(entry)) {
            if (!used.has(entry.bitmap))
                entry.bitmap.close();
            cache.delete(id);
        }
    }
    for (const bitmap of retired.splice(0))
        if (!used.has(bitmap))
            bitmap.close();
}

// ---- The card with a photo: the photo above, a label under it ----

// paintPhotos(bandTop) paints the photo area, which is everything above the band
export function paintPhotoCard(ctx, size, spec, paintPhotos) {
    const { width, height } = size;
    const textWidth = width - 2 * MARGIN;
    const blocks = layoutText(ctx, size, spec, textWidth);

    const padTop = 60;
    const padBottom = 52;
    const footer = 32;
    const bandHeight = padTop + blocks.height + 36 + footer + padBottom;
    const bandBottom = Math.round(height * (size.safeBottom ?? 1));
    const bandTop = bandBottom - bandHeight;

    ctx.fillStyle = PAPER;
    ctx.fillRect(0, 0, width, height);

    paintPhotos(bandTop);

    ctx.fillStyle = SURFACE;
    ctx.fillRect(0, bandTop, width, bandHeight);
    if (bandBottom < height) {
        ctx.fillStyle = BORDER;
        ctx.fillRect(0, bandBottom - 2, width, 2);
    }

    paintBlocks(ctx, blocks, MARGIN, bandTop + padTop);
    paintFooter(ctx, width - MARGIN, bandBottom - padBottom, footer);
}

// The photo fills the box the way "framed" photos do on the page: zoomed, then moved so the
// framed point is in the middle as far as the photo's edges allow. Returns where the whole
// photo was drawn, { x, y, w, h }, which can be bigger than the box.
export function drawCover(ctx, bitmap, frame, x, y, w, h) {
    const aspect = bitmap.width / bitmap.height;
    const zoom = Math.min(4, Math.max(1, frame?.zoom ?? 1));
    const dw = zoom * Math.max(w, h * aspect);
    const dh = zoom * Math.max(w / aspect, h);
    const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
    const dx = clamp(w / 2 - (frame?.x ?? 0.5) * dw, w - dw, 0);
    const dy = clamp(h / 2 - (frame?.y ?? 0.5) * dh, h - dh, 0);

    ctx.save();
    ctx.beginPath();
    ctx.rect(x, y, w, h);
    ctx.clip();
    ctx.imageSmoothingQuality = "high";
    ctx.drawImage(bitmap, x + dx, y + dy, dw, dh);
    ctx.restore();
    return { x: x + dx, y: y + dy, w: dw, h: dh };
}

// ---- Circles and arrows drawn on a photo ----

const MARK_COLOR = "#f1f4f1";
const MARK_LINE = 6;
const MARK_EDGE = 12;
const MARK_HEAD = 26;
const MARK_LABEL_SIZE = 28;
const MARK_LABEL_MAX = 440;
const MARK_LABEL_GAP = 18;

// Draws the marks of a photo that was placed by drawCover (placed), so each sits on the same spot of the
// photo after the frame's crop and zoom. Clipped to the photo's box on the card. The lines are light on a dark
// edge at half strength, and a label is a see-through dark pill, as in the viewer, only larger.
export function paintMarks(ctx, marks, placed, box) {
    if (!marks?.length || !placed)
        return;

    const at = (px, py) => [placed.x + px * placed.w, placed.y + py * placed.h];
    const shapes = marks.map(mark => {
        const [x1, y1] = at(mark.x1, mark.y1);
        const [x2, y2] = at(mark.x2, mark.y2);
        return { mark, x1, y1, x2, y2, path: markPath(mark.shape, x1, y1, x2, y2) };
    });

    ctx.save();
    ctx.beginPath();
    ctx.rect(box.x, box.y, box.w, box.h);
    ctx.clip();

    // The edges are drawn solid on a layer of their own and put on at half strength, so where a line
    // and its head meet the edge is not darker
    const layer = document.createElement("canvas");
    layer.width = ctx.canvas.width;
    layer.height = ctx.canvas.height;
    const edge = layer.getContext("2d");
    edge.fillStyle = "#000";
    edge.strokeStyle = "#000";
    edge.lineWidth = MARK_EDGE;
    edge.lineCap = "round";
    edge.lineJoin = "round";
    for (const { path } of shapes) {
        edge.stroke(path.line);
        if (path.head) {
            edge.fill(path.head);
            edge.stroke(path.head);
        }
    }
    ctx.save();
    ctx.globalAlpha *= 0.5;
    ctx.drawImage(layer, 0, 0);
    ctx.restore();

    ctx.fillStyle = MARK_COLOR;
    ctx.strokeStyle = MARK_COLOR;
    ctx.lineWidth = MARK_LINE;
    ctx.lineCap = "round";
    ctx.lineJoin = "round";
    for (const { path } of shapes) {
        ctx.stroke(path.line);
        if (path.head) {
            ctx.fill(path.head);
            ctx.save();
            ctx.lineWidth = 2;
            ctx.stroke(path.head);
            ctx.restore();
        }
    }

    // A label can't leave the part of the photo that is on the card
    const inside = {
        left: Math.max(box.x, placed.x),
        top: Math.max(box.y, placed.y),
        right: Math.min(box.x + box.w, placed.x + placed.w),
        bottom: Math.min(box.y + box.h, placed.y + placed.h),
    };
    for (const { mark, x1, y1, x2, y2 } of shapes)
        if (mark.label)
            paintMarkLabel(ctx, mark, x1, y1, x2, y2, inside);
    ctx.restore();
}

// A circle is its centre (x1, y1) and a point on its edge (x2, y2); an arrow points at (x1, y1) from its tail (x2, y2).
// Circles are round whatever the photo's shape, since the radius is the distance in drawn pixels.
function markPath(shape, x1, y1, x2, y2) {
    const line = new Path2D();
    if (shape !== "arrow") {
        line.arc(x1, y1, Math.max(1, Math.hypot(x2 - x1, y2 - y1)), 0, Math.PI * 2);
        return { line, head: null };
    }

    const length = Math.hypot(x1 - x2, y1 - y2);
    if (length < 0.01) {
        line.moveTo(x1, y1);
        return { line, head: null };
    }
    const ux = (x1 - x2) / length;
    const uy = (y1 - y2) / length;
    // A very short arrow gets a smaller head, so the head isn't all there is of it
    const head = Math.min(MARK_HEAD, length * 0.6);
    const half = head * 0.45;
    const bx = x1 - ux * head;
    const by = y1 - uy * head;
    line.moveTo(x2, y2);
    line.lineTo(bx, by);
    const triangle = new Path2D();
    triangle.moveTo(x1, y1);
    triangle.lineTo(bx - uy * half, by + ux * half);
    triangle.lineTo(bx + uy * half, by - ux * half);
    triangle.closePath();
    return { line, head: triangle };
}

// Under a circle, centred. Beyond an arrow's tail, away from its tip. Moved back inside the photo when it sticks out.
function paintMarkLabel(ctx, mark, x1, y1, x2, y2, inside) {
    ctx.save();
    setFont(ctx, `500 ${MARK_LABEL_SIZE}px ${BODY}`, "0", "normal");
    ctx.textBaseline = "middle";
    const padX = 18;
    const height = Math.round(MARK_LABEL_SIZE * 1.55);
    let text = mark.label;
    while (text.length > 1 && ctx.measureText(text).width + 2 * padX > MARK_LABEL_MAX)
        text = text.slice(0, -1);
    if (text !== mark.label)
        text = text.trimEnd() + "\u2026";
    const width = Math.ceil(ctx.measureText(text).width) + 2 * padX;

    let px;
    let py;
    let ux;
    let uy;
    if (mark.shape === "arrow") {
        const length = Math.hypot(x2 - x1, y2 - y1);
        [ux, uy] = length < 0.01 ? [0, 1] : [(x2 - x1) / length, (y2 - y1) / length];
        [px, py] = [x2 + ux * MARK_LABEL_GAP, y2 + uy * MARK_LABEL_GAP];
    } else {
        [ux, uy] = [0, 1];
        [px, py] = [x1, y1 + Math.max(1, Math.hypot(x2 - x1, y2 - y1)) + MARK_LABEL_GAP];
    }

    let left = px + ux * (width / 2) - width / 2;
    let top = py + uy * (height / 2) - height / 2;
    left = Math.max(inside.left, Math.min(left, inside.right - width));
    top = Math.max(inside.top, Math.min(top, inside.bottom - height));

    ctx.fillStyle = "rgb(0 0 0 / 0.6)";
    ctx.beginPath();
    ctx.roundRect(left, top, width, height, height / 2);
    ctx.fill();
    ctx.fillStyle = MARK_COLOR;
    ctx.fillText(text, left + padX, top + height / 2 + 1);
    ctx.restore();
}

// ---- The card without a photo: the big number and the name ----

function paintTextCard(ctx, size, spec) {
    const { width, height } = size;
    const isPlant = spec.tone === "plant";
    const safeBottom = Math.round(height * (size.safeBottom ?? 1));
    const textWidth = width - 2 * MARGIN;

    ctx.fillStyle = isPlant ? CLAY_SOFT : LEAF_TINT;
    ctx.fillRect(0, 0, width, height);

    // The text sits at the bottom of the safe area, under a hairline
    const footer = 32;
    const footerBaseline = safeBottom - MARGIN;
    const blocks = layoutText(ctx, size, spec, textWidth);
    const blocksTop = footerBaseline - footer - 36 - blocks.height;

    ctx.fillStyle = isPlant ? "#e6cdbd" : "#c9ded0";
    ctx.fillRect(MARGIN, blocksTop - 44, textWidth, 2);
    paintBlocks(ctx, blocks, MARGIN, blocksTop);
    paintFooter(ctx, width - MARGIN, footerBaseline, footer);

    // The number, or the icon when there is none, fills the space above
    const top = MARGIN + 40;
    if (spec.figure) {
        let fontSize = size.figure;
        const text = String(spec.figure.value);
        ctx.fillStyle = isPlant ? CLAY : DEEP_MOSS;
        setFont(ctx, `800 ${fontSize}px ${DISPLAY}`, "-0.02em", "condensed");
        while (ctx.measureText(text).width > textWidth && fontSize > 120) {
            fontSize -= 20;
            setFont(ctx, `800 ${fontSize}px ${DISPLAY}`, "-0.02em", "condensed");
        }
        const ascent = ctx.measureText(text).actualBoundingBoxAscent;
        const baseline = top + ascent;
        ctx.fillText(text, MARGIN, baseline);

        const captionSize = Math.round(fontSize * 0.15);
        setFont(ctx, `600 ${captionSize}px ${DISPLAY}`, "0", "normal");
        ctx.fillStyle = INK;
        ctx.fillText(spec.figure.caption, MARGIN + 6, baseline + captionSize * 1.5);
    } else {
        paintIcon(ctx, ICONS[isPlant ? "plant" : "propagation"], MARGIN, top, size.figure * 0.7, isPlant ? CLAY : POTTING_GREEN);
    }
}

export function paintIcon(ctx, paths, x, y, extent, color) {
    const scale = extent / 24;
    ctx.save();
    ctx.translate(x, y);
    ctx.scale(scale, scale);
    ctx.strokeStyle = color;
    ctx.lineWidth = 1.5;
    ctx.lineCap = "round";
    ctx.lineJoin = "round";
    for (const path of paths)
        ctx.stroke(new Path2D(path));
    ctx.restore();
}

// ---- Text ----

export function setFont(ctx, font, spacing, stretch) {
    ctx.font = font;
    // Not every browser knows these two; the card is only a little wider without them
    if ("letterSpacing" in ctx) ctx.letterSpacing = spacing;
    if ("fontStretch" in ctx) ctx.fontStretch = stretch;
}

// The name, the botanical name and the line, worked out for the width so the card knows how
// tall the text is before it draws anything
function layoutText(ctx, size, spec, maxWidth) {
    const blocks = [];
    let height = 0;

    // The year cards put a small label above the name
    if (spec.kicker) {
        const kickerSize = Math.round(size.latin * 0.8);
        blocks.push({ kind: "kicker", text: spec.kicker, size: kickerSize, top: height });
        height += kickerSize * 1.3 + 14;
    }

    setFont(ctx, `700 ${size.name}px ${DISPLAY}`, "-0.02em", "semi-condensed");
    const nameLines = wrap(ctx, spec.name, maxWidth, size.nameLines);
    const nameHeight = nameLines.length * size.name * 1.1;
    blocks.push({ kind: "name", lines: nameLines, size: size.name, lineHeight: size.name * 1.1, top: height });
    height += nameHeight;

    // ... and a row of numbers with their words under the name
    if (spec.figures?.length) {
        const numSize = Math.round(size.name * 1.2);
        const capSize = Math.round(size.latin * 0.8);
        height += 30;
        blocks.push({ kind: "figures", items: spec.figures, numSize, capSize, top: height });
        height += numSize * 0.72 + 14 + capSize * 1.15;
    }

    if (spec.latin || spec.cultivar) {
        height += 14;
        blocks.push({ kind: "latin", latin: spec.latin, cultivar: spec.cultivar, size: size.latin, top: height });
        height += size.latin * 1.3;
    }

    if (spec.line) {
        setFont(ctx, `400 ${size.line}px ${BODY}`, "0", "normal");
        const lines = wrap(ctx, spec.line, maxWidth, size.lineLines);
        height += 26;
        blocks.push({ kind: "line", lines, size: size.line, lineHeight: size.line * 1.38, top: height });
        height += lines.length * size.line * 1.38;
    }

    return { items: blocks, height, maxWidth };
}

function paintBlocks(ctx, blocks, x, y) {
    for (const block of blocks.items) {
        if (block.kind === "kicker") {
            let fontSize = block.size;
            const text = block.text.toUpperCase();
            setFont(ctx, `600 ${fontSize}px ${BODY}`, "0.06em", "normal");
            while (ctx.measureText(text).width > blocks.maxWidth && fontSize > block.size * 0.6) {
                fontSize -= 2;
                setFont(ctx, `600 ${fontSize}px ${BODY}`, "0.06em", "normal");
            }
            ctx.fillStyle = MUTED;
            ctx.fillText(text, x, y + block.top + block.size);
        } else if (block.kind === "figures") {
            paintFigures(ctx, block, x, y + block.top, blocks.maxWidth);
        } else if (block.kind === "name") {
            setFont(ctx, `700 ${block.size}px ${DISPLAY}`, "-0.02em", "semi-condensed");
            ctx.fillStyle = INK;
            block.lines.forEach((text, i) =>
                ctx.fillText(text, x, y + block.top + block.size * 0.9 + i * block.lineHeight));
        } else if (block.kind === "latin") {
            paintLatin(ctx, block, x, y + block.top + block.size, blocks.maxWidth);
        } else {
            setFont(ctx, `400 ${block.size}px ${BODY}`, "0", "normal");
            ctx.fillStyle = INK;
            block.lines.forEach((text, i) =>
                ctx.fillText(text, x, y + block.top + block.size * 1.05 + i * block.lineHeight));
        }
    }
}

// A row of numbers in Deep Moss with their words in Muted Ink under each, one column each
function paintFigures(ctx, block, x, top, maxWidth) {
    const column = maxWidth / block.items.length;
    block.items.forEach((item, i) => {
        const left = x + i * column;
        const room = column - 24;
        let numSize = block.numSize;
        setFont(ctx, `800 ${numSize}px ${DISPLAY}`, "-0.02em", "condensed");
        while (ctx.measureText(item.value).width > room && numSize > block.numSize * 0.5) {
            numSize -= 4;
            setFont(ctx, `800 ${numSize}px ${DISPLAY}`, "-0.02em", "condensed");
        }
        const baseline = top + block.numSize * 0.72;
        ctx.fillStyle = DEEP_MOSS;
        ctx.fillText(item.value, left, baseline);

        let capSize = block.capSize;
        setFont(ctx, `600 ${capSize}px ${DISPLAY}`, "0", "normal");
        while (ctx.measureText(item.caption).width > room && capSize > block.capSize * 0.6) {
            capSize -= 2;
            setFont(ctx, `600 ${capSize}px ${DISPLAY}`, "0", "normal");
        }
        ctx.fillStyle = MUTED;
        ctx.fillText(item.caption, left, baseline + 14 + capSize);
    });
}

// Genus and species in italic, the cultivar upright in quotes after them
function paintLatin(ctx, block, x, baseline, maxWidth) {
    const parts = [];
    if (block.latin) parts.push({ text: block.latin, style: "italic" });
    if (block.cultivar) parts.push({ text: `${block.latin ? " " : ""}'${block.cultivar}'`, style: "normal" });

    const measure = fontSize => parts.reduce((sum, part) => {
        setFont(ctx, `${part.style} 400 ${fontSize}px ${BODY}`, "0", "normal");
        return sum + ctx.measureText(part.text).width;
    }, 0);

    let fontSize = block.size;
    while (measure(fontSize) > maxWidth && fontSize > block.size * 0.6)
        fontSize -= 2;

    ctx.fillStyle = MUTED;
    let left = x;
    for (const part of parts) {
        setFont(ctx, `${part.style} 400 ${fontSize}px ${BODY}`, "0", "normal");
        ctx.fillText(part.text, left, baseline);
        left += ctx.measureText(part.text).width;
    }
}

export function paintFooter(ctx, right, baseline, fontSize) {
    setFont(ctx, `600 ${fontSize}px ${DISPLAY}`, "0.01em", "normal");
    ctx.fillStyle = MUTED;
    ctx.textAlign = "right";
    ctx.fillText("stikling.app", right, baseline);
    ctx.textAlign = "left";
}

// Breaks text into lines that fit, with an ellipsis when there is more than the lines allow
export function wrap(ctx, text, maxWidth, maxLines) {
    const fits = s => ctx.measureText(s).width <= maxWidth;
    const words = text.replace(/\s+/g, " ").trim().split(" ").filter(Boolean);
    const lines = [];
    let current = "";

    for (const word of words) {
        if (current && fits(`${current} ${word}`)) {
            current = `${current} ${word}`;
            continue;
        }
        if (current)
            lines.push(current);
        current = word;
        // A word wider than a whole line is broken where it has to be
        while (!fits(current) && current.length > 1) {
            let cut = current.length - 1;
            while (cut > 1 && !fits(current.slice(0, cut)))
                cut--;
            lines.push(current.slice(0, cut));
            current = current.slice(cut);
        }
    }
    if (current)
        lines.push(current);

    if (lines.length <= maxLines)
        return lines;

    let last = lines[maxLines - 1];
    while (last.length > 1 && !fits(`${last}…`))
        last = last.slice(0, -1);
    return [...lines.slice(0, maxLines - 1), `${last.trimEnd()}…`];
}
