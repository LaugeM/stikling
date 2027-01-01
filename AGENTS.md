# Notes for working on Stikling

Blazor WebAssembly PWA. Everything is stored on the device in IndexedDB. When someone signs in, the app syncs with the API, which runs on Azure. The app is at https://stikling.app.

[CODING_STANDARDS.md](CODING_STANDARDS.md) has the rules a change is reviewed against: data that survives every change, sync and backup round trips, the API, Blazor components, accessibility and text. [DESIGN.md](DESIGN.md) has how the app looks, [PRODUCT.md](PRODUCT.md) who it is for, and [CONTRIBUTING.md](CONTRIBUTING.md) how to build and test.

## Where code goes

- `android/`: the native Android app. `:app` holds the Compose screens and `:core` holds Kotlin rules with no Android dependencies. See [android/README.md](android/README.md).
- `src/Stikling.Core`: models, rules, and the services pages call (`PlantService`, `CareService` and so on). No browser or UI code. Anything worth testing belongs here.
- `src/Stikling.Web`: pages, components, and the IndexedDB side. Each Core repository interface (`IPlantRepository` and so on) has its implementation in `Services/IndexedDbRepositories.cs`, which goes through the JavaScript modules in `wwwroot/js`.
- `src/Stikling.Api`: the ASP.NET Core API for accounts and sync, with EF Core on SQL Server.
- `tests/Stikling.Core.Tests`: xUnit. The services are tested against the in-memory repositories in `Fakes.cs`. `GuardrailTests` checks the rules listed at the end of CODING_STANDARDS.md.
- [tests/golden-vectors](tests/golden-vectors/README.md): the Android tests read these examples of Core's rules. Regenerate them when a covered rule changes.
- `tests/Stikling.Web.Tests`: bUnit tests of components.
- `tests/Stikling.Api.Tests`: the API's endpoints, against a real SQL Server and Azurite that Testcontainers starts in Docker.
- `tests/js` and `tests/python`: the JavaScript modules (`node --test "tests/js/*.test.mjs"`) and the scripts in `.github/scripts`, `tools/git` and `tools/phone` (`python -m unittest`).
- `tools/plant-names`: builds `wwwroot/data/plant-names.json`, the names the genus, species and cultivar fields suggest. Its README says how to add names. Never edit the JSON by hand.
- [tools/app-text](tools/app-text/README.md): makes the Android app's Guides, Help and What's new from the web's text. A change to that text fails `AppTextTests` until it is brought over.
- `infra`: the hosted API's Azure resources, in Bicep, deployed by hand. `docs/ops/hosting.md` has the details.

`Directory.Build.props` sets the target framework, nullable and implicit usings for every project and treats warnings as errors. `global.json` pins the SDK.

Photos are resized, stored, read, and sent to and fetched from the API entirely in JavaScript. The image data only crosses into C# when a backup is written or restored.

## Docs for some tasks

- **New kind of record** (a new IndexedDB store): follow every step in `docs/dev/new-record.md`. A missed step quietly leaves the records out of backups or sync.
- **API or sync code** (`src/Stikling.Api`, `Core/Sync`, `SyncRunner`, how `db.js` saves records, or settings that differ between local and hosted): read `docs/dev/api.md` first.
- **The MCP connector** (`src/Stikling.Api/Mcp`, `Core/Mcp`): read `docs/dev/mcp.md`.
- **Sign-in, or testing while signed in**: read `docs/dev/sign-in.md`.
- **The plant cabinet planner** (`/cabinet`, `wwwroot/js/cabinet`, `cabinets.json`): read `docs/dev/cabinet.md`. Its rules are in JavaScript and not in Core, and it also runs on a plain page without .NET.
- **Guides** (`/guides`, `GuideBook`, `Guides.resx`): read `docs/dev/guides.md`. A change to a guide is a change there too.
- **Pages on other sites** (`OutsidePages`, `OutsideLinks`): read `docs/dev/outside-links.md`.
- **Help page or front page** (`Help.razor`, `FrontPage.razor`): read `docs/dev/help-page.md`. They are also rendered without a browser.
- **Testing with a real collection**: read `docs/dev/test-collection.md` first.
- **Checking a result in the app** (after a deploy, a sync or an MCP write): read `docs/dev/phone.md`. When `adb devices` lists a phone, check on it yourself.
- **A new outside service the browser talks to**: add it to the Content Security Policy in `.github/scripts/prepare-pages.py`, or it works locally and is blocked on stikling.app. `GuardrailTests` checks the addresses in `wwwroot/js`.
- **Merging main into a branch, or a pull request with conflicts**: read `docs/dev/merging.md`.
- **Text people see**: read `docs/dev/translating.md`.
- **Showing a web change before it is merged**: every web pull request gets a preview link, see `docs/dev/previews.md`. Write what to try under `## What to try` in the description before you open it, since that is what the mail about the preview says. Give the link when you hand the pull request over.
- **Build passes locally but fails in CI**: run `git status --ignored` first. The .NET gitignore template ignores `Backup*/`, and the exception for `src/Stikling.Core/Backup` is at the end of `.gitignore`.

## In every change

- **Web and shared text:** text people see goes in `Resources/*.resx`, English and Danish together, never inline. When a web change adds or changes a feature, update the Help page answers and the empty states it affects, and add a line at the top of the current month in `Pages/WhatsNew.razor` (a key in `WhatsNew.resx` and `WhatsNew.da.resx`).
- **Android text:** text people see goes in `android/app/src/main/res/values/` and `values-da/`, English and Danish together, never inline.
- `docs/FEATURES.md` is the record of what is built: ✅ shipped, ◐ partly built, ☐ not started. Check it before proposing a feature, and update the row when one ships.

## Before opening a pull request

- Commit with the name and address git is already set up with. If there are none, as in a new cloud environment, stop and ask. Never make up an identity: the address can belong to a stranger, who then gets the credit on GitHub. The label `other-authors` turns off the check of this in CI, and only a person adds it.
- **Web, API or shared changes:** build with `dotnet build Stikling.slnx` (no warnings), and run `dotnet test Stikling.slnx` (Docker running), `node --test "tests/js/*.test.mjs"` and `python -m unittest`. Check any web UI change in a browser at phone width, on a wider screen and in dark mode. Clear the test data afterwards with `indexedDB.deleteDatabase("stikling")` from the page, then reload.
- **Android changes:** run the full Gradle check from `android/` (`./gradlew :core:jvmTest :storage:test :storage-contract:jvmTest :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`, or `.\gradlew.bat` in PowerShell, see [android/README.md](android/README.md)) and `python -m unittest` from the repository root. When `:core` or `:storage-contract` changed, also check the JavaScript target if Node 24 is available. When the UI changed, check it on a phone or emulator as described in `docs/dev/phone.md`.
- **Both stacks or golden vectors:** run both sets of checks, and regenerate [tests/golden-vectors](tests/golden-vectors/README.md) when a covered rule changes.
- In the pull request, say how the change was checked and whether reverting it would undo it. Raising `DB_VERSION`, migrating stored data, a server migration, or anything that deletes can't be undone by a revert, since devices or the server keep what the new version wrote. Say that near the top.
