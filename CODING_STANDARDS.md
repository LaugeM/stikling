# Coding standards

What a change to Stikling is reviewed against, beyond what the compiler and the tests catch. The build treats every warning as an error, and `GuardrailTests` checks a few rules mechanically (listed at the end). The rest takes judgment, so it is written down here.

[CONTRIBUTING.md](CONTRIBUTING.md) says how to build and test, [DESIGN.md](DESIGN.md) how the app looks, and [PRODUCT.md](PRODUCT.md) who it is for. The docs in [docs/dev](docs/dev) go deeper on each area.

## People's data survives every change

People keep their real plants in the app, so their data has to outlive any version of it.

- Data already stored keeps working after a change: records on the device, older backup files, and records already synced to the server. A change to how something is stored (renaming an enum value, changing what a field means, reshaping a model) migrates the old data with a new block in `db.js`, a converter or a server migration, so nobody enters anything again.
- New data is designed so it won't need deleting later. Add fields and records rather than giving old ones a new meaning.
- Nothing deletes or overwrites someone's data unless they asked for it in the app. When a destructive change is the better one, it is offered next to the safe one with what it would lose, and the safe one is the default.
- Enums are stored as text. A new value in an existing enum stops older versions of the app reading every record that uses it, so a new meaning gets a field of its own, or the enum is read with `TolerantNullableEnumConverter`.
- A stored record can have a null for a list or a text that this version never has as null, or in a list. Everything that reads records into their types does it with options from `StoredJson.WithoutNulls`, which puts in the field's default, so pages don't check for it. That default is saved with the next edit, so it has to be an empty list or text. Anything else, like a date, is nullable in its model, and the rules leave the record out. A null in a number, date, choice or yes/no that can't be empty still makes the record unreadable. `NullFieldTests` tries every kind.
- A pull request that changes how data is stored says so, and says how old data is handled and whether reverting it is safe.

## Sync and backup round trips

Every record can arrive from another device, a backup or the server, in any order.

- Ids are made on the device, deletes are soft (`DeletedAt`), and all writes go through the repositories so `UpdatedAt` is always set.
- Data belongs to a collection, not to a person. Settings a person expects on every device belong in `UserSettings`.
- Records point at each other by id, never by name or position.
- When two devices can change the same thing, add a record (a log entry) rather than change a total or a list inside another record, since the newest version of a record wins.
- Expect what a merge produces: two pots with the same name, a record whose parent was deleted elsewhere, records arriving out of order. A uniqueness check on save isn't enough.
- Anything the app creates on its own, like defaults or starter data, has a fixed id, or every device makes its own copy.
- The server strips a deleted record to its id and dates, so the app never needs other fields of a deleted record. The exceptions are the name of an own kind of care or measurement, which its entries go by, and a merged place or seller, which is kept whole.
- Restoring a backup merges: a newer version wins, deletions in the backup carry over, and a record deleted here comes back if the backup still has it. A new kind of record follows every step in [docs/dev/new-record.md](docs/dev/new-record.md), or it is quietly left out of backups or sync.

## The API

- The caller's identity comes from the token (`CurrentPerson`), never from the body or the URL. Everything under `/collections/{collectionId}` has one of the `CollectionPolicies`, checked on every request.
- Every transaction goes through `StiklingDbContext.RetryingAsync`, since a transient error runs the whole of it again. Blob storage is only asked after the commit.
- Two requests can race. A check followed by a write is a unique index or a transaction, not two queries.
- Outside services are called with a timeout and no request logging when a key is in the address. Their failures answer 502 or 503, never a 500.
- Nothing personal is logged. Limits on anonymous endpoints are per address, and a new endpoint picks its bucket.
- [docs/dev/api.md](docs/dev/api.md) has the details for each area.

## Blazor components

- Pages load their data in `OnInitializedAsync` or `OnParametersSetAsync` and handle a parameter that changes while the page is open. Work that outlives the component is cancelled in `Dispose`.
- Components inherit `RecordComponent`, set in `_Imports.razor`. It hands an `UnreadableRecordException` to the `RecordBoundary` around the page, and every other exception goes on as usual. A component with another base class has to do that itself. An action that stops after a write reports that some changes were saved. Use `ReloadAfterSaveAsync` for the final refresh when all writes have finished. Close a saved sheet before refreshing and keep its callback outside the catch for save errors. A failed refresh must never invite a second save.
- No `async void`. Event handlers return `Task`, so exceptions reach the error boundary.
- Code that only works in a browser stays behind a service like `DeviceFiles` or `PhotoService`, never in a page, and the time comes from `TimeProvider` so Core can be tested on a fixed day.
- Lists and detail pages have `<ReloadOnSync Reload="..." />`. Edit pages don't, so nothing changes under someone filling in a form.
- A form that edits a stored record makes a `RecordEdit<T>` when it opens and saves through it. It reads the record again, keeps what changed elsewhere in fields the form didn't touch, and stops to ask when the same field changed in both places or the record was deleted. The page shows the question with `NewerVersion`. Fields that only make sense together are listed in `RecordGroups`, what the form changes by itself is given to `RecordEdit` as `tidy`, and a new seller or place typed in the form is stored in the write, never before the question. A form that saves the copy it loaded overwrites what another device wrote meanwhile. A sheet on a detail page does the same with a `SheetEdit<T>` made from the record the page shows. A button with nothing typed, like a tick or a star, has no question to ask: it uses `ChangeAsync` from `RecordChanges`, which reads the record again, changes only its own fields and does nothing when the record is gone. When that means the button did nothing, the page says so. A day picked in a sheet goes through a `PickedDay`, so one set elsewhere meanwhile isn't replaced without a word. The record is saved before its line on the history, inside `PartlySavedException.AfterSaveAsync`, so a second try doesn't write a second line.
- Long lists are virtualized or paged, and work that runs on every render (sorting, grouping, filtering) is done once when the data changes.
- Photos and files stay in JavaScript. The image data only crosses into C# when a backup is written or restored.

## Android

The same data, sync, progressive disclosure and accessibility rules apply to the native app under `android/`, with a few points of its own.

- Keep `:core` free of Android and JVM APIs, so its rules keep building for both JVM and JavaScript.
- Read raw JSON fields through `webField`, which reads them the way the web does with the last spelling winning, rather than through `record.data["..."]`, which sees one spelling only, or `.equals(..., ignoreCase = true)`, which folds case the Kotlin way and not the web's. Read whether a record is deleted through an `isDeleted` helper built on `webField`; the convention is `RawRecord.isDeleted()`, but there is no single shared extension yet, so use the one in scope. Normalize record ids with `guid(...)` from `:core`.
- Write rules edit the raw JSON through `RawRecord.editToSave` rather than rewriting a typed model, so unknown fields from newer versions survive and `updatedAt` and `deletedAt` stay consistent across spellings.
- A form that saves an existing record keeps the record as it was when the form opened and saves through `core/edits`. What changed elsewhere in fields the form didn't touch is kept, and saving stops to ask with `NewerVersion` when the same field changed in both places or the record was deleted. The check and the write run under the same lock, and a save that asks writes nothing. Fields that only make sense together are given to `EditShape` as a group.
- Every change to `RawRecords.sq` after version 1 comes with a numbered `.sqm` migration next to it and a regenerated `<version>.db` schema file.
- Key Compose screen state by collection space (`RecordSpace`), so switching collections or signing out cannot leave an earlier collection on screen. Pass an explicit `key = ...` that includes the space id to every Activity-scoped `viewModel(...)`, and include the space id in the `rememberSaveable(...)` keys, because `key(space)` around a screen does not reset an unkeyed `ViewModel`, which lives on in the Activity's store.
- Writes take the active records from `sync.state` and verify the caller's role, sign-in and collection inside `withPullLock`. Multi-record writes go through `RecordStore.saveWrites`, which saves them in one SQLite transaction, rather than looping `store.edit(...)`. Release `withPullLock`, and only then call `sync.localWrite` or `saved()`. Rethrow `CancellationException` before catching `Exception`, and clear `busy` in `finally`.
- English and Danish texts live in `android/app/src/main/res/values/` and `values-da/`, never inline, and use only open-source dependencies from Google Maven or Maven Central so F-Droid can build the app.

## Progressive disclosure

- The common path is short. A plant with only a name is a complete plant.
- Extra fields and settings stay folded away until someone asks for them, and an empty screen says what to do next.
- A field gets a line of help only when it says something the form doesn't show: what the app does with the answer, where it turns up, a warning, how to measure, or what a plant term means. It never repeats the label, the choices or another line on the page, and never says that a field is optional.
- A longer explanation that is read once, like what the numbers on a moisture meter mean, goes behind the small i of `InfoButton` next to the label.
- Words are for someone who doesn't know the plant terms. "Propagation" alone isn't enough without an explanation.
- A feature that changes what people see updates the Help page and the empty states it affects, and adds a line to What's new.

## Accessibility

- Every input has a label, focus is visible, tap targets are at least 44px, and both themes have enough contrast.
- Go round, Water plants and Today work with a screen reader: one sentence per card, focus moving on after an action, and messages announced and staying long enough to reach.
- Nothing needs a drag, a long press or a double tap. Motion is reduced when the system asks.
- Sheets and full-screen views are `<dialog>` elements, and a link that opens a new tab says so.

## Text and languages

- Every text people see is in `Resources/*.resx`, English in `Name.resx` and Danish in `Name.da.resx`, used as `Strings.Name.Key`. Never inline in a page or a C# file. The Danish is added with the English.
- Dates, counts and lengths go through their helpers. A stored value never depends on the language or the units chosen.
- [docs/dev/translating.md](docs/dev/translating.md) has the rules and the Danish word list.

## Checked by the tests

`tests/Stikling.Core.Tests/GuardrailTests.cs` fails the build when:

- an address the app's scripts fetch isn't allowed by the Content Security Policy in `.github/scripts/prepare-pages.py`
- a `var(--pa-*)` in a stylesheet has no definition
- code outside `Plant.cs` compares a plant's status with `Active` instead of using `InCollection` or `IsGone`
- anything in `src` is `async void`
- an `else` in a `.razor` file comes after a tag instead of the block of its `if`
- Core reads `DateTime.Now`, `DateTime.UtcNow`, `DateTimeOffset.Now` or `DateTimeOffset.UtcNow`
- a Danish `.resx` file has its keys in another order than the English one
- a link with `target="_blank"` doesn't say it opens a new tab, or something uses `role="dialog"`

`python -m unittest` checks the Android app and scripts mechanically:

- `tests/python/test_android_texts.py`: English and Danish string and plural keys match, no duplicate names, placeholders and plural quantities match, no empty texts, no forbidden signs, apostrophes are escaped, and no Danish text holds a phrase from `docs/dev/always-wrong.da.txt`
- `tests/python/test_android_package.py`: only allowed permissions, no Google Play Services, Firebase or ML Kit dependencies, only allowed Maven repositories, safe manifest flags, exported intent-filter components, and matching App Link settings across the manifest, `build.gradle.kts`, `AccountConfig.kt`, `assetlinks.json`, `androidcallback.js` and `AndroidCallback.razor`
- `tests/python/test_golden_vectors.py`: the golden vectors shared with Android are intact
- `tests/python/test_android_guardrails.py`: no `assumeTrue(` or `Assume.` in the tests that read the golden vectors, no `org.gradle.parallel` or `maxParallelForks` in `android/gradle.properties`, every `viewModel(` call keyed with `key =`, no new `Thread.sleep(` in the app's tests, and no case-sensitive `data["..."]` read of the stamp fields outside `storage/`
