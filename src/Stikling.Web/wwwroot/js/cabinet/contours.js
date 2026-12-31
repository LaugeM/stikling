// Draws light as a map: a flat colour for each band and a line where one band meets the next, like the height lines
// on a hiking map. The light is a grid of numbers, and the lines are found by where they cross each cell.

import { DAY_STARTS, bandOf } from "./light.js";

// Thin lines inside the bands, in mol a day
const BETWEEN = [1, 2, 4.5, 8.5, 14, 22, 30];

/**
 * Fills a part of a canvas with the light in a grid. The first row of the grid is at the bottom. colors holds the five
 * bands from too little to very bright, and line is the color of the lines.
 */
export function drawBands(ctx, grid, columns, rows, { x, y, width, height }, colors, line) {
    const X = c => x + c * width / (columns - 1), Y = r => y + height - r * height / (rows - 1);
    ctx.fillStyle = colors[0];
    ctx.fillRect(x, y, width, height);

    // Everything lighter than a limit as one shape, and its edge as another
    const trace = (limit, fill) => {
        const area = fill ? new Path2D() : null, edge = new Path2D();
        for (let r = 0; r < rows - 1; r++) {
            const top = Y(r + 1), tall = Y(r) - top;
            let run = -1;
            for (let c = 0; c < columns; c++) {
                const i = r * columns + c;
                const corners = c === columns - 1 ? null : [grid[i], grid[i + 1], grid[i + columns + 1], grid[i + columns]];
                const over = corners === null ? 0 : corners.reduce((sum, value) => sum + (value >= limit), 0);
                // Whole cells next to each other are filled in one go
                if (over === 4) {
                    if (run < 0) run = c;
                    continue;
                }
                if (run >= 0 && fill)
                    area.rect(X(run), top, X(c) - X(run), tall);
                run = -1;
                if (over === 0)
                    continue;
                const points = [[X(c), Y(r)], [X(c + 1), Y(r)], [X(c + 1), top], [X(c), top]], shape = [], crossings = [];
                for (let a = 0; a < 4; a++) {
                    const b = (a + 1) % 4;
                    if (corners[a] >= limit)
                        shape.push(points[a]);
                    if (corners[a] >= limit !== corners[b] >= limit) {
                        const part = (limit - corners[a]) / (corners[b] - corners[a]);
                        const at = [points[a][0] + (points[b][0] - points[a][0]) * part, points[a][1] + (points[b][1] - points[a][1]) * part];
                        shape.push(at);
                        crossings.push(at);
                    }
                }
                if (fill) {
                    shape.forEach((point, n) => n ? area.lineTo(...point) : area.moveTo(...point));
                    area.closePath();
                }
                for (let n = 0; n + 1 < crossings.length; n += 2) {
                    edge.moveTo(...crossings[n]);
                    edge.lineTo(...crossings[n + 1]);
                }
            }
        }
        return { area, edge };
    };

    const edges = DAY_STARTS.map((limit, i) => {
        const { area, edge } = trace(limit, true);
        ctx.fillStyle = ctx.strokeStyle = colors[i + 1];
        // A thin stroke in the same color closes the hairlines between the cells
        ctx.lineWidth = 0.8;
        ctx.fill(area);
        ctx.stroke(area);
        return edge;
    });
    ctx.strokeStyle = line;
    ctx.lineWidth = 0.5;
    ctx.globalAlpha = 0.45;
    for (const limit of BETWEEN)
        ctx.stroke(trace(limit, false).edge);
    ctx.globalAlpha = 1;
    ctx.lineWidth = 1.1;
    for (const edge of edges)
        ctx.stroke(edge);
}

/**
 * Where in each band there is most room for its word, as [band, x, y] with y from the bottom. widths holds the width of
 * each word, and avoid the boxes nothing may be written on, as [x, y, half the width, half the height].
 */
export function wordPlaces(grid, columns, rows, width, height, widths, avoid) {
    const bands = Array.from(grid, bandOf), found = [];
    const stepX = width / (columns - 1), stepY = height / (rows - 1);
    for (let band = 0; band < widths.length; band++) {
        const need = widths[band] / 2 + 5, across = Math.ceil(need / stepX), up = Math.max(1, Math.ceil(9 / stepY));
        let place = null, room = 0;
        for (let r = 1; r < rows - 1; r++) for (let c = 1; c < columns - 1; c++) {
            const x = c * stepX, y = r * stepY;
            if (bands[r * columns + c] !== band || x < need || x > width - need || y < 12 || y > height - 12)
                continue;
            if (avoid.some(([ax, ay, w, h]) => Math.abs(ax - x) < w + need && Math.abs(ay - y) < h + 9))
                continue;
            if (!fits(r, c, band, up, across))
                continue;
            let free = Math.min(y, height - y, 40);
            for (let step = 1; step < 14; step++) {
                const over = r + step < rows ? bands[(r + step) * columns + c] : band, under = r >= step ? bands[(r - step) * columns + c] : band;
                if (over !== band || under !== band) {
                    free = Math.min(free, step * stepY);
                    break;
                }
            }
            const score = free - Math.abs(x - width / 2) * 0.02;
            if (score > room) {
                room = score;
                place = [band, x, y];
            }
        }
        if (place !== null)
            found.push(place);
    }
    return found;

    function fits(r, c, band, up, across) {
        for (let j = -up; j <= up; j++) for (let i = -across; i <= across; i += 2)
            if (bands[(r + j) * columns + c + i] !== band)
                return false;
        return true;
    }
}
