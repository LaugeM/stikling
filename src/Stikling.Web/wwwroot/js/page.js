// Blazor scrolls to the top after moving to another page, so a link like "help#pests"
// from elsewhere in the app needs a push to reach its section. A link to one answer opens it
export function scrollToFragment() {
    const id = decodeURIComponent(location.hash.slice(1));
    const target = id ? document.getElementById(id) : null;
    if (!target)
        return;
    const details = target instanceof HTMLDetailsElement ? target : target.querySelector("details");
    if (details)
        details.open = true;
    target.scrollIntoView({ behavior: "instant" });
}

// Brings an alert into view and moves focus to it, so a screen reader reads it and the
// sticky save button isn't left focused with nothing seeming to happen. One that fills most of the screen
// is shown from its top, since the middle of it would leave the start above the screen
export function showAlert(id) {
    const element = document.getElementById(id);
    if (!element)
        return;
    const block = element.getBoundingClientRect().height > window.innerHeight * 0.6 ? "start" : "center";
    element.scrollIntoView({ behavior: window.stiklingTheme.reducedMotion() ? "auto" : "smooth", block });
    element.focus({ preventScroll: true });
}

// Brings a field into view and focuses it, for a link that is about changing that one field
export function focusField(id) {
    const element = document.getElementById(id);
    if (!element)
        return;
    element.scrollIntoView({ behavior: "instant", block: "center" });
    element.focus({ preventScroll: true });
}

// Brings a section that was just opened on the page into view
export function scrollToId(id) {
    document.getElementById(id)?.scrollIntoView({ behavior: window.stiklingTheme.reducedMotion() ? "auto" : "smooth", block: "start" });
}

// The languages the browser is set to, most preferred first, like ["da-DK", "da", "en"]
export function languages() {
    return navigator.languages?.length ? [...navigator.languages] : [navigator.language];
}

// Enter in a search box picks the first result, in the element its aria-controls names, instead of
// submitting the form it's in. Returns something to call dispose() on when the box goes away.
// The box is null when it left the page before this ran.
export function enterPicksFirst(input) {
    if (!input)
        return { dispose: () => {} };
    const onKey = event => {
        if (event.key !== "Enter")
            return;
        event.preventDefault();
        document.getElementById(input.getAttribute("aria-controls"))?.querySelector("button")?.click();
    };
    input.addEventListener("keydown", onKey);
    return { dispose: () => input.removeEventListener("keydown", onKey) };
}

// Scrolls to an element and fills it for a moment (the is-found class), for a result opened from Search.
// The page may still be drawing the element, so it looks again for a few seconds.
export function showFound(id) {
    let tries = 0;
    const look = () => {
        const element = document.getElementById(id);
        if (!element) {
            if (++tries < 30)
                setTimeout(look, 100);
            return;
        }
        element.scrollIntoView({ behavior: "instant", block: "center" });
        element.classList.remove("is-found");
        void element.offsetWidth;
        element.classList.add("is-found");
    };
    look();
}

// Puts an id after the # of the address without scrolling, or clears it when id is empty.
export function replaceFragment(id) {
    const hash = id ? `#${encodeURIComponent(id)}` : "";
    history.replaceState(history.state, "", `${location.pathname}${location.search}${hash}`);
}

// Moves focus after jumping to a related Help question: into the reading pane heading on wide screens,
// or to the opened question summary on phone and medium screens.
export function focusHelpTarget(id) {
    const paneTitle = document.getElementById("help-pane-title");
    if (paneTitle && paneTitle.offsetParent !== null) {
        paneTitle.focus();
        return;
    }
    const target = document.getElementById(id);
    if (!target)
        return;
    target.scrollIntoView({ behavior: window.stiklingTheme.reducedMotion() ? "auto" : "smooth", block: "start" });
    const focusable = target.querySelector("summary") ?? target;
    focusable.focus?.({ preventScroll: true });
}

// Brings a box that can't be saved into view and focuses it, opening any folded section it is in
export function showBox(element) {
    for (let section = element.closest("details"); section; section = section.parentElement.closest("details"))
        section.open = true;
    element.scrollIntoView({ behavior: window.stiklingTheme.reducedMotion() ? "auto" : "smooth", block: "center" });
    element.focus({ preventScroll: true });
}
