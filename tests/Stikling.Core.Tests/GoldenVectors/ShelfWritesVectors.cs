using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Leaves;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Shelves;
using Stikling.Core.Stocktake;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Shelf_writes_match_the_leaf_shelf_and_stocktake_services() => ShelfExamples.Run();

    private static class ShelfExamples
    {
        private sealed class World
        {
            public int Next = 701;
            public List<object> Writes { get; } = [];
        }

        // Keep unknown members and the spelling of untouched input. Assign reproducible ids only to
        // new records in these actions: the three services use Entity's random default, not named ids.
        private class Store<T>(World world, string kind) : IRepository<T> where T : Entity
        {
            private readonly Dictionary<Guid, JsonElement> stored = [];
            public void Seed(JsonElement raw) => stored[Read<T>(raw).Id] = raw;
            public Task<IReadOnlyList<T>> GetAllAsync() => Task.FromResult<IReadOnlyList<T>>(
                stored.Values.Select(Read<T>).Where(x => !x.IsDeleted).ToList());
            public Task<T?> GetAsync(Guid id) => Task.FromResult(stored.TryGetValue(id, out var raw) &&
                Read<T>(raw) is { IsDeleted: false } live ? live : null);
            public Task SaveAsync(T item) => Save(item, false, true);
            protected Task Save(T item, bool deleting, bool stampCreation)
            {
                if (!deleting && item switch {
                    PhotoMark m => m.Validate().Count > 0,
                    StocktakeEntry s => s.Validate(Today).Count > 0,
                    Leaf l => l.Validate(Today).Count > 0, _ => false })
                    throw new ArgumentException("Invalid input.");
                var exists = stored.TryGetValue(item.Id, out var raw);
                if (!exists) item.Id = Id(world.Next++);
                if (stampCreation && item.CreatedAt == default) item.CreatedAt = Now;
                item.TouchUpdatedAt(Now);
                if (deleting) item.DeletedAt = item.UpdatedAt;
                var after = Json(item);
                var result = JsonNode.Parse(exists ? raw.GetRawText() : after.GetRawText())!.AsObject();
                if (exists)
                {
                    var before = Json(Read<T>(raw));
                    foreach (var field in after.EnumerateObject())
                    {
                        if (before.TryGetProperty(field.Name, out var old) && JsonElement.DeepEquals(old, field.Value)) continue;
                        var names = result.Select(p => p.Key).Where(k => k.Equals(field.Name, StringComparison.OrdinalIgnoreCase)).ToList();
                        foreach (var name in names.SkipLast(1)) result.Remove(name);
                        result[names.LastOrDefault() ?? field.Name] = JsonNode.Parse(field.Value.GetRawText());
                    }
                }
                stored[item.Id] = Json(result);
                world.Writes.Add(new { kind, record = result });
                return Task.CompletedTask;
            }
            public async Task DeleteAsync(Guid id)
            {
                if (await GetAsync(id) is {} item) await Save(item, true, false);
            }
        }
        private sealed class Leaves(World w) : Store<Leaf>(w, "leaves"), ILeafRepository;
        private sealed class Stock(World w) : Store<StocktakeEntry>(w, "stocktakeEntries"), IStocktakeRepository;
        private sealed class Marks(World w) : Store<PhotoMark>(w, "photoMarks"), IPhotoMarkRepository
        {
            public async Task<IReadOnlyList<PhotoMark>> GetForPhotoAsync(Guid id) =>
                (await GetAllAsync()).Where(m => m.PhotoId == id).ToList();
            public Task<IReadOnlyList<PhotoMark>> GetForSubjectAsync(Guid id) => throw new NotSupportedException();
        }
        private sealed class Entries(World w) : Store<TimelineEntry>(w, "timeline"), ITimelineRepository
        {
            public Task AddAsync(TimelineEntry e) { e.CreatedBy = RoundPerson; return Save(e, false, true); }
            public Task UpdateAsync(TimelineEntry e) => Save(e, false, false);
            public async Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid id) =>
                (await GetAllAsync()).Where(x => x.SubjectId == id).ToList();
            public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(int n, IReadOnlySet<Guid> subjects, DateTimeOffset since, IReadOnlySet<Guid>? ids = null) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset t) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset t) => throw new NotSupportedException();
        }

        public static async Task Run()
        {
            var cases = new List<Case>();
            var subject = Id(101); var photo = Id(102); var leafId = Id(103); var lineId = Id(104);
            var custom = new { word = "keep", nested = new[] {2, 1} };
            var owner = Json(new { id = subject, custom });
            JsonElement Photo(string type = "Place", bool deleted = false) => Json(new { id = photo, subjectType = type,
                subjectId = Id(120), deletedAt = deleted ? Now : (DateTimeOffset?)null, custom });
            JsonElement Leaf(Guid? link, string rating = "Reverted") => Json(new { id = leafId, subjectType = "Plant", subjectId = subject.ToString().ToUpperInvariant(),
                on = Today.AddDays(-2), Rating = rating, note = "before", timelineEntryId = link, custom });
            JsonElement Line(bool hasPhotos = true, bool same = true, bool deleted = false) =>
                Json(new { id = lineId, subjectId = same ? subject : Id(777), kind = "Change", @event = "NewLeaf", text = "old",
                    lines = new[] {new {key="TextLine",args=new[]{new {text="old"}}}}, photoIds = hasPhotos ? new[]{photo} : Array.Empty<Guid>(),
                    deletedAt = deleted ? Now : (DateTimeOffset?)null, custom });
            JsonElement Mark(int n, bool own = true, bool live = true) => Json(new { id = Id(n), PhotoId = own ? photo.ToString().ToUpperInvariant() : Id(99).ToString(),
                subjectType = "Plant", subjectId = subject, x = "0.5000", y = .2, deletedAt = live ? (DateTimeOffset?)null : Now, custom });
            JsonElement Answer(int n, int days = 0, bool own = true, bool live = true, int minutes = -2, string value = "here") =>
                Json(new { id = Id(n), plantId = own ? subject.ToString().ToUpperInvariant() : Id(99).ToString(),
                    on = Today.AddDays(days), Answer = value, updatedAt = Now.AddMinutes(minutes),
                    deletedAt = live ? (DateTimeOffset?)null : Now, custom });

            async Task Example(string name, string action, string type = "Plant", string rating = "Medium", string? note = "  new leaf \t",
                int day = 0, string answer = "NotFound", CollectionRole role = CollectionRole.Editor, bool empty = false,
                JsonElement[]? leaves = null, JsonElement[]? timeline = null, JsonElement[]? photoMarks = null,
                JsonElement[]? stocktakeEntries = null, JsonElement[]? photos = null, JsonElement[]? plants = null,
                JsonElement[]? propagations = null, string x = ".5", string y = ".3", bool withPhotos = true)
            {
                var ctx = new World();
                var lr = new Leaves(ctx); var tr = new Entries(ctx); var mr = new Marks(ctx); var sr = new Stock(ctx);
                var pr = new FakePhotoRepository(); var pl = new FakePlantRepository(); var props = new FakePropagationRepository();
                leaves ??= []; timeline ??= []; photoMarks ??= []; stocktakeEntries ??= [];
                photos ??= []; plants ??= []; propagations ??= [];
                var target = empty ? Guid.Empty : subject;
                var captureIds = withPhotos ? new[] {photo, Id(300)} : [];
                var on = Today.AddDays(day);
                var rejected = false;
                try
                {
                    var kind = action.StartsWith("leaf", StringComparison.Ordinal) ? "leaves" :
                        action.StartsWith("stock", StringComparison.Ordinal) ? "stocktakeEntries" : "photoMarks";
                    if (!HelperSync.MaySend(kind, Json(new {}), new MemberAccess(RoundPerson, role, false, false)))
                        throw new ArgumentException("Read only.");
                    foreach (var r in leaves) lr.Seed(r); foreach (var r in timeline) tr.Seed(r);
                    foreach (var r in photoMarks) mr.Seed(r); foreach (var r in stocktakeEntries) sr.Seed(r);
                    foreach (var r in photos) { var p = Read<Photo>(r); pr.Photos[p.Id] = p; }
                    foreach (var r in plants) { var p = Read<Plant>(r); pl.Plants[p.Id] = p; }
                    foreach (var r in propagations) { var p = Read<Propagation>(r); props.Propagations[p.Id] = p; }
                    var leafService = new LeafService(lr, tr, Time);
                    var shelf = new ShelfService(mr, pr, pl, props, null!);
                    var stock = new StocktakeService(sr, pl, pr, null!, Time);
                    var subjectType = Enum.Parse<SubjectType>(type);
                    switch (action)
                    {
                        case "leafAdd": await leafService.AddAsync(subjectType, target, Enum.Parse<Variegation>(rating), on, note, captureIds); break;
                        case "leafEdit":
                            var l = await lr.GetAsync(leafId) ?? throw new ArgumentException("Missing leaf.");
                            l.On = on; l.Rating = Enum.Parse<Variegation>(rating); l.Note = note; await leafService.EditAsync(l, new(l)); break;
                        case "leafRemove": if (await lr.GetAsync(leafId) is {} leaf) await leafService.RemoveAsync(leaf); break;
                        case "mark": await shelf.MarkAsync(photo, subjectType, target, double.Parse(x, CultureInfo.InvariantCulture), double.Parse(y, CultureInfo.InvariantCulture)); break;
                        case "unmark": await shelf.RemoveMarkAsync(Id(501)); break;
                        case "unmarkPhoto": await shelf.RemoveMarksOfPhotoAsync(photo); break;
                        case "stockRecord": await stock.RecordAsync(target, Enum.Parse<StocktakeAnswer>(answer)); break;
                        case "stockClear": await stock.ClearTodayAsync(target); break;
                    }
                }
                catch (Exception e) when (e is ArgumentException or JsonException or InvalidOperationException) { rejected = true; }
                cases.Add(new Case(name, new { action, type, rating, note, day = on, answer, role = role.ToString(), subject = target,
                    photo, leafId, markId = Id(501), captureIds, x, y, now = Now, person = RoundPerson, leaves, timeline, photoMarks,
                    stocktakeEntries, photos, plants, propagations, ids = new[] {Id(701),Id(702)} }, new { rejected, writes = ctx.Writes }));
            }

            foreach (var rate in Enum.GetNames<Variegation>())
                await Example("A leaf with " + rate + " variegation writes its history first.", "leafAdd", rating: rate, timeline: [Line()]);
            await Example("A cutting yesterday keeps a free note and no photos.", "leafAdd", type: "Propagation", day: -1, withPhotos: false);
            await Example("A note of Unicode spaces is empty.", "leafAdd", note: "\u0085\u00a0");
            await Example("A future day cannot write a leaf or its line.", "leafAdd", day: 1);
            await Example("The subject id cannot be empty.", "leafAdd", empty:true);
            await Example("A helper cannot log leaves.", "leafAdd", role:CollectionRole.Helper);
            await Example("Editing keeps pictures and unrecognised details on the history.", "leafEdit", leaves:[Leaf(lineId)], timeline:[Line()]);
            await Example("Editing a leaf with a stale link does not create a replacement.", "leafEdit", leaves:[Leaf(lineId)], timeline:[Line(same:false)]);
            await Example("A future edit is rejected before changing the linked entry.", "leafEdit", day:1, leaves:[Leaf(lineId)], timeline:[Line()]);
            await Example("An unlinked leaf can be edited.", "leafEdit", leaves:[Leaf(null)]);
            await Example("Editing a leaf makes its line a leaf again after another device left it as a photo entry.", "leafEdit", leaves:[Leaf(lineId)], timeline:[
                Json(new { id = lineId, subjectId = subject, kind = "Photo", @event = (string?)null, text = (string?)null,
                    lines = (object?)null, photoIds = new[] { photo }, custom })]);
            await Example("Removing a leaf keeps the photos as a plain history entry.", "leafRemove", leaves:[Leaf(lineId)], timeline:[Line()]);
            await Example("Removing a leaf without photos also deletes its history.", "leafRemove", leaves:[Leaf(lineId)], timeline:[Line(false)]);
            await Example("When a link points to another subject the service deletes by id.", "leafRemove", leaves:[Leaf(lineId)], timeline:[Line(same:false)]);
            await Example("An already deleted history row is ignored.", "leafRemove", leaves:[Leaf(lineId)], timeline:[Line(deleted:true)]);
            await Example("An unlinked leaf needs only its own tombstone.", "leafRemove", leaves:[Leaf(null)]);
            await Example("A place photo accepts a plant and rounds midpoint to even.", "mark", photos:[Photo()], plants:[owner], x:".12345",y:".23455");
            await Example("Outside coordinates are clamped for a cutting.", "mark", type:"Propagation", photos:[Photo()], propagations:[owner], x:"-2",y:"3");
            await Example("Nonfinite coordinates are centred.", "mark", photos:[Photo()], plants:[owner], x:"NaN",y:"Infinity");
            await Example("A missing photo cannot be marked.", "mark", plants:[owner]);
            await Example("A deleted place photo cannot be marked.", "mark", photos:[Photo(deleted:true)], plants:[owner]);
            await Example("A plant photo is not a shelf photo.", "mark", photos:[Photo("Plant")], plants:[owner]);
            await Example("A missing plant cannot be marked.", "mark", photos:[Photo()]);
            await Example("A pot cannot be marked.", "mark", type:"Pot", photos:[Photo()]);
            await Example("Removing one mark keeps raw decimal spelling.", "unmark", photoMarks:[Mark(501)]);
            await Example("Removing a missing mark does nothing.", "unmark");
            await Example("Removing all marks only affects live marks on this photo.", "unmarkPhoto", photoMarks:[Mark(501),Mark(502,false),Mark(503),Mark(504,live:false)]);
            await Example("A viewer cannot remove the marks.", "unmarkPhoto", role:CollectionRole.Viewer, photoMarks:[Mark(501)]);
            await Example("Recording a plant with no prior record creates today's answer.", "stockRecord", stocktakeEntries:[Answer(501,-1)]);
            await Example("The newest answer and then the higher id wins.", "stockRecord", stocktakeEntries:[Answer(503),Answer(502),Answer(504,minutes:-3),Answer(506,own:false),Answer(507,live:false)]);
            await Example("A noncanonical answer name is unknown to the nullable converter.", "stockRecord", answer:"Here", stocktakeEntries:[Answer(501)]);
            await Example("A future answer spelling can be replaced.", "stockRecord", stocktakeEntries:[Answer(501,value:"Future")]);
            await Example("All answers for this plant today are removed, none for yesterday.", "stockClear", stocktakeEntries:[Answer(501),Answer(502,-1),Answer(503),Answer(504,own:false),Answer(505,live:false)]);
            await Example("Clearing a plant without an answer does nothing.", "stockClear", stocktakeEntries:[Answer(501,-1)]);
            await Example("The empty plant is not a valid new stocktake entry.", "stockRecord", empty:true);
            await Example("A viewer cannot record a stocktake.", "stockRecord", role:CollectionRole.Viewer);
            await Example("A recognised numeric answer string is retained when it does not change.", "stockRecord",
                answer:"NotFound", stocktakeEntries:[Answer(501,value:"1")]);
            await Example("A duplicate answer field uses the last matching member.", "stockRecord", stocktakeEntries:[
                Json(new Dictionary<string,object?> { ["id"] = Id(501), ["plantId"] = subject, ["on"] = Today, ["ANSWER"] = "Here", ["answer"] = "LabelLost", ["custom"] = custom })]);
            await Example("A quoted numeric shelf type is read by the strict enum converter.", "mark", photos:[Photo("4")], plants:[owner]);
            await Example("A malformed stored subject cannot make a shelf mark.", "mark", photos:[Photo("not an enum")], plants:[owner]);
            await Example("An unreadable mark stops the whole photo removal.", "unmarkPhoto", photoMarks:[
                Mark(501), Json(new {id = Id(505), photoId = "not-a-guid", x = ".5", custom })]);
            await Example("An unreadable answer day prevents a partial clear.", "stockClear", stocktakeEntries:[
                Answer(501), Json(new { id = Id(502), plantId = subject, on = "2026-02-31", custom })]);
            await Example("An unreadable history photo list rejects a leaf edit.", "leafEdit", leaves:[Leaf(lineId)], timeline:[
                Json(new { id = lineId, subjectId = subject, photoIds = 5, custom })]);
            await Example("A strict history kind cannot contain an unknown name.", "leafRemove", leaves:[Leaf(lineId)], timeline:[
                Json(new { id = lineId, subjectId = subject, kind = "FutureHistory", custom })]);
            await Example("An unknown nullable leaf rating may be replaced by an edit.", "leafEdit", leaves:[Leaf(null, "NewRating")]);
            JsonElement With(JsonElement row, string field, object? value)
            {
                var obj = JsonNode.Parse(row.GetRawText())!.AsObject();
                obj[field] = JsonNode.Parse(Json(value).GetRawText());
                return Json(obj);
            }
            foreach (var token in new[] {"2f", "0x1.0p0", " 0.5 ", "0.5000", "+0.5", ".5", "5.", "00.03", "1e-2", "2e"})
            {
                await Example($"Removing one mark reads the quoted x '{token}' like Core.", "unmark",
                    photoMarks:[With(Mark(501), "x", token)]);
                await Example($"Removing a group reads the second mark's quoted y '{token}' like Core.", "unmarkPhoto",
                    photoMarks:[Mark(501), With(Mark(502), "y", token)]);
            }
            foreach (var (field, value) in new (string,object?)[] {
                ("TakenAt", "not-a-date"), ("TakenAt", "2024-01-15T12:00:00Z"),
                ("width", "900"), ("height", " 100 "), ("subjectId", null), ("isReference", "false"),
                ("frame", new { x = "2f", y = .2, zoom = 1 }), ("description", new { unexpected = true }) })
                await Example($"A shelf photo must decode {field}={Json(value)} before allocating a mark.", "mark",
                    photos:[With(Photo(), field, value)], plants:[owner]);
            await Example("A plant with an unreadable boolean cannot be marked.", "mark", photos:[Photo()], plants:[With(owner,"eatsIt","no")]);
            await Example("An unreadable plant origin cannot be used for a mark.", "mark", photos:[Photo()], plants:[With(owner,"origin","LaterKind")]);
            await Example("An unknown numeric plant origin is still readable.", "mark", photos:[Photo()], plants:[With(owner,"origin",145)]);
            await Example("A cutting with an unreadable creation date cannot be marked.", "mark", type:"Propagation",
                photos:[Photo()], propagations:[With(owner,"startedOn","later")]);
            await Example("An explicit null required stocktake plant id is not a missing value.", "stockClear",
                stocktakeEntries:[With(Answer(501), "plantId", null)]);
            await Example("An explicit null required mark subject id is not a missing value.", "unmark",
                photoMarks:[With(Mark(501), "subjectId", null)]);
            await Example("An explicit null required leaf subject id cannot be deleted.", "leafRemove",
                leaves:[With(Leaf(null), "subjectId", null)]);
            Check("shelf-writes.json", "Synthetic leaf logs, shelf photo marks and stocktake answers. Compare each raw record in service order.", cases);
        }
    }
}
