# Golden vectors for Android

The Android tests read these examples to check that Kotlin gives the same answers as Stikling.Core. The JSON files are committed so an Android build can run the tests without .NET.

## Regenerate

When a covered rule changes, run this from the repository root.

```sh
dotnet test tests/Stikling.Core.Tests --filter FullyQualifiedName~GoldenVectors --environment UPDATE_GOLDEN_VECTORS=1
```

Review the changed cases and commit the JSON with the rule change. To add a case, edit the [xUnit tests](../Stikling.Core.Tests/GoldenVectors). Each test builds one file. Without `UPDATE_GOLDEN_VECTORS=1`, it compares the bytes with the committed copy. The usual `dotnet test Stikling.slnx` runs these checks in CI.

## Read a case

Each file has a `description` and an array of `cases`. Each case has a unique `name` within the file, the `input` to give the rule and the `expected` result from Core. Compare JSON values, preserving array order and treating a missing property and a JSON null as distinct. The files use UTF-8 without a BOM, two spaces per level and LF line endings.

Records use the device's camelCase fields. Many examples include only the fields needed for the rule. Use the model defaults for omitted fields, for example an active plant with its watering reminder enabled. Some validation and permission cases deliberately have missing or invalid fields.

GUIDs are lowercase with hyphens. Enum values use their string names. Calendar days use `yyyy-MM-dd`. Timestamps include an offset and seven fractional digits. Keep 100 ns precision, since restoring a record can advance its timestamp by a single tick. The clock uses UTC. Formatting uses the invariant culture, with the UI language selected separately for notices.

## Sync

In `replaces.json` and `problem.json` the record fields are **strings containing JSON**. Read the strings exactly as supplied. Parsing and reserializing them can lose duplicate keys, change escapes or alter the length. All other record inputs are JSON objects except where the case tests a different type.

| File | What to check |
| --- | --- |
| `sync-rules.json` | Read the constants with no input. The time limit is in seconds and the length limit counts UTF-16 code units. The two lists give the fields kept on deletion and the kinds that can merge. |
| `replaces.json` | Read both stamps and pass the original `incoming` and `current` strings to the equivalent of `SyncRules.Replaces`. True means the incoming version wins. Ties include nested objects, arrays, escapes and repeated keys. |
| `problem.json` | Check `data` at `now` with `SyncRules.Problem`. The result is the exact refusal text or null. The two long strings exercise the size limit and one character beyond it. |
| `as-stored.json` | Apply `SyncRules.AsStored` to `kind` and `data`. Compare the server's stored record, including any fields left on a merged place or seller. |
| `returning-deletion.json` | Start with `current` on a synced device with no pending edits. Pull `incoming` once. Compare the number of records applied (`received`) and the local record (`kept`). This covers the private `SyncService.IsOwnDeletionComingBack` check. |
| `main-collection.json` | Choose the main collection id from the current memberships and the stored main id as `CollectionRegistry.Merge` does. |
| `may-send.json` | Call `HelperSync.MaySend` for `personId` and each role in the result, with both management and ownership flags false. This checks the method in isolation. Sync sends personal settings separately. |
| `merge-targets.json` | Treat `records` as places and then as sellers. Look up `id` with each collection's `Find`. Compare the resolved ids or null, including chains and cycles. |
| `record-kinds.json` | Compare every kind in sync order, with its name, owner and whether it is content, and the backup list each kind is in, in file order. The Kotlin test fails when a kind is added in C# only. |

## Restore and care

| File | What to check |
| --- | --- |
| `backup-merge.json` | Merge the backup's `incoming` sellers into `existing` at `now` with `BackupMerge.Merge`. Compare records to save, counts and restored ids. The extra field tests preservation of unknown data. |
| `backup-zip.json` and `backup-web.zip` | `backup-web.zip` is a backup ZIP written through `BackupZip`, the code the web app writes its backups with. The case lists its entries in order, the exact data.json text, the bytes of each photo's two images and of the attached file (base64), and the photo that is deleted and has no images. Read and restore the ZIP and compare. The ZIP is checked fresh by its entries' names and contents, not its own bytes. |
| `watering-guess.json` | Call `WateringGuess.Of` with the supplied plant, care logs, watering form, light, hemisphere, day, season factor and away stretches. The timeline is empty. Compare the whole guess. |
| `growing-seasons.json` | Check `Seasons.DaysShortening`, `Seasons.InBrighterHalf` and `RestSeason.WindowStart` for the supplied day and hemisphere. Read dormancy periods from the plant and timeline with `DormantPeriods.Of`. |
| `plant-list.json` | Apply each query to the same collection in name order. Compare the ordered ids from `PlantFilter.Apply`, with room membership from `Places.IdsIn` and open problems from `Problem.IsOpen`. |
| `propagation-list.json` | Apply `PropagationFilter` to `batches` for each progress filter and the supplied search. Group active batches by stage. Compare days, counts after splitting off units, the cover and the order of photos and history entries. |
| `search.json` | Load the collection for `language` with `SearchService` and run each query in `queries`. Compare the places, plants, propagations and notes found, in order, with the reason, the snippet and its marked ranges. Only the groups the Android app has a page for are in the result. |
| `today.json` | Load the collection with `TodayService.LoadAsync` for one day. Compare the day, flags, total due and ordered subject ids from `TodaySections.For` before any display filtering. |
| `today-notice.json` | Load the collection for `days` starting on the day of `now`. Compare `TodayNotice.Days` in English (`en`) and Danish (`da`). Quiet days are absent. A soil check can appear, but the notice never asks anyone to water. |
| `round-cards.json` | Check when Today offers the welcome-back round, its cards, the round's order with and without plants needing a hand, and where a round begins in it. |
| `one-plant.json` | Check which plants Just one plant offers one after another: a flagged plant first, then the one longest since a look, with dormant, gone and already seen plants left out and nothing during away time. |
| `round-writes.json` | Run `input.action` for the watering round (`water`, `reading`, `lookedOver`, `delete`, `putOff` or `notYet`) on `input.stored`, at `now` in `zone` for `personId`, with new ids from `newIds` in the order they are written. `expected` holds every record written, as stored, per kind in write order (an edit is the whole stored record after it), and for `notYet` the `result`. New records must have the same fields in the same order. Edits keep fields the app doesn't know. |
| `plant-log-writes.json` | Run `input.action` (`note`, `createReading`, `correctReading`, `delete` or `photos`) for the plants in `input`. Compare the timeline and care log records written, or that the action was `rejected`. The photos are records only, with no images. |
| `timeline-corrections.json` | Run `correct` or `delete` on `entry`, which belongs to `plant`, at UTC+01:00, with the photos and measurements in the collection. Compare each record written per kind, as stored after the change, or that the action was `rejected`. A correction that changes nothing writes nothing. |
| `plant-form-basic.json` | Run `create` or `edit` for a plant's nickname and place, with a new room or spot in some cases. Compare the plant and its history entries, or that it was `refused`. |
| `plant-form-places.json` | Run `add` or `resolve` for a room or spot name. A name that is taken gives the place that exists (`existed`). Compare the result and the records written. |
| `propagation-writes.json` | Run `input.action` (`stage`, `milestone` or `nameNote`) on the batch. Compare the batch and its history entries, or that it was `refused`. |
| `pot-up-and-notes.json` | Pot up the batch with `request`, or add `note` on `noteDay`. A date left out means the current UTC time. Use the plant ids in the request, and take history and care log ids from `ids` in order. Compare the refusals and every record written, in order within each store, including the plant before and after it joins a pot that exists. |
| `plant-care-actions.json` | Run the care action on the stored records with the role, person and ids given, at UTC+01:00. Compare the refusals, the batch count and each saved record in order, including product doses, history arguments and unknown fields. The plant and its put-offs stay unchanged. |
| `problem-writes.json` | Run `input.action` for pests and problems: `describe` reads the open cases, `check` and `treat` log on an open case, `update` and `close` change a problem. Compare the records in the order they are written and the parent record afterwards. |
| `full-plant-form.json` | The first case holds the rooms, lamps, names and ids the others share. For each other case, run `create`, `edit` or `status` (`FullPlantFormWrites`) with the plant, the changed fields, the photos or the other plants given. Compare every plant and history entry written, or that it was `refused`. New records have their fields in the same order. |
| `wish-writes.json` | Run `input.action` for a wish: `create` and `edit` save the form's ten fields as the page leaves them, `delete` soft-deletes the wish's live photos newest first and then the wish, `markGot` moves it to Got with a plant id, a propagation id or neither and moves its photos as reference photos, `putBack` returns it to the open wishes, and `display` gives the display name, null where Core takes the text from a resource, and whether it is got. Compare the writes in service order and the result, or that the action was `refused`. New records have the fields in the order System.Text.Json writes the Wish entity; edits keep fields and values the app doesn't know. |
| `away-writes.json` | Run `input.action` for away stretches: `create` and `edit` set from, until and kind, `delete` soft-deletes, and `imBack` ends the stretches in the span that is on `today`. Compare the records in the order they are written, or that the action was refused. New records must have the same fields in the same order. Edits keep fields the app doesn't know. |
| `recently-removed.json` | Run `input.action`. `list` reads the raw records and the ids of the photos whose images are on the phone at `now`, and compares the items in order and the count of stripped ones with `RemovedRules.Build`; a name is null where Core reads it from a resource text. `putBack` puts the item of `kind` and `id` back for `personId` with `role`, and compares the writes in service order, the photo ids queued for upload again, and that a role that may not send a written kind is refused. The stored records are whole, with an unknown field that must survive. |
| `today-extras.json` | Load the collection through the same stores as the Today files. For each problem, check the text of `ProblemText.Signs` over `KnownSigns` in English (`en`) and Danish (`da`), and `ProblemText.DaysLasted` on the day of `now`. Each sign text in the input is read the way `Enum.TryParse` reads it, so the odd spellings matter. For each plant, check `NeedsAHand.Line` in English and Danish, which is null when there is no line. A mark can be null in the list. For each plant offered pollen, check what `PollenMatches.For` returns when called as the Today page does: the pollen as the pollen store lists it (unused first, newest first, each parent resolved), with the marks, crosses and put-offs of the collection. Compare the plant, the stage, the day the flowering started and the pollen ids in order. `titles` are the names of the pollen's parents and `lines` are `PollenService.Line`, in English and Danish. For each rooted batch with something left and a reserved promise, check `PromiseRules.RootedReservations` and `ReservedNames`: the batch, its promises in order and the names. The promises are only read when `promisesOnToday` is true in the settings. For each batch, check `StartedCount` and `RemainingCount`. For each pest case, check `PlanName` as stored. For the visit days, check `SitterVisits.Dates` over the trip that is on, using the sitter sheet saved under `SheetId`, or the defaults when there is none. `upcoming` is the trip mentioned above the sections, from `AwayTime.Upcoming`, and null when someone is away or in quiet time. A case with `backupInputs` gives the last backup day and whether the person was signed in. For each, `backup` is what the page decides about the backup reminder: null for none, `"never"`, or the days since the last backup, which are at least 30. Deleted records are left out and the rest keep their input order. |
| `today-edges.json` | Compare Today and the watering round just before and after midnight, a leap day, New Year and the clock changes, in the named `zone`. The cases with a named zone run on the JVM only. |
| `rooms.json` | Read the collection's places, plants and propagations and check `RoomReader.list` and `RoomReader.page`, the Kotlin ports of `Room.List`, `Room.InUse` and `RoomService.GetPageAsync`. Compare the ordered rooms with ids, names, spot ids and names in order and every count, the same for the rooms in use, and for each id in `pages` the page's name, room id, spot ids and counts, and the ordered plant and propagation ids with their spot names. A page of a place that is gone has `gone` set. |
| `place-writes.json` | Run `action` of `PlaceWrites` on the stored `places`: add a room or a spot, rename or put two together, change the note, windows, light check, Outdoors and Frost free, set the order for going round, and remove. Compare every place written, or why it was refused. |

The Today files use a single settings record and arrays of records for each populated store. Treat unlisted stores as empty. Each day is calculated from the same collection, with no actions taken between days.
