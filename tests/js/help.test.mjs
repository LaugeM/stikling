import test from "node:test";
import assert from "node:assert/strict";

import { attachSearch } from "../../src/Stikling.Web/wwwroot/js/help.js";

// --- A small fake of the Help page: a topic list, sections and the questions in them ---

class FakeElement {
    constructor(tag, text = "", id = "") {
        this.tag = tag;
        this.text = text;
        this.id = id;
        this.hash = id ? `#${id}` : "";
        this.kids = [];
        this.hidden = false;
        this.open = false;
        this.style = {};
        this.value = "";
        this.listeners = {};
        this.classes = new Set();
        this.attributes = {};
        this.classList = {
            add: (...names) => names.forEach(name => this.classes.add(name)),
            remove: (...names) => names.forEach(name => this.classes.delete(name)),
            toggle: (name, on) => (on ? this.classes.add(name) : this.classes.delete(name))
        };
    }

    get textContent() { return this.kids.length ? this.kids.map(kid => kid.textContent).join(" ") : this.text; }
    set textContent(value) { this.kids = []; this.text = String(value); }

    append(kid) { this.kids.push(kid); }
    setAttribute(name, value) { this.attributes[name] = value; }
    removeAttribute(name) { delete this.attributes[name]; }
    addEventListener(name, listener) { this.listeners[name] = listener; }
    removeEventListener(name) { delete this.listeners[name]; }
    focus() { }

    find(match) {
        const found = [];
        for (const kid of this.kids) {
            if (match(kid))
                found.push(kid);
            found.push(...kid.find(match));
        }
        return found;
    }

    querySelectorAll(selector) { return this.find(kid => kid.matches(selector)); }
    querySelector(selector) { return this.querySelectorAll(selector)[0] ?? null; }

    matches(selector) {
        return {
            summary: this.tag === "summary",
            a: this.tag === "a",
            ".help-toc": this.tag === "nav",
            ".help-section": this.tag === "section",
            ".help-item": this.tag === "details"
        }[selector] ?? false;
    }
}

const item = (question, answer) => {
    const details = new FakeElement("details");
    details.append(new FakeElement("summary", question));
    details.append(new FakeElement("p", answer));
    return details;
};

const section = (id, items) => {
    const element = new FakeElement("section", "", id);
    items.forEach(entry => element.append(entry));
    return element;
};

// Two topics. The first has a question about a room and one that only mentions it in the answer.
const page = () => {
    const root = new FakeElement("root");
    const nav = new FakeElement("nav");
    nav.append(new FakeElement("a", "Start", "start"));
    nav.append(new FakeElement("a", "Data", "data"));
    const start = section("start", [
        item("Hvad bruger jeg planter til?", "Du kan sætte dem i et rum."),
        item("Hvad er et rum?", "Et sted i hjemmet."),
        item("Hvad er en plads?", "En plads er et sted i et rum.")
    ]);
    const data = section("data", [item("Hvordan tager jeg en backup?", "Du får en sikkerhedskopi som en fil.")]);
    [nav, start, data].forEach(element => root.append(element));
    globalThis.document = { querySelector: s => root.querySelector(s), querySelectorAll: s => root.querySelectorAll(s) };
    globalThis.matchMedia = () => ({ matches: false });
    const input = new FakeElement("input");
    const noMatch = new FakeElement("div");
    const countLine = new FakeElement("div");
    const search = attachSearch(input, noMatch, countLine, null, null, "{0} svar", "{0} svar");
    const type = value => {
        input.value = value;
        input.listeners.input();
    };
    return { nav, start, data, noMatch, countLine, search, type };
};

const hiddenOf = element => element.kids.filter(kid => kid.tag === "details").map(kid => kid.hidden);

test("a word that matches shows the answers, the count and the count on each topic", () => {
    const { nav, start, data, countLine, noMatch, type } = page();
    type("rum");

    assert.deepEqual(hiddenOf(start), [false, false, false]);
    assert.equal(data.hidden, true);
    assert.equal(countLine.hidden, false);
    assert.equal(countLine.textContent, "3 svar");
    assert.equal(noMatch.hidden, true);
    assert.deepEqual(nav.kids.map(chip => chip.textContent), ["Start · 3", "Data · 0"]);
    assert.equal(nav.kids[1].classes.has("empty"), true);
    assert.equal(nav.kids[1].attributes["aria-disabled"], "true");
    assert.equal(nav.kids[0].classes.has("empty"), false);
});

test("question matches come before answer-only matches, and only the first question match opens", () => {
    const { start, type } = page();
    type("rum");

    const [mentions, question, place] = start.kids;
    assert.equal(question.style.order, 0);
    assert.equal(mentions.style.order, 1);
    assert.equal(place.style.order, 1);
    assert.deepEqual([mentions.open, question.open, place.open], [false, true, false]);
});

test("a word is matched from the start of a word, and either language finds the other", () => {
    const { start, data, countLine, noMatch, type } = page();

    type("um");
    assert.equal(noMatch.hidden, false);
    assert.equal(countLine.textContent, "0 svar");

    type("room");
    assert.equal(countLine.textContent, "3 svar");

    type("backup");
    assert.equal(countLine.textContent, "1 svar");
    assert.equal(data.hidden, false);
    assert.equal(start.hidden, true);
});

test("accents and æ, ø, å are folded", () => {
    const { countLine, type } = page();
    type("sætte");
    assert.equal(countLine.textContent, "1 svar");
    type("saette");
    assert.equal(countLine.textContent, "1 svar");
});

test("clearing the box brings back the page and hides the count", () => {
    const { nav, start, countLine, type } = page();
    type("rum");
    type("");

    assert.equal(countLine.hidden, true);
    assert.deepEqual(hiddenOf(start), [false, false, false]);
    assert.deepEqual(nav.kids.map(chip => chip.textContent), ["Start", "Data"]);
});

test("setValue puts a search in the box", () => {
    const { countLine, search } = page();
    search.setValue("rum");
    assert.equal(countLine.textContent, "3 svar");
});
