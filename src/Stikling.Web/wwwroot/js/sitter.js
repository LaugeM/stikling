// The plant-sitter sheet is printed from the page itself, so this only has to start the print
// dialog (after the photos on the sheet have loaded) and share or copy the sheet as text.

// Waits for the images on the sheet, so none is missing from the print
export async function print() {
    await printPaper(".sitter-paper");
}

// The same for any paper on a page, like the plant catalogue
export async function printPaper(selector) {
    // Photos show a placeholder until the photo store has a url, so wait for those to turn into images
    // too, and for every image to load. A timeout means a slow or missing photo never holds up the print.
    const deadline = Date.now() + 10000;
    while (Date.now() < deadline) {
        const waiting = document.querySelector(`${selector} .photo-placeholder[data-pending="true"]`) !== null;
        const loading = [...document.querySelectorAll(`${selector} img`)].filter(image => !image.complete);
        if (!waiting && loading.length === 0)
            break;
        await Promise.race([
            Promise.all(loading.map(image => new Promise(resolve => {
                image.addEventListener("load", resolve, { once: true });
                image.addEventListener("error", resolve, { once: true });
            }))),
            new Promise(resolve => setTimeout(resolve, 150))
        ]);
    }
    window.print();
}

// "shared", "cancelled" (closed the share menu), "copied" or "failed"
export async function shareText(text) {
    if (typeof navigator.share === "function") {
        try {
            await navigator.share({ text });
            return "shared";
        } catch (error) {
            if (error?.name === "AbortError")
                return "cancelled";
        }
    }
    return (await copy(text)) ? "copied" : "failed";
}

// Opens a link in a new tab, for the contact on a friend's page. It has to be called from a tap.
export function openLink(url) {
    window.open(url, "_blank", "noopener");
}

async function copy(text) {
    try {
        await navigator.clipboard.writeText(text);
        return true;
    } catch {
        // A browser that won't give the page the clipboard directly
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
}
