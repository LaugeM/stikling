# Stikling for Android

More → Compare with a friend opens the same comparison as Wishlist. Editors can open We moved house under the rooms in More or from Rooms, and follow the still-to-place card on Today or Rooms. The Plants and Propagate lists open their own import flows. Pasted imports and comparisons work offline; looking up a public page and the optional website catalogue need a connection. Leaving a screen does not by itself import, undo or move anything.

## Modules and layout

- `core/` (`app.stikling.core`): Kotlin Multiplatform rules and unit tests in `commonMain`, with no Android or JVM APIs. Packages follow each domain (`backup`, `care`, `edits`, `measurements`, `media`, `model`, `orders`, `pests`, `photos`, `plantform`, `plants`, `pots`, `problems`, `promises`, `propagations`, `reminders`, `rooms`, `search`, `sellers`, `settings`, `stock`, `storage`, `sync`, `timeline`, `today`, `wishes`). `storage/RawRecord.kt` owns raw JSON records and `editToSave`.
- `storage/` (`app.stikling.storage`): SQLite storage through SQLDelight (`RawRecords.sq` and numbered `.sqm` migrations), `SqlRecordStore.kt`, `FileMediaStore.kt`, and ZIP backup reading and writing under `backup/`.
- `storage-contract/` (`app.stikling.storage.contract`): in-memory `RecordStore` and `MediaStore` plus the shared contract test suites.
- `app/` (`app.stikling`): Compose screens, navigation, sync and Android integration. Top-level entry points are `StiklingApplication.kt`, `MainActivity.kt`, `AppSync.kt`, `SyncWorker.kt`, `CollectionView.kt`, `RecordsPage.kt` and `Theme.kt`; screens live in domain packages (`account`, `away`, `batchform`, `careintervals`, `comingback`, `edits`, `measures`, `orders`, `ownkinds`, `photos`, `plantform`, `plants`, `pots`, `problems`, `promises`, `propagations`, `reminders`, `rooms`, `round`, `search`, `sellers`, `settings`, `storage`, `supplies`, `today`, `transfer`, `week`, `widget`, `wishes`).
- `app/src/main/res/`: English strings in `values/*.xml` and Danish strings in `values-da/*.xml`, checked by `tests/python/test_android_texts.py`.
- `app/src/test/kotlin/app/stikling/`: Robolectric and Compose tests, with shared test helpers (`KeptPlace.kt`, `Restart.kt`, `SheetBack.kt`) at the package root.
- `live-sync/`: end-to-end sync tests against the real local API (enabled only with `-Pstikling.live=<API URL>`).

## What the app does

The debug app opens on Today, which shows what needs doing from the records on the phone. Today shows flowers with matching pollen, rooted cuttings promised to someone, problem signs and how long they have lasted, help a plant needs, finished treatment plans and how many cuttings a batch started with. It shows upcoming trips and sitter visits. Each care group shows up to five plants until you tap Show all. You can turn on an easy day on Today to see only what can't wait. From Today you can go the watering round, which logs Watered, meter readings and Looked over and keeps the screen on. The round can leave out plants that need a hand for the rest of the day on this device. Just one plant, on Today and where a round starts, shows one plant for a day with little energy, a flagged one first and then the one longest since it was looked over, with Looked over, Water, That's enough, Note, Photo and One more. The round and Just one plant show the plant's photo. Nothing is stored for it except the entry or watering it logs. After a trip or quiet time, Go round these opens the Welcome back list in order. Plants shows the collection as a list or grid. All photos on Plants shows photos by month. Choose a plant, room or tag, then tap a photo to see it on its page. Open a received link or paste it under More to preview the copy. Editors can keep the plant or cutting with its history and photos. Opening the link again lets you fetch missing photos without replacing your edits. Lists sort names in the language of the app, as on the web. Search names, tags and collection numbers, or filter by room, status, quarantine, dormancy and open problems. A plant's page shows its photos, when it last got water, open problems, its facts and family, and a diary by date. Write a note for today or an earlier day, log the usual watering with one tap and undo it, log other care from Care, and correct or delete an entry. A new note of text only has Bring it back, on a plant's page and on a propagation's page, and so has the sheet that corrects a note. The note comes back on the same day next year or on a day you pick. From that day Today shows it under Notes coming back, with Done and Again next year for someone who may change the entry, and not on an easy day. Its day shows in the history as on the web. Add a photo on the page opens the phone's camera app or Android's photo picker. Its room, propagations, parent and young plants open from the page. A plant can be added, and its details edited. A plant's and a propagation's page have the Promised and reserved card. The note sheet of a plant and of a propagation has Measure, with height, width, leaves, root length and your own kinds, and correcting a plant's entry can change them. Old history lines that were saved with only English text are shown in the reader's language. The menu on the page moves the plant, flags it, puts it in quarantine, marks it as dormant, follows a move to semi-hydro, pots it with another plant, says that some of it died or was given away, offers it for swap, changes its tags and deletes it. You can also split a pot into several plants. Something's wrong on the page reports a problem with the plant. Pests and problems under More, and the case and problem rows on Today and on the plant's page, open the pest cases and problems, where treatments and updates are logged and cases and problems are opened and closed. Under More you can make, edit and delete treatment plans. You can also make and start a plan on a pest case. For a case with several plants you can tick them off one by one or by room and reopen the checklist from the case history. Editors can also make and edit treatment recipes under More in the app. Propagate lists cuttings, seeds and other batches. Search by name, source or collection number, or switch between in progress, finished and all. Open a batch to see local photos, notes, stages, counts and dated history. A batch can move to its next stage, take a note and photos, get its care logged and be potted up into plants, all of it or some of it. A batch can be started and its details edited. All or some of it can be marked as failed or given away, and some can move to a new batch. An entry in that history can be corrected, with its text, day and measurements, or deleted, and deleting one says first if the date of the first root or first leaf goes with it. Settings under More changes the settings that follow the person, such as units and what Today shows. Settings under More can use system colours on Android 12 and later. This choice stays on the device and is off by default. Settings also turns on the daily notification. Whether it is on stays on the device. Its time and days are in the person's settings record, as on the web, and the text is worked out on the phone when the time comes, with no account or network. More has an Account section for signing in to a Stikling account and out again. Pull down on Today to sync, or use Sync now under More. More shows when the last sync finished, how many records, photos and files are waiting to be sent, how many files the server doesn't take, and whether to try again. When a sign-in has ended, Today and More say so. Add photos under More takes photos from the camera, the picker and the phone's share menu, and holds them until they are sent to a plant or propagation or discarded. Rooms under More adds, renames, orders and removes rooms and spots, with their notes, window directions and light check. A room's or spot's page opens its readings, grow lights and shelf photos from the About section, and shelf photos also open from More. More groups the pages as on the web. Under Supplies you can open All supplies for stock and the shopping list, or go straight to Orders, Sellers or Pots. More also has Wishlist, Care intervals, Away and quiet time, and the collection's own kinds of care and of measurement. Orders can be added, edited, deleted and unpacked into plants and batches. You can start an order from a wish, attach images and PDFs to an order, open or remove files and see how much you spent each year. An order also opens from Today, the wishlist and a seller's page. A seller's page shows how its plants have done and what was paid, and has a button for a new order. A seller that is only written as text on a plant is made into a seller once the whole collection is on the phone, for someone who can edit. That is when the app starts or the collection is opened, after a sync that brought changes, and after a backup is restored. A collection of an account waits for a sync to get through first. Pots shows the pots you have by kind and family, and a pot can be added, changed, deleted and put on the shopping list. You can add and remove pot photos, check whether a pot fits and open the guide to watering with a wick. Importing pots from Google is still only on the web. When a pot is deleted on another device while its edit form is open, saving the form brings it back. The magnifier on Plants and Propagate searches the open collection's rooms, spots, plants, propagations, notes, wishes and pots, and what is written about problems and pest cases. A note result opens its page without scrolling to the entry. A pot result opens the pots page at that pot, for someone who can edit. When signed in, More has a link to stikling.app for the tools the app doesn't have yet. The Today widget for the home screen shows the date, how many plants and propagations the open collection has, and how many plants to check when Today offers a round. Tap it to open Today. It reads the records on the phone and follows edits, sync and the start of a new day. In Settings you can choose a collection and make or restore a backup. A backup includes the collection, personal settings, full-size photos and attached files. Today reminds you to make a backup when signed out.

From More or Away and quiet time, editors can print a plant-sitter sheet, save a PDF or share text. Instructions typed on the sheet stay in private storage on this phone, outside sync and backups. Away dates, sheet options and plant watering methods belong to the collection.

Crosses and seeds under More opens the cross log, seed lots and stored pollen. The same book opens from one row on Propagate, which says how many crosses, seed lots and pollen there are. Under About the plant, the family rows link to crosses that produced the plant or used it as a parent. A propagation links to its seed lot and cross. Editors can start a cross with it as either parent or collect its pollen; Today can preselect matching stored pollen. Viewers and helpers can read the book but cannot change it.

Select plants or propagations for labels, or print one from its page. Android can share PNGs with a label maker or print tape and sheets, including partially used sticker sheets. QR codes open the web app.

Find the name from a photo is beside the name search on plant and propagation forms and under missing or unsure names on their pages. It needs a connection and a signed-in editor. Stikling sends a JPEG without location data through its own API to Pl@ntNet. Tap a suggestion to fill the form or save a guess on the page. A new photo only goes into the collection if you choose to keep it. On a form it is added when you save, and it keeps the day it was taken. If there is no room to keep a photo from the camera, it waits under Add photos after the next start.

On a plant with cf., aff. or sp. in its name, Check the name records the day, how you checked and an optional photo of that plant. This works offline. Every check stays in the history.

From a plant, follow the family tree to another generation, or choose Print its story in the plant's menu to select photos and notes for a local print or PDF. The paper does not include prices or recipients. After three measurements of the same kind, plants and propagations show a growth chart above their history. Choose a point to jump to its exact entry. From a room or spot, What has lived here opens its past occupants, for helpers and viewers too. Back returns to the place you came from.

More keeps your place when you go back from a page. The week ahead shows seven days of care and watering checks. You can tick what you did, log it for today and undo the entries from this visit. Watering checks for later days start unticked. Flowering shows plants in bud or in flower, what usually flowers next month and past blooms by month and year.

Money shows what was spent and brought in each year from the prices typed. Propagation results shows how each medium and type has done, and opens Your year. The year's cards can be saved or shared one by one, together or as a video. They are drawn on the phone from the photos already stored there. Editors can add, change and remove their own fields under Settings on More.

Editors can take stock room by room from More, from Plants or from the seasonal card on Today, and check the results before acting on missing plants. Tidy up is under More or Your data in Settings. It lists gaps and possible duplicates, and asks before removing an unused item. Back closes the removal question and leaves the item in place. Its Recently removed row opens the collection's existing restore screen. Helpers and viewers do not see these editor actions.

Open Public page under More to see links for the collection and for individual genera, tags or plants and cuttings up for swap. Editors can preview names and photos on the phone, publish a page, change the layout and what visitors see, or turn the page off. The whole collection can have its own address and a contact for swap requests. Plant and propagation profiles also have a link for just that plant or cutting. Anyone with a link can open it. Managing links needs a connection. Visibility changes to records and tag renames take effect after sync.

Under More, editors can open Tags to add a tag to several plants, rename a tag or merge two tags. Public page filters follow the new name after sync. Recently removed lets editors put back plants, cuttings, photos and notes removed in the last 30 days. Putting back a photo or note also brings back its plant or cutting if needed. The phone queues restored photos for upload.

Plant dictionary under More has the names that come with the app, by group, family, genus, species and cultivar, and works offline. A name's page shows where it grows wild, your plants, propagations and wishes of it, how its propagations went and your own note, and editors can add it as a plant or a wish. The notes also show under the name on a plant's page. Your collection counts your plants by genus and room, and each bar opens those plants. Plant names lists the sources and their licences. The files are read in the background. The areas plants grow wild in are let go of a moment after the last page is closed, and the names when the app is in the background or the phone is short of memory.

More → Rooms lists the rooms; More → Map of the home opens their map, before Shelf photos. Open a room or spot for its map, or choose Show on map on a placed plant or active propagation to find it there. With one current room the home map goes straight to its room map. Viewers and helpers can look; editing the layout needs permission to edit. Back returns to the same place in the menu or room page. The maps also have a list and buttons for moving and turning without dragging.

Under More, Treatment recipes is in Care; Soil mixes, Fertiliser and products, and Feed mixes follow Pots in Supplies. All supplies opens these same catalogues as well as Orders, Sellers, Money and Pots. Use-by rows and search hits open the matching entry. An existing plant with no feeds can open Feed mixes from its watering form; logging a treatment with no recipes can open Treatment recipes. Back returns to the form without discarding it. Viewers and helpers can read feeds and treatment recipes and measure a mix without recording it. Soil mixes, products and catalogue writes are for editors.

## Adding a page under More

In a new file in the `app.stikling` package, declare an internal `@Serializable data object` that implements `MoreDestination.CollectionPage`. Use a serializable data class if it takes arguments. Keep the name stable because Android saves it with the stack. Its `@Composable override fun Content(context: MorePageContext)` calls the screen with `context.collection`, `context.active` as needed and `context.back`. To open another page, call `context.open(otherPage)`.

Add one `MoreEntry` to `moreEntries` in `MorePages.kt` in the same group and order as on the web. Use `editorOnly = true` for an editor tool and check permissions in the screen too. A page reached only from another page needs no menu entry.

A page that shows no records implements `MoreDestination.ReadingPage` instead, so it opens for everyone, also signed out. Guides, Help and What's new are such pages, in `ReadingPages.kt`. A new page that Help or What's new links to on the web also gets a line in `AppLinks.kt`.

## Guides, Help and What's new

Their text comes from the web app's. [tools/app-text](../tools/app-text/README.md) writes it to JSON files, and says which answers and lines the app leaves out or words differently. The build copies those files and the guides' photos into the app, so all of it can be read without a connection. When the app gets something it lacked, change the decisions there so its answer and its line in What's new come along.

## Build

Use JDK 21 and the Android SDK with platform 37.2 and Build Tools 36.0.0. Android Studio can install them in SDK Manager. Open this directory as a project and select JDK 21 for Gradle.

For a command line build, set `JAVA_HOME` to the JDK and `ANDROID_HOME` to the SDK. You can also give Gradle the SDK path in an untracked `local.properties` here. On Windows, use forward slashes and escape the drive colon, for example `sdk.dir=C\:/Android/Sdk`.

From this directory run the following command. In PowerShell, use `.\gradlew.bat` in place of `./gradlew`, and quote a `-P` flag that contains a dot, like `"-Pstikling.js=true"`, since PowerShell splits an unquoted flag on the dot.

```sh
./gradlew :core:jvmTest :storage:test :storage-contract:jvmTest :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The wrapper downloads Gradle on the first run. The APK is at `app/build/outputs/apk/debug/app-debug.apk`. Android creates a local debug key on the first build.

`:core` and `:storage-contract` can also build for JavaScript, so their code can later run in the web app. The target is off by default, and the Android build never needs Node or npm. To run their tests on JavaScript too, put Node 24 on the PATH and run:

```sh
./gradlew :core:allTests :storage-contract:allTests -Pstikling.js=true
```

In PowerShell, quote the flag:

```powershell
.\gradlew.bat :core:allTests :storage-contract:allTests "-Pstikling.js=true"
```

The tests read the golden vectors in `../tests/golden-vectors`, or the folder in `STIKLING_GOLDEN_VECTORS`. The npm lock file for the test tools is `kotlin-js-store/package-lock.json`.

## Release build

```sh
./gradlew :app:assembleRelease
```

The APK is unsigned and lands in `app/build/outputs/apk/release/app-release-unsigned.apk`. R8 removes the code and resources the app doesn't use, which takes it from about 18 MB to 3 MB. Names are kept, so stack traces can be read without a mapping file. The libraries bring their own R8 rules, and `app/proguard-rules.pro` has the few on top of them.

To sign it, set `STIKLING_KEYSTORE` to the path of a PKCS12 keystore, `STIKLING_KEYSTORE_PASSWORD` and `STIKLING_KEY_ALIAS` in the environment, and run the same command from a clean copy of the commit. The APK is then `app-release.apk`. With only some of them set the build stops. Never put these values in a file in the repository or in a workflow.

Every build of the same commit gives the same bytes, on Windows and on Linux. F-Droid needs this, since it builds the app itself and only publishes it with the app's own signature when its build matches the release. CI builds the unsigned APK on both systems and compares them with `.github/scripts/compare-apks.py`, which names the files that differ. To compare two APKs yourself, run this from the repo root:

```sh
python .github/scripts/compare-apks.py <first.apk> <second.apk>
```

Two things in `app/build.gradle.kts` keep it that way. The commit isn't written into the APK, and AndroidX's prebuilt library isn't stripped, since that depends on whether an NDK is installed. A rule in `app/proguard-rules.pro` keeps the signatures of two coroutine methods, because R8 picks between two types for them at random. If the comparison names `classes.dex` and the code is the same, look for another method like that before anything else.

An app signed with another key can't be updated in place, so the release build can't replace the debug app on a phone without uninstalling it and losing its data. To try what R8 made, build `releaseCheck` instead. It is the release build with the debug key and the id `app.stikling.check`, so it installs next to the app with data of its own:

```sh
./gradlew :app:installReleaseCheck
```

To sign in there, let it open stikling.app links as described for debug builds in [Signing in](../docs/dev/sign-in.md#the-android-app), with `app.stikling.check` as the package. Android lets one app at a time open them, so turn it on for `app.stikling` again afterwards.

## Sync on the phone

People and invitations under More shows the open collection. Editors can rename it. Owners and editors who manage people can invite someone, copy or share the link, withdraw it and manage members according to their role. Owners can hand over the collection. Other members can leave after checking what is only on this phone. Leaving keeps the local copy separate for the usual removal check. Open a stikling.app invitation link or paste it here to preview it. The final confirmation opens in the browser because the API only accepts a web sign-in for that step.

Opening the app, signing in or saving changes starts a sync. The app also syncs when it comes to the front and every five minutes while it is on screen. After each change, and after a sync that failed, `AppSync` also queues one WorkManager job (`SyncWorker`) that waits for a connection. While a job runs, it takes another turn instead of being replaced. The job goes through the same queue as the open app and finishes at once when nothing waits. Several quick changes share one run. A change during a run gets another turn. Each run asks `/me` for current memberships, syncs personal settings and runs record and media sync for each collection. A partial failure keeps the last successful time. The daily alarm uses local records and settings even offline. Signed-in notification controls and alarms wait for the first settings pull, including an empty response. Until then the alarm retries after 15 minutes and leaves the day unhandled. Before creating personal settings, the app checks `/me/settings` again. If it cannot check, the edit waits for the person to try again. It reads and patches the newest settings record by `updatedAt`, whatever its id. The alarm uses 08:00 without saving a time until the person picks one. The first PUT after an empty pull carries `If-None-Match: *`. If another device got there first (412), the phone fetches its settings, patches just the settings picked here and sends the result without the header. Settings created in the app hold only what was picked, so each of those counts, also one with the default value. A record from the web app or its backup holds every field its version knew. A default there can't be told from a setting nobody touched, so the server's value is kept. `pickedSettings` decides this here and at sign-in, and tells the two kinds of record apart by `deletedAt`, which every web version writes and the app leaves out. The phone remembers the empty pull across restarts so it can also apply those edits if the next pull already has a record. An open round reads the plant or cutting and today's answers again and writes under the same lock as pulled records. If a sync changed them, only that card is built again, or taken off the round when its plant has left, and the round stays where it is and waits for another tap. Just one plant does the same.

Settings remembers the open collection per person on the device. Without a choice, or if it is gone, Today keeps the main collection for this sign-in while it is still in `/me`. Otherwise it opens the first owned collection, or the first membership if none is owned. Only editors can restore a backup or go the round while signed in, since an answer can write a put-off as well as a care log.

More explains how to move a collection from the web app, by signing in or by restoring a backup. Report a problem opens an email draft with the versions of Android and Stikling and no attachments, which the person sends themselves. Delete account opens the instructions on stikling.app in the browser, and the app itself deletes nothing.

Backup uses Android's file picker. Choose a file for one ZIP or a folder for several parts. The app builds the ZIPs in its cache first, fetching missing images and files while signed in. As on the web, a photo or attachment that can't be found is left out and the backup is still saved, with a count of what is missing. Only a complete save, with every full-size photo, thumbnail and attachment, updates the last backup day on this device, so the reminder stays. The web planner keeps a plant's photos together. If that would exceed the web picker's 512 MiB limit, the Android writer splits the group between photos.

Select all parts of a full backup together. The picker checks the part numbers in the filenames. A backup with thumbnails only, or without some photos or files, restores its records and whatever media it holds, and a photo with only its thumbnail is queued for sync too. Check the date, counts and destination before confirming. When signed in, restoring needs a connection to check editor access with `/me`. Restore waits for sync, merges the same lists as the web app, keeps unknown fields and queues restored records and media for sync. Other kinds already on the device stay untouched.

The app stages incoming media and pending deletes in the collection's `restore` directory. One SQLite transaction writes the restored records, their change marks and the batch id under a separate `restore` owner in `sync_state`. Only then are staged files moved into place and deleted attachments freed. On opening the database, the app finishes committed batches and discards uncommitted ones before sync can start. If moving the files fails after the commit, the restore says to reopen the app, and a new restore says the earlier one has to finish first.

At sign-in, after `/me` and before sync, the app moves signed-out records from `MainSpaces` into the main collection. A helper or viewer leaves them and their media signed out. Plants says so, also offline, and each sync looks again. Once the person has a collection they can edit, the records move there and it opens, unless they have picked another. Personal settings go to the person's space for every role. This runs after the collection move. The app fetches `/me/settings` first. A signed-out record that isn't newer than the server's is dropped, as in a pull. A newer one adds only the settings picked while signed out onto the server's record, with a stamp past both even if the phone's clock is behind, so a sparse record from a reminder edit never replaces the whole of it. If the server has no settings at the move, the signed-out record moves as it is and its edits still apply if another device creates settings before the first upload. If the app restarts before the move, it checks again. If the server now has settings, the signed-out record must be strictly newer for its edits to carry over. The usual sync rules pick the newer version of each other record. Unknown kinds stay queued until the app knows how to send them.

The app copies photos, thumbnails and files first. It moves the collection records and queues local changes in one SQLite transaction. A row that can't be read stays where it is. The old change list keeps the ids of media still to remove, so an interrupted move can finish on the next run. Each copy is written to a small journal first, in a record space of its own that no sync reads. A move that fails or is cancelled frees the copies that have no record in the collection, and so does the next run if the process stopped before it could. Media that the move did not copy is never touched. A failed move never stops the collection from opening and syncing. It is tried again in the background and at the next sync, Plants and More say some records couldn't be moved yet, and the main collection isn't saved until it is done. The encrypted sign-in keeps the person id for offline starts and the main collection id once the move is done. If the saved main collection has left `/me`, its space moves into the new main collection the same way, once the person can edit that one, and its sync state starts over, as on the web. Each person's copy of a collection has its own record space, cursor, pending changes and media directory. Signing out hides these copies and shows what remains in `MainSpaces`. Signing in again as the same person brings the copies back.

Pages opened from a list, a search result or another page go on the stack in `plants/OpenPages.kt`, so back leads through them in order. Tabs use `StiklingApplication.collectionView` and reload when its revision changes. Key screen state by space so a previous collection cannot stay on screen. For writes, take the active records from `sync.state`, check the role and that the same sign-in and collection are still active, and call `sync.localWrite` after saving. Only the server id goes on the wire.

## Removing data and moving to a new phone

`LocalRemoval` removes what one signed-out person has on the phone. The database deletes all their records in one transaction and leaves a receipt for each of their spaces. From then on the removal has happened, and the images and files are freed straight after or when the database is next opened. Nothing is removed while something can still be sent. That includes a change, photo or file an earlier role held back, once the saved role allows it. When it can't be sent any more, for example because the account has lost the collection, More says what would be lost and asks once more. When a role blocks a change, the phone keeps its mark under the same separate owner key older versions used. Each sync reads both lists in key order after the pull. A blocked change counts in the removal warning, but does not keep a background job running. Photos and files left off the upload lists have their own notes. Sync queues them again when the role allows it and the record is still live.

`transfer/PhoneTransfer.kt` sends the records, photos and files, and the photos that wait to be given to a plant, when Android copies one phone straight to another on Android 9 and later. The new phone starts signed out. What arrives is received in `files/transfer/next`, waits in `files/transfer/in` once all of it is there, and is put in place before the database is opened, but only on a phone without records of its own. `allowBackup` has to be on for this. `TransferAgent` sends nothing to Google's cloud backup, and the rules in `data_extraction_rules.xml` leave everything out of it too.

## Live sync test

`:live-sync` syncs the Kotlin engine with the real API. Each test device has its own database in memory and signs in as a new test person with the API's Development test sign-in. The tests check that records and settings reach a second device, that the newest edit wins and a deletion stays deleted, what a helper may send, and what happens when someone is removed from a collection. The app's write rules are tested the same way, so what a rule writes on one device is checked on a second, and a helper's care log and note written with the rules reach the owner. They also check that photos and attached files reach a second device unchanged, that a helper's photo does, and that two devices that both start without settings keep both sets of choices. A record keeps its exact text, with unknown fields, escapes, emoji and spacing, since the API sends the text it was given.

The test needs Docker and a running API, so it is off by default: `:live-sync` is only part of the build with `-Pstikling.live=<API URL>`, and the release build never sees it. Start the API from the repo root, then run the test from this directory:

```sh
docker compose up --build --detach
./gradlew :live-sync:test -Pstikling.live=http://localhost:5180
```

In PowerShell, quote the flag:

```powershell
.\gradlew.bat :live-sync:test "-Pstikling.live=http://localhost:5180"
```

The first command returns before the API is ready. It is ready when `http://localhost:5180/health/live` answers.

## Run

Start an emulator or connect a phone with USB debugging enabled. Use Android 8.0 (API 26) or later. Run `./gradlew :app:installDebug` and open Stikling from the launcher. The app follows the device language and light or dark theme.

A debug build can load the records from a backup, so the screens have something to show. Take `data.json` out of a backup ZIP, copy it to the phone and start the import from a `sh` shell:

```sh
adb shell "run-as app.stikling mkdir -p files/debug-import"
adb shell "run-as app.stikling sh -c 'cat > files/debug-import/data.json'" < data.json
adb shell am start -n app.stikling/app.stikling.debug.DebugImportActivity
```

To clear it again, run `adb shell am force-stop app.stikling` and then `adb shell run-as app.stikling rm -r databases files/debug-import`. A backup holds a real collection, so don't commit a `data.json`.

On a pull request that changes the app, CI opens it on four emulators with a small made up collection, in English and Danish, light and dark, at 200% text and with the phone on its side. The check fails when the app crashes, a page doesn't open or a half typed plant is lost. It can't tell whether a page looks right, so look at the pictures it uploads, which are the artifacts that start with `emulator-pictures`. It is signed out, so it doesn't try signing in or syncing, and it doesn't try photos or notifications.

To run the same check on an emulator of your own with Android 13 or later, run this from the repository root. It removes the app and its records from the emulator first, and refuses to run on a real phone:

```sh
python tools/phone/emulator_check.py android/app/build/outputs/apk/debug/app-debug.apk
```

A new page goes in `MORE` or in `Walk.pages` in that script.

`tools/phone/round_check.py` is for a phone or an emulator with data to keep. It updates the app on top and runs the fixed checks without removing anything, see [docs/dev/phone.md](../docs/dev/phone.md).

## Code

- `:core` holds rules and unit tests in Kotlin Multiplatform, with the code in `commonMain` and a `jvm()` target that `:app` uses. It defines the `RecordStore` interface and holds no storage code. Keep it free of Android and JVM APIs.
- Screens that write build each new record or edit with `RoundWrites` in `:core`, which writes the same JSON as the web app (golden vectors in `round-writes.json`). An edit changes only the fields it names, so fields the app doesn't know survive.
- `:core` also has the rules for notes, moisture readings and photo entries on a plant (`PlantLogWrites`), a plant with every field, as the web app saves and records it (`plantform`), a batch's stages, milestones and name note (`PropagationWrites`), the actions on a plant's page such as moving it, quarantine and tags (`PlantActionWrites`), plants potted together and deleting a plant (`PottedTogetherWrites`), potting up some or all of a batch and plain notes on it (`PotUpWrites`), and the rest of the care log (`PlantCareWrites`). They are tested the same way, and some of them have no screen yet. The plant page uses the ones for its diary, care and menu, a propagation's page the ones for stages, notes, care and potting up, and adding photos uses `photos`. Rooms and spots (`rooms`) and a plant's old versions have both rules and screens.
- Photos that are picked or shared are noted in `photo-inbox/rounds` before any of them is read, with where they go (`photos/PhotoRounds.kt`). If the app is stopped, the round goes on the next time a screen opens. A photo that can't be read by then is counted, and the count shows until the person closes it.
- A form that saves an existing record puts what was typed together with what is stored now through `core/edits`: `EditShape` says which fields belong together, and `EditBase` starts the save from the stored record or from the one that was deleted meanwhile. When the person has to choose, saving stops with `AskFirst` before anything is written, and `NewerVersion` in `app/edits` shows the question.
- The pest and problem screens are in `app/problems`. They read through `ProblemReader` and write through `CaseWrites` and `ProblemWrites` in `:core` (golden vectors in `case-writes.json` and `problem-writes.json`).
- `:core` syncs personal settings and collection records through a Ktor client supplied by the app. After a collection's records, `MediaSync` sends the photo images and attached files on the upload lists and fetches the thumbnails the device doesn't have. Full size images and files from other devices are fetched when they are opened.
- `:core` defines `MediaStore` for photo images and attached files, with the lists of what may not have reached the server yet. Which photos still need a thumbnail is worked out from the photo records, so there is no list for that. Code that frees the media of a deleted record, and code that brings a record back (Put back, a backup restore), takes `MediaStore.withSpaceLock` for the collection, so the two can't overlap.
- `:storage` stores the records in SQLite through SQLDelight on the phone. It is a plain JVM module. `FileMediaStore` keeps images, files and the upload lists as files under a directory the app passes in, each written to `tmp` and moved into place. `BackupZipWriter` and `BackupZipReader` write and read the backup ZIPs the web app writes and reads, in parts when the images are too large for one. They always hold the full size images.
- The app keeps one record store for the process in `StiklingApplication`, and opens it off the main thread. Records made with no account live in the main collection, `MainSpaces` in `:core`, as on the web they live in the main database.
- Phones keep the SQLite file, so every change to `RawRecords.sq` after version 1 needs a migration next to it: `1.sqm` takes a database from version 1 to 2, `2.sqm` from 2 to 3, and so on. Then run `./gradlew :storage:generateMainRecordDatabaseSchema` and commit the new `<version>.db` in `storage/src/main/sqldelight/databases`. `:storage:test` runs `verifySqlDelightMigration`, which fails when the migrations don't give the current schema.
- `:storage-contract` holds the in-memory `RecordStore` and `MediaStore` and the contract tests every implementation passes.
- `:app` signs in through Clerk with AppAuth in `account/`. [Signing in](../docs/dev/sign-in.md#the-android-app) has how it works and how to sign in on a debug build.
- `:live-sync` holds the live sync test and no app code.
- `:app` holds the Compose screens, theme and Android resources. English strings live in `res/values/` and Danish in `res/values-da/` under `app/src/main`.
- [The version catalog](gradle/libs.versions.toml) lists the plugins and libraries. Use open source dependencies from Google Maven or Maven Central.

The display font is the web app’s [Bricolage Grotesque](../src/Stikling.Web/wwwroot/fonts/bricolage-grotesque-latin.woff2), decompressed to a variable TrueType font with FontTools. Its [SIL Open Font License](app/src/main/assets/OFL.txt) is included in the APK.
