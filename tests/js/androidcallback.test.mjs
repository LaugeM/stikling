import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import vm from "node:vm";
import { takeAppLink } from "../../src/Stikling.Web/wwwroot/js/androidcallback.js";

const template = readFileSync(new URL("../../src/Stikling.Web/wwwroot/index.html", import.meta.url), "utf8");
const early = template.match(/<script id="android-sign-in">([\s\S]*?)<\/script>/)[1];

// Opens an address: the script in index.html first, then the page asks for its link.
function arrive(address) {
    const window = {};
    const urls = [];
    const location = new URL(address, "https://stikling.app");
    vm.runInNewContext(early, {
        window, location,
        history: { state: null, replaceState: (state, title, url) => urls.push(url) },
        document: { querySelector: () => ({}) }
    });
    globalThis.window = window;
    return { link: takeAppLink(), again: takeAppLink(), window, urls };
}

// What Android makes of the link (Intent.parseUri), as far as the app can see it.
function opened(link) {
    const [address, intent] = link.split("#Intent;");
    assert.ok(intent.endsWith(";end"));
    const extras = Object.fromEntries(intent.slice(0, -4).split(";").map(part => part.split(/=(.*)/s).slice(0, 2)));
    return { url: new URL(address.replace("intent://", `${extras.scheme}://`)), extras };
}

test("a finished sign-in leaves the address and comes back once as a link to the app", () => {
    const { link, again, window, urls } = arrive("/auth/android-callback?code=a-code&state=a-state&iss=https%3A%2F%2Fclerk.stikling.app");

    assert.deepEqual(urls, ["/auth/android-callback"]);
    const { url, extras } = opened(link);
    assert.equal(url.origin + url.pathname, "https://stikling.app/auth/android-callback");
    assert.deepEqual([...url.searchParams], [["code", "a-code"], ["state", "a-state"], ["iss", "https://clerk.stikling.app"]]);
    assert.equal(extras.package, "app.stikling");
    assert.equal(decodeURIComponent(extras["S.browser_fallback_url"]), "https://stikling.app/auth/android-callback");
    assert.equal(again, null);
    assert.equal("stiklingAndroidSignIn" in window, false);
});

test("nothing in the values can change where the link goes", () => {
    const nasty = "x#Intent;package=evil.app;S.a=b;end&c=d";
    const { link } = arrive(`/auth/android-callback?code=${encodeURIComponent(nasty)}&state=s&component=evil&code=second`);

    const { url, extras } = opened(link);
    assert.equal(extras.package, "app.stikling");
    assert.deepEqual(Object.keys(extras), ["scheme", "package", "S.browser_fallback_url"]);
    assert.deepEqual([...url.searchParams], [["code", nasty], ["state", "s"]]);
});

test("a refused sign-in goes back to the app too", () => {
    const { link } = arrive("/auth/android-callback/?error=access_denied&error_description=No+thanks&state=s");
    assert.deepEqual([...opened(link).url.searchParams], [["state", "s"], ["error", "access_denied"], ["error_description", "No thanks"]]);
});

test("there is no link without an answer to a sign-in", () => {
    for (const query of ["", "?", "?code=a", "?state=s", "?code=&state=s", "?other=1&state=s"])
        assert.equal(arrive("/auth/android-callback" + query).link, null, query);
});

test("other addresses keep their query and hold on to nothing", () => {
    const { link, urls } = arrive("/plants?code=a&state=s");
    assert.equal(link, null);
    assert.deepEqual(urls, []);
});
