# The Help page and the front page

The Help page answers what people ask, in the topics of `Stikling.Core/Help/HelpBook.cs`. A feature that is added or changed should have its answer added or changed in the same pull request.

## Where things are

- **`Stikling.Core/Help/HelpBook.cs`**: the 13 topics, the four bands they are listed in, the headings of each topic, and every question with its answer. It holds the structure and the keys, not the text.
- **`Stikling.Core/Search/HelpSearch.cs`**: finds answers by the words of a search, and says which answers hold the search in their own words and which only mention it.
- **`Stikling.Web/Services/HelpTexts.cs`**: reads HelpBook against the resource files, in the language of the app and for whether the app has accounts. It also flattens the text for HelpSearch, which is why the Help page and the Search page find an answer by the same words.
- **`Stikling.Web/Pages/Help.razor`** and the parts in `Stikling.Web/Components/Help/`: the page itself, the search box, the list of topics, one folding question, one answer and the search results. `HelpContext` holds what they share.
- **The text** is in `Resources/Help.resx` and `Help.da.resx`. The two questions about the shared calendar are in `Calendar.resx` and `Calendar.da.resx`.

## The three states

The address decides which of the three is shown: the hub, one topic, or a search.

- **The hub** at `/help`: the title, a line under it and the search box. Then Start here, the six answers marked Essential in HelpBook, which fold open in place. Then the 13 topics in four bands (Getting started and your data; Day to day; Propagations, pests and supplies; Names, buying and sharing) as Settings rows, each with a stroked icon, the topic's title and its line. Then a few guides with All guides, and Write to me.
- **One topic** at `/help/{topic}`: a back link to the topics, the topic's title as the page title, its line, the search box, then each heading of the topic as a small upper-case label over its questions. The questions of a heading close up into one bordered block and fold open. Under an answer are the buttons that open the page it is about, from `HelpEntry.Opens` and left out when the reader's role can't use that page, the guides it points at, Related questions and Write to me. Opening a question puts its id after the # of the address without scrolling (`PageScripts.ReplaceFragmentAsync`).
- **A search**: the box writes `?q=` into the address about 300 ms after typing pauses, as a replace, so Back leaves Help rather than stepping through the letters, and the count under the box is read out after about 500 ms. The results are one list, best first: the topics the search names, as rows; the answers whose own words match, each with its question, a piece of the answer with the matches marked and a quiet line with its topic and heading, the first 12 of them and then Show more answers; a folded "Also mentioned in N other answers" for the answers that only hold the start of a word; and the guides that match. With nothing found, a sentence takes their place, with Clear search, Browse the topics and Write to me.

## Where it is reached from

More, the side menu, Search, the front page, and the first-run empty states. The phone header keeps only the magnifier for Search, so Help doesn't compete with the app itself. A guide opened from an answer carries `?from=help`, so its back link names Help.

## Layout

- Below 64rem everything is one column, and a question folds open where it stands.
- From 64rem a topic or a search has the 13 topics as a list 15rem wide down the left, which stays in place, with the questions at 44rem beside it, 61.5rem in all, like Settings. The hub uses the whole width, with the bands of topics two across.
- From 96rem the hub has four bands across, with Start here beside the guides above them. A topic or a search reads like Plants with a plant open: the topics, a column of questions 24rem wide that stays in place and scrolls on its own, and a reading pane filling the rest with the selected answer at 46rem. The selected question is marked with Leaf Tint and a Potting Green line on its left, and the questions don't fold open in that column. The first question of a topic, or the best search result, is selected to start with.

## Addresses and old links

`HelpBook.Resolve` maps an old address to the page it belongs on: `help#rooms` opens `/help/rooms`, and `help#flowering` opens `/help/{its topic}#flowering`. The `?from=` in the address is kept, so Back still goes where Help was opened from. It does this on the first load and on every later navigation, so a link into a topic from anywhere in the app still lands on the question. An unknown topic shows the hub.

## The plain HTML copy

The deploy renders the page to plain HTML for search engines and into `llms-full.txt` for AI tools (`tools/static-pages/render.cs`). It passes `Complete = true`, which shows every topic as a section with an h2 and its line, each heading as an h3, and all 244 questions once as details elements, with chips at the top that jump to each topic. Start here, the search box, the page buttons and Write to me are left out, along with anything else that needs the app. `.github/scripts/prepare-pages.py` turns that HTML into `llms-full.txt`, where an h2 becomes `###` and an h3 becomes `####`.

The page has to render without a browser, so anything that calls JavaScript goes in `OnAfterRenderAsync`, and `Complete` is how the page knows to leave out what only works in the app. The copy calls no JavaScript at all, and a call arriving there stops the render instead of passing quietly.

## Adding an answer

- A `HelpEntry` in HelpBook under one of its topic's headings. The id stays the same for good, since old links and other answers point at it.
- Its keys in `Help.resx` and `Help.da.resx`, English and Danish together, with a comment in the English file. `docs/dev/translating.md` has the words to use.
- What it may also have: `Essential` for the few answers to read first, `Guides` for the guides it points at, `Related` for the questions worth reading next (written both ways), `Opens` for a page from `AppPages` with a label key in `Help.resx`, and `LegacyIds` for an id it used to have.
- A new topic is a `HelpTopic` with its title and lead keys and the band it is listed in, and a new heading a `HelpGroup` in the topic it belongs to.
- `HelpBookTests` checks the ids, the keys and the links between them, that the two languages hold the same texts, and that a question the app links to exists here.

## The Android app

The Android app has the same answers, made from the text here. After a change to HelpBook or to the text, follow [tools/app-text](../../tools/app-text/README.md). `AppTextTests` fails until that is done.

## The front page

The front page answers a few of the same questions, so when an answer changes, check those too. It is `StaticPages/FrontPage.razor`, with its text in `Resources/FrontPage.resx` and `FrontPage.da.resx`, and the deploy puts it into `index.html` (the `wwwroot/index.html` in the repository has no front page of its own).
