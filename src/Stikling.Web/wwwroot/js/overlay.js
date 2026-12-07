// A full-screen overlay (the photo viewer, comparing two photos, the Same angle camera and the label
// scanner) is a native <dialog> opened with showModal, so the page behind it is inert and focus stays
// inside, as with a sheet (sheet.js). Escape is left to the overlay's own keys, since in some of them it
// steps back first, like out of framing a photo. Any other request to close, like the back gesture on
// Android, asks the overlay to step back the same way. Focus goes back to where it was once it closes.

// Escape and the cancel it causes arrive one after the other, so a cancel this soon after Escape is that one
const ESCAPE_WINDOW_MS = 250;

export function open(dialog, owner, generation) {
    if (!dialog)
        return;

    if (!dialog.dataset.wired) {
        dialog.dataset.wired = "true";
        dialog.addEventListener("keydown", event => {
            if (event.key === "Escape")
                dialog.stiklingEscapeAt = performance.now();
        }, true);
        dialog.addEventListener("cancel", event => {
            // When the browser won't let it be stopped, the dialog closes and "close" tells Blazor
            if (!event.cancelable)
                return;
            event.preventDefault();
            if (performance.now() - (dialog.stiklingEscapeAt ?? -Infinity) > ESCAPE_WINDOW_MS)
                dialog.stiklingOwner?.invokeMethodAsync("Cancel", dialog.stiklingGeneration);
        });
        // The event comes late, so it says which opening it closed and Blazor drops one it already knows about
        dialog.addEventListener("close", () => {
            restoreFocus(dialog);
            if (!dialog.open)
                dialog.stiklingOwner?.invokeMethodAsync("Closed", dialog.stiklingGeneration);
        });
    }

    dialog.stiklingOwner = owner;
    dialog.stiklingGeneration = generation;
    if (dialog.open)
        return;
    dialog.stiklingReturnFocus = document.activeElement;
    dialog.showModal();
}

export function close(dialog) {
    if (!dialog)
        return;
    if (dialog.open)
        dialog.close();
    restoreFocus(dialog);
}

// The component is going away: close without telling Blazor, which has let go of the overlay. The dialog
// may already be out of the page, which ends the modal on its own but leaves focus on nothing.
export function release(dialog) {
    if (!dialog)
        return;
    dialog.stiklingOwner = null;
    close(dialog);
}

function restoreFocus(dialog) {
    const back = dialog.stiklingReturnFocus;
    dialog.stiklingReturnFocus = null;
    const lost = !document.activeElement || document.activeElement === document.body || dialog.contains(document.activeElement);
    if (back?.isConnected && lost && typeof back.focus === "function")
        back.focus({ preventScroll: true });
}
