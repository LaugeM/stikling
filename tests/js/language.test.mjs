import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import vm from "node:vm";

// language.js is a plain script in <head>, not a module, so it is run in a context of its own
const source = readFileSync(new URL("../../src/Stikling.Web/wwwroot/js/language.js", import.meta.url), "utf8");

function page({
    at = "/", base = "/", hreflang = ["en", "da", "x-default"],
    languages = ["en-US"], chosen = null, lang = "en", bars = []
} = {}) {
    const links = hreflang.map(code => ({ getAttribute: () => code }));
    const suggestions = bars.map(code => ({ hidden: true, getAttribute: () => code }));
    const html = {
        lang,
        classes: new Set(),
        classList: { add: name => html.classes.add(name), remove: name => html.classes.delete(name) },
        setAttribute(name, value) { this[name] = value; },
        removeAttribute(name) { delete this[name]; }
    };
    const location = new URL(at, "https://stikling.app");
    const history = {
        state: { entry: 7 },
        urls: [],
        replaceState(state, title, url) {
            this.state = state;
            this.urls.push(url);
            location.href = new URL(url, location).href;
        }
    };
    const stored = new Map(chosen ? [["stikling-language", chosen]] : []);
    const localStorage = {
        getItem: key => stored.get(key) ?? null,
        setItem: (key, value) => stored.set(key, value),
        removeItem: key => stored.delete(key)
    };
    const document = {
        readyState: "complete",
        baseURI: location.origin + base,
        documentElement: html,
        querySelectorAll: selector => selector.startsWith("link") ? links : suggestions
    };
    const window = {};
    vm.runInNewContext(source, { window, document, localStorage, navigator: { languages }, history, location, URL });
    return { language: window.stiklingLanguage, html, suggestions, location, history };
}

const protectedFrom = html => html.translate === "no" && html.classes.has("notranslate");

test("the public page keeps its address until the app opens, then drops the prefix once", () => {
    for (const [at, route] of [["/da/", "/"], ["/da", "/"], ["/da/help", "/help"], ["/da/guides/a", "/guides/a"]]) {
        const { language, location, history } = page({ at, lang: "da" });
        assert.equal(language.page(), "da");
        assert.deepEqual(history.urls, []);
        assert.equal(location.pathname, at);

        language.stripAddress();
        language.stripAddress();
        assert.equal(location.pathname, route);
        assert.deepEqual(history.urls, [route]);
        assert.equal(language.page(), "da");
    }
});

test("the base path, history state, current query and fragment are kept", () => {
    const { language, location, history } = page({ at: "/site/da/help?rum=1", base: "/site/", lang: "da" });
    const state = history.state;
    location.hash = "#top";
    language.stripAddress();
    assert.deepEqual(history.urls, ["/site/help?rum=1#top"]);
    assert.equal(history.state, state);
});

test("the Open link's marker comes off with the language, and the rest of the address stays", () => {
    for (const { at, base, lang, route } of [
        { at: "/da/#open", base: "/", lang: "da", route: "/" },
        { at: "/da/help#open", base: "/", lang: "da", route: "/help" },
        { at: "/da/help#top", base: "/", lang: "da", route: "/help#top" },
        { at: "/site/da/?rum=1#open", base: "/site/", lang: "da", route: "/site/?rum=1" },
        { at: "/#open", base: "/", lang: "en", route: "/" }
    ]) {
        const { language, location, history } = page({ at, base, lang });
        const state = history.state;

        language.stripAddress();
        assert.deepEqual(history.urls, [route]);
        assert.equal(location.pathname + location.search + location.hash, route);
        assert.equal(history.state, state);
    }
});

test("addresses without a ready language prefix are left alone, including localhost", () => {
    for (const args of [{ at: "/" }, { at: "/help" }, { at: "/en/help" }, { at: "/de/help" }, { at: "/da/help", hreflang: [] }]) {
        const { language, history } = page(args);
        assert.equal(language.page(), null);
        language.stripAddress();
        assert.deepEqual(history.urls, []);
    }
});

test("the language of the page comes before the browser's, before and after the address is stripped", () => {
    const { language } = page({ at: "/da/help", lang: "da", languages: ["en-GB", "da-DK"] });

    assert.deepEqual([...language.browser()], ["da", "en-GB", "da-DK"]);
    language.stripAddress();
    assert.deepEqual([...language.browser()], ["da", "en-GB", "da-DK"]);

    const plain = page({ at: "/help", languages: ["en-GB"] });
    assert.deepEqual([...plain.language.browser()], ["en-GB"]);

    const chosen = page({ at: "/da/help", lang: "da", languages: ["en-GB"], chosen: "en" });
    assert.deepEqual([...chosen.language.browser()], ["en-GB"]);
});

test("a Danish browser on the English front page is offered the Danish page", () => {
    const { suggestions, html } = page({ at: "/", languages: ["da-DK", "en-US"], bars: ["da"] });
    assert.equal(protectedFrom(html), false);
    assert.equal(suggestions[0].hidden, false);
});

test("nothing is offered when the browser starts with the page's own language", () => {
    const english = page({ at: "/", languages: ["en-GB"], bars: ["da"] });
    assert.equal(english.suggestions[0].hidden, true);

    const danish = page({ at: "/da/", lang: "da", languages: ["da-DK"], bars: ["en"] });
    assert.equal(danish.suggestions[0].hidden, true);
});

test("nothing is offered once a language has been chosen", () => {
    const { suggestions } = page({ at: "/", languages: ["da-DK"], chosen: "en", bars: ["da"] });
    assert.equal(suggestions[0].hidden, true);
});

test("the Danish front page is left for the browser to translate for others", () => {
    const { html } = page({ at: "/da/", lang: "da", languages: ["en-GB"] });
    assert.equal(protectedFrom(html), false);
});

test("the static page's own language is protected while it is still static", () => {
    const danish = page({ at: "/da/help", lang: "da", languages: ["da-DK", "en-GB"] });
    assert.equal(protectedFrom(danish.html), true);

    const chosen = page({ at: "/", languages: ["en-GB"], chosen: "da" });
    assert.equal(protectedFrom(chosen.html), true);
});

test("a static English page keeps its language and stays translatable for a Danish browser", () => {
    const { html } = page({ at: "/", languages: ["da-DK"] });

    assert.equal(html.lang, "en");
    assert.equal(protectedFrom(html), false);
});

test("the page is set to the language the app will open in when the app starts downloading", () => {
    for (const at of ["/", "/help", "/plants/3"]) {
        const { language, html } = page({ at, languages: ["da-DK"] });

        language.opening();
        assert.equal(html.lang, "da");
        assert.equal(protectedFrom(html), true);

        language.stripAddress();
        assert.equal(html.lang, "da");
        assert.equal(protectedFrom(html), true);
    }
});

test("starting the app leaves the language alone when one is chosen or the browser's isn't offered", () => {
    const chosen = page({ at: "/", languages: ["da-DK"], chosen: "en" });
    chosen.language.opening();
    assert.equal(chosen.html.lang, "en");

    const other = page({ at: "/", languages: ["de-DE"] });
    other.language.opening();
    assert.equal(other.html.lang, "en");
    assert.equal(protectedFrom(other.html), false);
});

test("an English page stays translatable for a browser the app has no language for", () => {
    const { language, html } = page({ at: "/", languages: ["de-DE"] });

    language.stripAddress();
    assert.equal(protectedFrom(html), false);
});

test("the language the page arrived in is protected when the app starts", () => {
    const { language, html } = page({ at: "/da/help", lang: "da", languages: ["da-DK"] });

    language.stripAddress();
    assert.equal(html.lang, "da");
    assert.equal(protectedFrom(html), true);
});

test("a chosen language is used, kept and protected, and the address still comes off", () => {
    const { language, html, history, location } = page({
        at: "/da/",
        lang: "da",
        languages: ["en-GB"],
        chosen: "en"
    });

    assert.equal(language.get(), "en");
    assert.equal(html.lang, "en");
    assert.equal(protectedFrom(html), true);

    language.stripAddress();
    assert.deepEqual(history.urls, ["/"]);
    assert.equal(location.pathname, "/");
    assert.equal(language.get(), "en");
});

test("set stores the choice and show does not", () => {
    const { language, html } = page({ at: "/", languages: ["en-US"] });

    language.set("da");
    assert.equal(language.get(), "da");
    assert.equal(html.lang, "da");
    assert.equal(protectedFrom(html), true);

    language.set(null);
    assert.equal(language.get(), null);
    assert.equal(protectedFrom(html), false);

    language.show("da");
    assert.equal(language.get(), null);
    assert.equal(html.lang, "da");
});
