// The light map as a picture to keep or send. The SVG on top of the map takes its look from the page's stylesheet,
// which a picture can't reach, so every part gets its look written on it first.

const LOOK = ["fill", "stroke", "stroke-width", "stroke-dasharray", "opacity", "font-size", "font-weight", "text-anchor", "dominant-baseline"];
const FONT = "'Bricolage Grotesque', system-ui, sans-serif";
const EDGE = 24;

/** A PNG with the map, what it says and a line about where it is from. */
export async function picture({ root, canvas, svg, bands, title, line, foot, gap }) {
    const width = svg.clientWidth, height = svg.clientHeight, look = getComputedStyle(root);
    const color = name => look.getPropertyValue(name).trim();
    const out = document.createElement("canvas"), ctx = out.getContext("2d"), full = Math.max(width + EDGE * 2, 380);
    const lines = (words, font, wide) => {
        ctx.font = font;
        const found = [""];
        for (const word of words.split(" ")) {
            const next = `${found.at(-1)} ${word}`.trim();
            if (ctx.measureText(next).width > wide && found.at(-1) !== "") found.push(word);
            else found[found.length - 1] = next;
        }
        return found;
    };
    const big = `700 22px ${FONT}`, small = "14px system-ui, sans-serif", bold = `600 14px ${FONT}`;
    const heads = lines(title, big, full - EDGE * 2), feet = lines(foot, small, full - EDGE * 2), about = lines(line, small, full - EDGE * 2);
    const top = EDGE + heads.length * 28 + about.length * 20 + 12, under = top + height + 16;
    const total = under + bands.length * 26 + 10 + feet.length * 20 + EDGE - 6;
    const sharp = Math.max(1, Math.min(3, canvas.width / width));
    out.width = full * sharp;
    out.height = total * sharp;
    ctx.scale(sharp, sharp);
    ctx.textBaseline = "top";
    ctx.fillStyle = color("--pa-surface");
    ctx.fillRect(0, 0, full, total);
    const write = (rows, x, y, step, font, fill) => {
        ctx.font = font;
        ctx.fillStyle = fill;
        rows.forEach((row, i) => ctx.fillText(row, x, y + i * step));
    };
    write(heads, EDGE, EDGE, 28, big, color("--pa-text"));
    write(about, EDGE, EDGE + heads.length * 28, 20, small, color("--pa-muted"));

    const left = (full - width) / 2;
    ctx.drawImage(canvas, left, top, width, height);
    write([gap.text], left, top + gap.top + gap.height / 2 - 8, 0, bold, color("--pa-text"));
    ctx.drawImage(await overlay(svg, width, height), left, top, width, height);

    bands.forEach(({ band, name, share }, i) => {
        const y = under + i * 26;
        ctx.fillStyle = color(`--light-${band}`);
        ctx.strokeStyle = color("--pa-text");
        ctx.fillRect(EDGE, y, 24, 18);
        ctx.strokeRect(EDGE + 0.5, y + 0.5, 23, 17);
        write([name], EDGE + 34, y + 1, 0, bold, color("--pa-text"));
        ctx.textAlign = "right";
        write([share], full - EDGE, y + 1, 0, bold, color("--pa-text"));
        ctx.textAlign = "left";
    });
    write(feet, EDGE, under + bands.length * 26 + 10, 20, small, color("--pa-muted"));
    return await new Promise((done, failed) => out.toBlob(blob => blob ? done(blob) : failed(new Error("No picture")), "image/png"));
}

/** An SVG on the page as an image, with the look the stylesheet gives it. */
export async function overlay(svg, width, height) {
    const copy = svg.cloneNode(true), real = svg.querySelectorAll("*");
    copy.querySelectorAll("*").forEach((part, i) => {
        const look = getComputedStyle(real[i]);
        part.setAttribute("style", LOOK.map(name => `${name}:${look.getPropertyValue(name)}`).join(";") + `;font-family:${FONT.replaceAll("'", "")}`);
    });
    copy.setAttribute("xmlns", "http://www.w3.org/2000/svg");
    copy.setAttribute("width", width);
    copy.setAttribute("height", height);
    copy.removeAttribute("style");
    const image = new Image();
    image.src = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(new XMLSerializer().serializeToString(copy))}`;
    await image.decode();
    return image;
}
