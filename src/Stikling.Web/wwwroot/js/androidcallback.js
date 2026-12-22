// The way back to the Android app from its sign-in page. The browser normally opens the app itself, but it can
// refuse when nobody tapped anything, and then the page at this address opens instead. A tap on a link that names
// the app gets through.

const PAGE = "stikling.app/auth/android-callback";

// What Clerk sends back (RFC 6749 4.1.2 and RFC 9207). Nothing else from the address goes on to the app.
const KNOWN = ["code", "state", "iss", "error", "error_description"];

// The link that finishes the sign-in in the app, or null when the address had no answer to a sign-in. index.html took
// the answer out of the address. It is read once and never stored.
export function takeAppLink() {
    const values = new URLSearchParams(window.stiklingAndroidSignIn ?? "");
    delete window.stiklingAndroidSignIn;
    if (!values.get("state") || !(values.get("code") || values.get("error"))) return null;

    const query = KNOWN.filter(name => values.get(name))
        .map(name => `${name}=${encodeURIComponent(values.get(name))}`)
        .join("&");
    // Without the app on the phone the browser comes back here with no answer, and the page says the app is needed.
    const fallback = encodeURIComponent(`https://${PAGE}`);
    return `intent://${PAGE}?${query}#Intent;scheme=https;package=app.stikling;S.browser_fallback_url=${fallback};end`;
}
