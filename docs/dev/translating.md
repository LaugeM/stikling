# Translating Stikling

All the text people see in the app lives in `.resx` files, one set per part of the app. English is the source. A translation sits next to it with the language in the name: `Settings.resx` is English and `Settings.da.resx` is Danish.

All the text people see has been moved into these files. The older lines on the What's new page are the one exception, and stay in English. A language is only offered to everyone once most of the text is translated, see "When a language goes live".

## For translators

### Where the files are

- `src/Stikling.Web/Resources` has the text for the pages and components.
- `src/Stikling.Core/Resources` has the text that comes from the services in Core. It is added as those services are moved over.

Each area has its own file: `Common` (words used on many screens), `Labels` (names of statuses, kinds and dates), `Layout` (the menu and header) and `Settings`. `History` has the lines the app writes into a plant's history, like "Moved from {0} to {1}", and `Examples` has the names and notes of the example plant. `FrontPage` has the front page and the text around the app on the live site, and `WhatsNew` the lines on the What's new page. Translate the ones you can. A language doesn't have to have every file to work, text with no translation shows in English.

### Keys, placeholders and comments

Each piece of text is a key with a value. The key says what the text is, like `EverydayNames` or `ThemeDark`. Never change a key, only the value.

- **Placeholders** like `{0}` and `{1}` are filled in by the app with a name, a number or a date. Keep them in your translation, in whatever order the sentence needs. A test fails if one is missing or new.
- **Counts** come in pairs: `Plant_One` is used for exactly one and `Plant_Other` for any other number, including none. `{0}` is the number. Translate both, even if your language uses the same word. The `_One` text may leave out `{0}` when your language says it without the number, like "Hver dag" for "Every {0} day".
- **Comments** on a key say where the text shows and what the placeholders are. Read them before translating.
- **Date patterns** like `DateFormat` are not text. They are .NET date patterns: `d` is the day, `MMM` the short month name and `yyyy` the year. Change the order and the punctuation to how dates are written in your language, and leave the letters alone.
- A few pieces of text have HTML in them, like `<i>`. Keep the tags where they are.
- The name of the app, Stikling, and botanical names stay as they are.

A translation that is the same as the English counts as translated. Some words are the same in your language.

### Your name in the app

`Settings` has a text called `Translators`. Put your name there, or the names of everyone who translated your language, separated by commas. The app then shows "Translated by" with the names under the choice of language. Left as it is in English, no names show.

### When a language goes live

A language is offered in Settings to everyone once at least 90 percent of the English text is translated, counted over all the files. Before that it only shows in development builds. `tests/Stikling.Core.Tests/TranslationFileTests.cs` checks this, so the language has to be listed as ready in `src/Stikling.Core/Settings/AppLanguages.cs` at the same moment it reaches 90 percent.

### Adding a language

New languages are added on Weblate. Start a translation there and it opens a pull request with the new files. Then add a line for the language to `AppLanguages.All` (code, its name in its own language, and `Ready: false`). Set `Ready: true` when it has enough translated.

### Danish

Write in plain everyday Danish, with "du". Keep the text about as short as the English, with a capital only at the start of a sentence.

Read the English for what it means, then write the sentence the way a Dane would say it to a friend who keeps plants. Never translate word for word. If the Danish sounds like it came from English, start the sentence over.

- **Friendly and calm.** The app should feel welcoming to someone who just found it. Small words like "bare", "roligt" and "lige" are fine where a Dane would use them, but not in every sentence. No sales talk and no exclamation marks.
- **Active, with "du".** "Du kan tilføje" rather than "Der kan tilføjes". Use the passive only where nobody does it, like "Alt gemmes på denne enhed".
- **Verbs Danish uses.** English verbs often don't carry over. A page "starter med" its photos, it doesn't "åbne på" them. A care entry "er gødet med" a feed, it doesn't "have en gødning på sig".
- **Comma.** Write without a comma before a subordinate clause ("uden startkomma"): "Det der skal gøres, dukker op her", "Du kan se at den har slået rødder". Keep the comma between two main clauses and after a clause that comes first.
- **Names of screens and buttons** in a sentence are written as they are on the button, in quotes when the sentence would read wrong without them: Hvad er "Værd at se på"?
- **Counts** agree with the number. Use the `_One` and `_Other` texts, and never put a plural noun after a placeholder that can be 1, or the other way round.
- **Den and det.** En plante, stikling, potte: den. Et billede, regneark, eksempel: det. Check which word a "den" or "det" points back to.
- **Buttons** are short commands ("Gem", "Tilføj plante"). Headings have no full stop.

| English | Danish |
| --- | --- |
| plant | plante |
| cutting | stikling |
| propagation | stikling, also for seeds, corms and offsets. The Propagations page is Stiklinger. Use no noun where the line reads fine without one ("3 i gang"). Never "formering" as a countable noun |
| propagation of the Other type | ny plante ("Ny plante af {0}") |
| Today | I dag |
| water plants | vand planter |
| care log | plejelog |
| repot | ompot |
| pot up | potte op |
| rooted | har slået rødder |
| room | rum |
| spot | plads |
| collection | samling |
| backup | sikkerhedskopi |
| restore | gendan |
| settings | indstillinger |
| pest | skadedyr |
| quarantine | karantæne |
| wishlist | ønskeliste |
| swap | bytte |
| fertiliser, feed | gødning (verb: gøde) |
| feed mix (a feed you make from products) | gødningsblanding |
| soil mix | jordblanding |
| sign in | log ind |
| sync | synkronisere |
| theme | tema |
| light, dark | lyst, mørkt |
| everyday names | populærnavne |
| outer pot | yderpotte |
| nursery pot | inderpotte |
| tag | tag (plural tags) |
| label (printed, the Labels page) | etiket (plural etiketter) |
| plant tag (the label from the nursery) | plantemærke (plural plantemærker) |
| node | knude (plural knuder). The cutting guide says once that it is also called a nodie |
| snake plant | svigermors tunge |
| mother plant | moderplante |
| example plant | eksempelplante |
| round (the daily round) | runde |
| Do it later | Gør det senere |
| put off | udskudt |
| away, quiet time | ude, pause |
| plant sitter | plantesitter |
| kind of care | plejetype |
| care interval | plejeinterval |
| moisture meter, reading | fugtmåler, måling |
| growing season | vækstsæson |
| rests, dormant | hviler |
| grow light | vækstlys |
| pest case | sag |
| treatment, treatment plan | behandling, behandlingsplan |
| sticky trap | limfælde |
| problem | problem |
| flowering | blomstring |
| bud | knop |
| seller | sælger |
| product | produkt |
| wish | ønske |
| pass on (a cutting) | give videre |
| history (on a plant) | historik |
| note | note |
| photo | billede |
| identify (a plant from a photo) | genkende, genkendelse. Never "bestemme", which reads as "decide" outside botany |
| share | del |
| search | søg |
| import | importere |
| spreadsheet | regneark |
| account | konto |
| sign out | log ud |
| own fields | egne felter |
| genus | slægt |
| species | art |
| cultivar | kultivar |
| supplies (the page with pots, products, soil mixes and feeds) | udstyr |
| stock (what is taken off when something is used up) | lager |
| treatment recipe | behandlingsopskrift (short: opskrift). Not blanding, which is a soil mix |
| tour (the guided tour) | rundvisning |
| looked over (Going round, the history) | tjekket |
| frame (crop a photo) | beskær |
| cover photo | profilbillede |
| medium (what a cutting roots in) | vækstmedie |
| batch | batch (plural batches) |
| cross, crossbreeding | krydsning |
| resolve, resolved (a pest case or problem) | løse, løst |
| gone (a plant that left the collection) | væk |
| flag it | markér den (noun: markering) |

Keep "Stikling" as the name of the app.

`always-wrong.da.txt` in this folder lists Danish that is wrong in every sentence, like a misspelling or a noun with the wrong gender. `TranslationFileTests` checks `.da.resx` files against it and `tests/python/test_android_texts.py` checks Android's `values-da/*.xml` files against it too. Add a phrase there when you fix one. A word that is right in some sentences and wrong in others goes in the word list above instead.

## For developers

### Adding text

Text people see never goes in a Razor page or a C# file. Add it to the file for its area, in English and in Danish, and use it through the typed class:

```razor
@using Strings = Stikling.Web.Resources
<h2>@Strings.Settings.SectionPests</h2>
```

`_Imports.razor` already has the alias. In a C# file, add `using Strings = Stikling.Web.Resources;`.

- Name the key for what the text is, in PascalCase, not for the English words of a long sentence. Add a `<comment>` in the English file when a translator needs to know where it shows or what `{0}` is.
- Text with values uses placeholders and `F(Strings.X.Y, a, b)` from `Stikling.Core.Text.Format`, which formats in the current culture. Razor files have it through `_Imports.razor`. A C# file adds `using static Stikling.Core.Text.Format;`. Don't write a local copy. Never build a sentence out of pieces that are translated separately.
- For a count, use two keys, `Thing_One` and `Thing_Other`, and `Plural.Of(count, Strings.X.Thing_One, Strings.X.Thing_Other)`.
- Text made in `Stikling.Core`, like a care suggestion or a line of the plant-sitter sheet, goes in `src/Stikling.Core/Resources` the same way and is used through `using Strings = Stikling.Core.Resources;`. Counts use `Plural.Of` from `Stikling.Core.Text`. The Core tests run with English text, so a test can still check the English wording.
- Dates go through `Labels.Date` and the other date methods in `Labels`, which pick the patterns from `Labels.resx`. English keeps its own look ("19 Sep 2026"), any other language uses its culture's names.
- A date shown to people goes through `TextCulture.Date(date, pattern)` with a pattern from the resource files, so it follows the date style chosen in Settings (`TextCulture.Styled` turns the pattern into the chosen style). Dates that are stored or exchanged, like CSV, file names and the English text saved with a history line, keep their fixed format and never go through it. Times go through `TextCulture.TimeOf`.
- A length shown to people goes through `Lengths` (`Lengths.Cm(13)` gives "13 cm" or "5.12 in"), and a size typed in an input box through `LengthInput`, which gives back the stored cm or mm. Put the size with its unit in `{0}`, and write a unit in a label as `{0}` filled from `Lengths.UnitName` or `Lengths.SmallUnitName`. Nothing saved on a record may depend on the setting, so a pot's name for a history line is `Pot.StoredName`.
- When a sentence has a link or an element inside it, put `{0}` where the element goes and fill it in on the page. Only text from the resource files may be shown as markup, never anything a person typed.
- The app language is picked once, in `Program.cs`, before the app starts, so changing it restarts the app. A language that was chosen is saved in `UserSettings.Language` and `wwwroot/js/language.js` keeps a copy on the device for that first start.

### Checking the translations

The tests check placeholders, plural pairs, that every key exists in English and the always-wrong list. They can't tell whether a sentence reads well, so every text a branch adds or changes gets a read-through:

- **Danish pass**, for a branch that changed English or Danish text. It rewrites the Danish that sounds translated, by the rules in "Danish" above, and lists each line it changed with the English, the old Danish and the new, for the owner to read over.
- **Check mode**, for a pull request from Weblate in a language the owner can't read. It changes nothing, and gives an English back-translation of every changed line, flagging meaning that drifted, text in the wrong language, spam and translated names.

### Lines in a plant's history

The lines the app writes into a plant's or propagation's history ("Moved from Living room to Bedroom", "Status: Died (was Active)") are not saved as text in the language of the device. They are saved as `HistoryLine`s on the `TimelineEntry`: the key of a template and the values that go in it. Each device shows them in its own language through `HistoryText.Show`. The same lines are also written in English into `TimelineEntry.Text`, since other code reads that text, older versions show it and it is what a device shows for a key it doesn't know. Entries from before this have only the text, and `HistoryText.Parse` reads their English back into lines when they are shown.

- A new line needs a key in `History.resx` and `History.da.resx` and in the catalog in `Timeline/HistoryCatalog.cs`, which says what each value is (a name a person typed, a number, a day, an enum or a list of enums). Build it with `HistoryText.Line` and save it with `HistoryText.Set`, so `Lines` and `Text` always agree. A test checks that every key has its wording in both files.
- Never rename a key, since entries on other devices and on the server keep it. Never change the English wording of a template without keeping the old wording readable: add the old wording as a template of its own (an alias) so `Parse` still reads old entries.
- When two templates could read the same English text, the more specific one goes first in the catalog.
- Names people typed (rooms, pots, tags, plants, notes) are saved as they are and never translated. Words the app wrote itself (a kind of care, a medium, a reason) are enums, so they follow the language.

### Adding an area file

1. Add `Name.resx` and `Name.da.resx` to the `Resources` folder of the project. The typed class `Name` is made from the English file when the project is built.
2. Keep the keys in the same order in both files.
3. Use the text through `Strings.Name.Key`.

Parallel pull requests should use their own area file so they don't edit the same one.

### What's new and the front page

A new line on the What's new page is a key in `WhatsNew.resx` and `WhatsNew.da.resx`, named for the month and what changed (like `Oct2026Danish`), and is listed in `Pages/WhatsNew.razor` with `Translated(...)`. The lines from before Danish stay as English strings in that list. They are shown with `lang="en"`, with a line above them saying so when the app isn't in English.

The text of the front page is in `FrontPage.resx`, and the page is `StaticPages/FrontPage.razor`. The same file has the titles and descriptions of the pages the deploy serves as plain HTML (Help, Privacy, the deletion page) and the text around the app in `index.html`. The deploy renders them once for each ready language, so a language that is ready also gets its own copy of each of these pages under `/<code>/` (see `tools/static-pages/render.cs` and `.github/scripts/prepare-pages.py`).

## Setting up Weblate

This is done once, by the owner of the repository.

1. Create the project Stikling on Hosted Weblate (hosted.weblate.org). A new project starts as a trial, and the free Libre plan is asked for from there. Approvals have been slow, and a project whose trial ran out while the request was waiting has been told it would be removed. So set up everything below during the trial, ask for the Libre plan on the first day it can be asked for, and keep the thread. Weblate wants the source public and a licence approved by the OSI or the FSF, which the AGPL in `LICENSE` is.
2. Connect the GitHub repository. Weblate needs access to push branches and to open pull requests.
3. Use component discovery, so every English file becomes its own component. The file mask is written the way Weblate's discovery documents it, with the groups `component` and `language`, and has to match `src/<project>/Resources/<Area>.<language>.resx`, for example `src/Stikling.Web/Resources/Settings.da.resx`. The English file is `<Area>.resx` in the same folder. Run it once for each project that has a `Resources` folder, `Stikling.Web` and `Stikling.Core`, with a component name prefix for each (like `web-` and `core-`), since both have areas with the same name.
4. For each component, set English as the source language and the file format to ".NET resource file". Give `Common`, `Layout`, `Settings` and `Labels` a higher priority, so translators start where it shows most, and leave `FrontPage` and `WhatsNew` last.
5. Set it to push its changes as pull requests, not straight to `main`.
6. Turn on the checks that matter as enforced checks, so a mistake shows as Needs editing before it reaches a pull request: placeholders (Weblate's C# format check, since `c-format` is not the right one for `{0}`), and kept HTML tags. Add a `max-length` flag on button and menu texts, since German and Finnish run about 30 percent longer than English.
7. Let new translators only suggest, and leave machine translation and automatic suggestions off, so pasted machine text isn't committed unread. Turn on reviews and set the quality filter to approved only, with the owner or a trusted translator approving.
8. Fill in the glossary from the Danish word list above, with each English term and a line on what it means for plants (cutting, propagation, node, corm, offset, mother plant, pot up). Let the translator of each language choose which hobby words stay English, and write the choice in the glossary. Put the rules from this file in the project's translation instructions.
9. Check that a new translation of one component opens a pull request, and that the tests pass on it.

The .resx format has no plurals on Weblate, so `Plant_One` and `Plant_Other` show as two separate texts. Every pair needs a `<comment>` saying which is which ("Used for exactly 1" and "Used for any other number, including 0"), or a translator may not know they belong together.

Merge Weblate's pull requests with a merge commit, never squashed, or Weblate's later updates can fail. Before a release, lock the components on Weblate for a week as a string freeze, so nothing changes under it, and say so on the project page. When the English meaning of a text changes, give it a new key, so the old translations aren't kept under a meaning they no longer have.

Each pull request from Weblate is then read with the `translator` agent in check mode before it is merged, see "Checking the translations".
