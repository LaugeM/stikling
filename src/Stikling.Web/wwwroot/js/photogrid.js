// Tells the All photos page how many square photos its stylesheet puts side by side, and how tall a row of them
// is, so the page can draw only the rows on screen. The element is an empty grid with the same styles as the photos.
const watching = new WeakMap();

export function observe(element, dotNetRef) {
    unobserve(element);
    let last = "";
    const update = () => {
        const style = getComputedStyle(element);
        const widths = style.gridTemplateColumns.split(" ").map(parseFloat).filter(width => width > 0);
        if (widths.length === 0) return;
        const row = Math.round((widths[0] + (parseFloat(style.columnGap) || 0)) * 100) / 100;
        const now = `${widths.length} ${row}`;
        if (now === last) return;
        last = now;
        dotNetRef.invokeMethodAsync("SetGrid", widths.length, row);
    };
    const observer = new ResizeObserver(update);
    observer.observe(element);
    watching.set(element, observer);
    update();
}

export function unobserve(element) {
    watching.get(element)?.disconnect();
    watching.delete(element);
}
