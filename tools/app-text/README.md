# Guides, Help and What's new in the Android app

The app shows the same guides, Help answers and What's new lines as the web app, without a connection. The text is written once, in `src/Stikling.Web/Resources` (`Guides`, `Help` and `WhatsNew`, each in English and Danish). This folder holds what differs in the app, and the files the app reads.

- `decisions/` is written by hand. It says for each Help answer and each What's new line if the app shows it, and for each guide text that is about Stikling itself.
- `generated/` is made from the web's text and the decisions. Never edit it by hand. The app's build copies it into the app.

The tests in `tests/Stikling.Core.Tests/AppText` make the files and check them. They fail in CI when the files don't match the web's text, or when a decision is missing or out of date.

## When you change a guide, a Help answer or What's new

Run this from the repository root, and commit the files it changes:

```
dotnet test tests/Stikling.Core.Tests --filter FullyQualifiedName~AppText --environment UPDATE_APP_TEXT=1
```

If it fails, it lists what to decide, with the fingerprint to write. That happens for a new answer or line, and when a text the app words in its own way has changed on the web.

## Decisions

A decision is one of these.

- `"same"`: the app shows the web's text, also after it changes. Use it when the answer is true in the app too.
- `{ "web": "…", "leave": "The app doesn't have this yet." }`: the app doesn't show it, and why.
- `{ "web": "…", "en": "…", "da": "…" }`: the app has its own text.
- `{ "web": "…", "en": [["old words", "new words"]], "da": [["…", "…"]] }`: the web's text with a few words changed. Each of the old words has to be there exactly once.

`web` is the fingerprint of the web's text when the decision was made. When the web's text changes, the test asks you to look at the decision again.

A Help answer with its own text is a list of paragraphs in `answer`. Each is the web's paragraph (`"A2"` or its full resource key, such as `"StagesRootTiming"`), the web's paragraph with words changed (`{ "from": "A1", "en": […], "da": […] }`), or the app's own (`{ "en": "…", "da": "…" }`). It can have its own `question` too. Put `<em>` around what is written on a button or a page. `tests/python/test_app_text.py` checks that the app has that text.

When a decision leaves out something the app gets later, change it in the same pull request as the feature.

`only in the app` in `whats-new.json` has the lines for changes that are only in the app, by month. They come first in their month.

`pages the app doesn't have` lists the web pages an answer or a line links to that the app has no page for. Every other link has to be in `AppLinks.kt`.
