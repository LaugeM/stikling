# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

## Users

The primary user is the developer, tracking his own houseplants and the cuttings taken from them. The app is built around that collection first, and nothing is made worse to suit someone else.

Two further audiences are real:

- **Houseplant hobbyists.** The app is public on GitHub Pages so anyone can use it. Some of them are casual plant owners who will never take a cutting. Features aimed at them, mainly watering and care logging, are built on purpose even though the developer does not use them.
- **Developers.** The repository is public and the code gets read as closely as the app gets used. Both have to hold up. Reach and real use matter more here than revenue, which is why the app is free and stays free.

Those who track their plants at all are mostly collectors with 50 plants or more, kept in a spreadsheet. They don't want fixed watering schedules, and they worry about getting their data back out.

Danish speakers may be the easier early audience, because the subject is niche and the app has a Danish name.

## Product Purpose

Keep track of plants, the propagations taken from them, and how both develop, with a photo timeline for each one. It exists because a propagation is a thing with a history worth recording: where it came from, what it was rooted in, how long it took, and whether it worked.

Success is the developer using it for a full season on his own collection, and other people finding it and coming back.

## Positioning

The propagation is a record in its own right, not a note attached to a plant. It is linked to the plant it came from, carries its own type, medium, stage, count and timeline, and can be promoted to a plant while the lineage survives. The family tree holds across generations.

Everything works on the device, with no signal and without an account. The app opens from a link and installs to the home screen. Signing in is optional, and keeps the same plants and photos on every device.

## Operating Context

Phone first. The common moment is standing at the plant with one hand free, taking a photo or moving a propagation to the next stage. Sessions are short and happen in ordinary indoor light.

Longer sessions happen sitting down: going through the collection, reading timelines, writing notes.

Desktop is currently used for development rather than real use, but the desktop layout still has to be good to look at, not merely unbroken.

## Capabilities and Constraints

Built and working:

- Plants, propagations with lineage and promotion, photo timelines, the Today screen, backup and restore, a care log, and medium experiments. [docs/FEATURES.md](docs/FEATURES.md) has the full list.
- English and Danish, picked in Settings, with every text in `.resx` files so more languages can be added.
- An optional account that syncs between devices, collections shared with other people, daily notifications, and share links and public pages.
- Blazor WebAssembly standalone PWA on .NET 10, Bootstrap 5, IndexedDB through a small JavaScript interop layer. The sync API is ASP.NET Core, EF Core, SQL Server and Blob Storage for photos. When someone signs in through Clerk, the app syncs their records, settings and photos with it. It runs on Azure.
- Photos are resized and stored entirely in JavaScript. Image data only crosses into C# for backup and restore, and goes to and from the sync API in JavaScript too.
- Ids are made on the device, deletes are soft, and enums are stored as text so backups stay readable.
- Backup and restore is a ZIP the user exports and imports. Restores merge rather than replace.

Constraints that bind future work:

- The app stays fully usable on the device, offline and without an account, including after any move to a native app. An account only adds sync.
- Free, no ads, no upsell.
- Jargon is a real barrier. Terminology has to work for someone who does not know what propagation means.

Explicitly undecided:

- **More languages.** English and Danish are built. Other languages are meant to come through Hosted Weblate, which isn't set up yet. Avoid choices that make translating painful: no strings baked into fixed-width layout, and room for longer words.
- **Native apps.** An Android app installed outside the paid stores (a signed APK and an own F-Droid repository) is next on the list. How the web app is wrapped for it is decided when that work starts. iOS only if Android goes anywhere, because releasing there costs more. This record stays `web` until that work actually starts.
- **Sharing a plant's progress outward.** The share card, before and after, a time-lapse video, share links to a plant's page and a public page for the collection and for one genus, one tag or what is up for swap are built. Sharing is the intended way the app reaches people.
- **Accessibility.** The everyday screens (Go round, Water plants and Today) must work with a screen reader: one sentence per card, focus moving to the next card after an action, messages announced and staying long enough to reach, and nothing that needs a drag, a long press or a double tap. New screens follow the same.

## Brand Commitments

- The name is Stikling, Danish for "cutting". The Danish name stays even in an English interface.
- Existing assets: the leaf icon and the web manifest in `src/Stikling.Web/wwwroot`.
- Voice is plain and direct, with no marketing language. The README and `docs/FEATURES.md` are the reference for it.

## Evidence on Hand

- A working v1 deployed to GitHub Pages, covering everything listed under Capabilities.
- `docs/FEATURES.md`: a prioritised feature list with effort estimates and the milestone each item shipped in or is aimed at.
- Real use by the developer: an ongoing experiment comparing corm mediums (perlite, sphagnum, LECA and a corm riser), and a current spider mite problem that drives the next feature.
- One first-run observation from showing the app to someone new: they asked what propagation means.
- There are no other users yet, no metrics, no testimonials and no press. Future work must not invent any.

## Product Principles

1. **The cutting is the unit.** Plants exist so cuttings have somewhere to come from. Anything that obscures where a propagation came from is wrong.
2. **First run decides it.** On the web nobody has invested anything. A screen that does not explain itself loses the user in seconds, so empty states and the first few taps carry real weight.
3. **Say it without the jargon.** Someone who has never heard the word propagation has to get through anyway.
4. **The device comes first.** The app is fully usable offline and without an account. An account only adds sync. No feature needs a connection to show what is already on the device.
5. **Sharing is the growth plan.** Making a plant's progress easy to show other people is how this reaches anyone at all.
6. **Simple on top, deep underneath.** The app should do a lot without ever feeling cluttered. The common path is short and has sensible defaults. Extra fields, logs, reminders and settings are there for anyone who wants to go deep, but stay out of the way until they are asked for. A long feature list is fine; a crowded screen is not.
