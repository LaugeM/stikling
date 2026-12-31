// The cabinet as a picture to keep, send or take to the shop: the drawing, its size, and what each shelf has of room
// and light. drawing is the SVG on the page, or the drawing in 3D as a file.

import { overlay } from "./lightmap-picture.js";

const FONT = "'Bricolage Grotesque', system-ui, sans-serif";
const WIDTH = 720, EDGE = 32, TALLEST = 860, ROW = 46;

export async function picture({ root, drawing, title, line, rows, foot }) {
    const look = getComputedStyle(root), color = name => look.getPropertyValue(name).trim();
    const isFile = drawing instanceof Blob, room = WIDTH - EDGE * 2;
    const image = isFile ? await createImageBitmap(drawing) : null;
    const [wide, high] = isFile ? [image.width, image.height] : drawing.getAttribute("viewBox").split(" ").slice(2).map(Number);
    const scale = Math.min(room / wide, TALLEST / high), width = wide * scale, height = high * scale;

    const out = document.createElement("canvas"), ctx = out.getContext("2d");
    const lines = (words, font) => {
        ctx.font = font;
        const found = [""];
        for (const word of words.split(" ")) {
            const next = `${found.at(-1)} ${word}`.trim();
            if (ctx.measureText(next).width > room && found.at(-1) !== "") found.push(word);
            else found[found.length - 1] = next;
        }
        return found;
    };
    const big = `700 28px ${FONT}`, bold = `600 17px ${FONT}`, small = "15px system-ui, sans-serif";
    const heads = lines(title, big), feet = lines(foot, small);
    const top = EDGE + heads.length * 34 + 34, under = top + height + 24, total = under + rows.length * ROW + 16 + feet.length * 21 + EDGE - 8;
    out.width = WIDTH * 2;
    out.height = total * 2;
    ctx.scale(2, 2);
    ctx.textBaseline = "top";
    ctx.fillStyle = color("--pa-surface");
    ctx.fillRect(0, 0, WIDTH, total);
    const write = (words, x, y, font, fill) => { ctx.font = font; ctx.fillStyle = fill; ctx.fillText(words, x, y); };
    heads.forEach((words, i) => write(words, EDGE, EDGE + i * 34, big, color("--pa-text")));
    write(line, EDGE, EDGE + heads.length * 34 + 2, small, color("--pa-muted"));
    ctx.drawImage(image ?? await overlay(drawing, Math.round(width), Math.round(height)), (WIDTH - width) / 2, top, width, height);

    rows.forEach(({ band, name, about }, i) => {
        const y = under + i * ROW, x = band === null ? EDGE : EDGE + 38;
        ctx.fillStyle = color("--pa-border");
        ctx.fillRect(EDGE, y, room, 1);
        if (band !== null) {
            ctx.fillStyle = color(`--light-${band}`);
            ctx.fillRect(EDGE, y + 11, 26, 26);
            ctx.strokeStyle = color("--pa-text");
            ctx.strokeRect(EDGE + 0.5, y + 11.5, 25, 25);
        }
        write(name, x, y + 15, bold, color("--pa-text"));
        ctx.textAlign = "right";
        write(about, WIDTH - EDGE, y + 16, small, color("--pa-text"));
        ctx.textAlign = "left";
    });
    feet.forEach((words, i) => write(words, EDGE, under + rows.length * ROW + 16 + i * 21, small, color("--pa-muted")));
    return await new Promise((done, failed) => out.toBlob(blob => blob ? done(blob) : failed(new Error("No picture")), "image/png"));
}
