// The search on the Help page. It filters the questions in the page as they are, rather than going
// through Blazor, since the answers are markup in Help.razor and not data. Every word typed has to
// match the start of a word in the question or its answer — "rum" no longer matches inside another
// word — and a question that matches comes before one that matches only in its answer. While
// searching, the topic list stays and each topic shows how many of its answers match, a line under
// the box says how many answers match in all, and only the first question match opens. Returns
// something to call dispose() on when the page goes away.
// With dotNet and linkText, every answer also gets a link at its end that calls dotNet.WriteAbout with the
// question, for the Write to me sheet. The link is added after the search text is taken, so it never matches.

// Everyday words that mean the same in English and Danish, so either one finds the other
const synonyms = [
    ["backup", "sikkerhedskopi"],
    ["map", "kort"],
    ["room", "rum"],
    ["spot", "plads"],
    ["cutting", "stikling"],
    ["pest", "skadedyr"],
    ["water", "vand"],
    ["light", "lys"],
    ["settings", "indstillinger"],
    ["holiday", "ferie"],
    ["away", "væk"],
    ["sitter", "passer"]
];

export function attachSearch(input, noMatch, countLine, dotNet, linkText, countOne, countOther) {
    // The page can be left before this runs, and the elements are gone by then
    if (!input || !noMatch)
        return { setValue: () => { }, clear: () => { }, dispose: () => { } };

    // The same folding as the app's SearchText.Fold: accents off, lower case, å to a, ø to o, æ to ae
    const fold = text => text.normalize("NFD").replace(/[̀-ͯ]/g, "").toLowerCase()
        .replace(/ø/g, "o").replace(/æ/g, "ae");
    // Words are runs of letters or digits
    const wordsOf = text => fold(text).split(/[^\p{L}\p{N}]+/u).filter(word => word);

    const partners = new Map();
    for (const [a, b] of synonyms) {
        const fa = fold(a), fb = fold(b);
        partners.set(fa, [...(partners.get(fa) ?? []), fb]);
        partners.set(fb, [...(partners.get(fb) ?? []), fa]);
    }

    // A typed word matches when it, or one of its synonyms, is the start of a word in the text
    const wordMatches = (word, textWords) => {
        const wanted = [word, ...(partners.get(word) ?? [])];
        return textWords.some(textWord => wanted.some(w => textWord.startsWith(w)));
    };

    const toc = document.querySelector(".help-toc");
    const chips = toc
        ? [...toc.querySelectorAll("a")].map(chip => ({ chip, title: chip.textContent, id: chip.hash.slice(1) }))
        : [];
    const sections = [...document.querySelectorAll(".help-section")].map(section => ({
        section,
        id: section.id,
        items: [...section.querySelectorAll(".help-item")].map(item => {
            const summary = item.querySelector("summary");
            return {
                item,
                question: wordsOf(summary ? summary.textContent : ""),
                answer: wordsOf(item.textContent)
            };
        })
    }));
    const sectionById = new Map(sections.map(s => [s.id, s.section]));
    const writeLinks = [];
    if (dotNet && linkText) {
        for (const { items } of sections) {
            for (const { item } of items) {
                const summary = item.querySelector("summary");
                if (!summary)
                    continue;
                const question = summary.textContent.trim();
                const paragraph = document.createElement("p");
                paragraph.className = "help-write";
                const button = document.createElement("button");
                button.type = "button";
                button.className = "btn btn-link p-0 align-baseline";
                button.textContent = linkText;
                button.addEventListener("click", () => dotNet.invokeMethodAsync("WriteAbout", question));
                paragraph.append(button);
                item.append(paragraph);
                writeLinks.push(paragraph);
            }
        }
    }

    // The ones the search opened, so it closes them again without closing what someone opened by hand
    const opened = new Set();

    const filter = () => {
        const words = wordsOf(input.value);
        const searching = words.length > 0;
        let total = 0;
        let firstQuestionMatch = null;
        let firstMatch = null;

        for (const { section, items } of sections) {
            const visible = [];
            for (const entry of items) {
                const match = !searching || words.every(word => wordMatches(word, entry.answer));
                const inQuestion = match && searching && words.every(word => wordMatches(word, entry.question));
                entry.item.hidden = !match;
                entry.item.classList.remove("help-first", "help-last");
                entry.item.style.order = "";
                if (match) {
                    if (searching)
                        entry.item.style.order = inQuestion ? 0 : 1;
                    visible.push({ item: entry.item, inQuestion });
                    if (inQuestion && !firstQuestionMatch)
                        firstQuestionMatch = entry.item;
                    if (!firstMatch)
                        firstMatch = entry.item;
                }
            }
            // Question matches first, then the ones that match only in the answer, in page order
            visible.sort((a, b) => (a.inQuestion === b.inQuestion ? 0 : a.inQuestion ? -1 : 1));
            if (searching && visible.length > 0) {
                visible[0].item.classList.add("help-first");
                visible[visible.length - 1].item.classList.add("help-last");
            }
            section.hidden = searching && visible.length === 0;
            section.classList.toggle("help-searching", searching);
            section.visibleCount = visible.length;
            total += visible.length;
        }

        // Only the first question match opens, or the first match when none match in a question
        const toOpen = new Set(searching ? [firstQuestionMatch ?? firstMatch].filter(Boolean) : []);
        for (const item of opened) {
            if (toOpen.has(item))
                continue;
            item.open = false;
            opened.delete(item);
        }
        for (const item of toOpen) {
            if (item.open)
                continue;
            item.open = true;
            opened.add(item);
        }

        for (const { chip, title, id } of chips) {
            const count = searching ? (sectionById.get(id)?.visibleCount ?? 0) : 0;
            chip.textContent = searching ? `${title} · ${count}` : title;
            chip.classList.toggle("empty", searching && count === 0);
            if (searching && count === 0)
                chip.setAttribute("aria-disabled", "true");
            else
                chip.removeAttribute("aria-disabled");
        }

        if (countLine) {
            countLine.hidden = !searching;
            if (searching)
                countLine.textContent = (total === 1 ? countOne : countOther).replace("{0}", total);
        }
        noMatch.hidden = !searching || total > 0;
    };

    const clear = () => {
        input.value = "";
        filter();
    };

    const onKey = event => {
        if (event.key === "Escape" && input.value)
            clear();
    };

    // On a wide screen the topic list marks the topic in view. A topic counts once its top is in
    // the upper part of the screen, so the last one to get there is the one being read.
    let observer = null;
    if (toc && matchMedia("(min-width: 64rem)").matches) {
        const links = new Map([...toc.querySelectorAll("a")].map(link => [link.hash.slice(1), link]));
        const mark = id => {
            for (const [name, link] of links) {
                link.classList.toggle("current", name === id);
                if (name === id)
                    link.setAttribute("aria-current", "location");
                else
                    link.removeAttribute("aria-current");
            }
        };
        observer = new IntersectionObserver(entries => {
            const entering = entries.filter(entry => entry.isIntersecting);
            if (entering.length > 0)
                mark(entering[entering.length - 1].target.id);
        }, { rootMargin: "0px 0px -75% 0px" });
        for (const { section } of sections)
            observer.observe(section);
    }

    input.addEventListener("input", filter);
    input.addEventListener("keydown", onKey);
    return {
        // Puts a search in the box, like the one typed on the Search page
        setValue: value => {
            input.value = value;
            filter();
        },
        clear: () => {
            clear();
            input.focus();
        },
        dispose: () => {
            observer?.disconnect();
            for (const paragraph of writeLinks)
                paragraph.remove();
            input.removeEventListener("input", filter);
            input.removeEventListener("keydown", onKey);
        }
    };
}
