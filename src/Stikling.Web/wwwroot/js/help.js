// The search on the Help page. It filters the questions in the page as they are, rather than going
// through Blazor, since the answers are markup in Help.razor and not data. Every word typed has to be in
// the question or its answer. A topic with nothing left is hidden, and when only a few answers match
// they open. Returns something to call dispose() on when the page goes away.
export function attachSearch(input, noMatch) {
    const openUpTo = 5;
    const fold = text => text.normalize("NFD").replace(/[̀-ͯ]/g, "").toLowerCase();
    const toc = document.querySelector(".help-toc");
    // From here the topics are a column beside the answers, which stays while searching
    const wide = window.matchMedia("(min-width: 80rem)");
    const sections = [...document.querySelectorAll(".help-section")].map(section => ({
        section,
        items: [...section.querySelectorAll(".help-item")].map(item => ({ item, text: fold(item.textContent) }))
    }));
    // The ones the search opened, so it closes them again without closing what someone opened by hand
    const opened = new Set();

    const filter = () => {
        const words = fold(input.value).split(/\s+/).filter(word => word);
        const searching = words.length > 0;
        const matches = [];

        for (const { section, items } of sections) {
            const visible = [];
            for (const { item, text } of items) {
                const match = !searching || words.every(word => text.includes(word));
                item.hidden = !match;
                item.classList.remove("help-first", "help-last");
                if (match)
                    visible.push(item);
            }
            section.hidden = visible.length === 0;
            section.classList.toggle("help-searching", searching);
            if (searching && visible.length > 0) {
                visible[0].classList.add("help-first");
                visible[visible.length - 1].classList.add("help-last");
                matches.push(...visible);
            }
        }

        const toOpen = new Set(searching && matches.length <= openUpTo ? matches : []);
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

        if (toc) {
            toc.hidden = searching && !wide.matches;
            for (const link of toc.querySelectorAll("a"))
                link.hidden = !!document.getElementById(link.hash.slice(1))?.hidden;
        }
        noMatch.hidden = !searching || matches.length > 0;
    };

    const clear = () => {
        input.value = "";
        filter();
    };

    const onKey = event => {
        if (event.key === "Escape" && input.value)
            clear();
    };

    input.addEventListener("input", filter);
    input.addEventListener("keydown", onKey);
    wide.addEventListener("change", filter);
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
            input.removeEventListener("input", filter);
            input.removeEventListener("keydown", onKey);
            wide.removeEventListener("change", filter);
        }
    };
}

// On a wide screen the topics are a column beside the answers. This marks the link of the topic being
// read with aria-current, so the column shows where you are. Returns something to call dispose() on.
export function markTopicInView() {
    const toc = document.querySelector(".help-toc");
    const wide = window.matchMedia("(min-width: 80rem)");
    const sections = [...document.querySelectorAll(".help-section")];
    if (!toc || sections.length === 0)
        return { dispose: () => { } };

    const inBand = new Set();
    let current = null;

    const mark = () => {
        // The first topic touching the band near the top of the screen. When none does, the last one stays.
        const first = sections.find(section => inBand.has(section));
        if (first)
            current = first;
        for (const link of toc.querySelectorAll("a")) {
            const on = wide.matches && current !== null && link.hash === "#" + current.id;
            if (on)
                link.setAttribute("aria-current", "true");
            else
                link.removeAttribute("aria-current");
        }
    };

    const observer = new IntersectionObserver(entries => {
        for (const entry of entries) {
            if (entry.isIntersecting)
                inBand.add(entry.target);
            else
                inBand.delete(entry.target);
        }
        mark();
    }, { rootMargin: "-20% 0px -65% 0px" });
    for (const section of sections)
        observer.observe(section);
    wide.addEventListener("change", mark);

    return {
        dispose: () => {
            observer.disconnect();
            wide.removeEventListener("change", mark);
        }
    };
}
