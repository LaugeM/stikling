using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Files;
using Stikling.Core.Models;
using Stikling.Core.Moving;
using Stikling.Core.People;
using Stikling.Core.Rooms;
using Stikling.Core.Sync;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Moving_and_file_writes_match_the_services() => MovingAndFiles.Examples();

    private static partial class MovingAndFiles
    {
        private class Store<T>(string kind, List<object> writes) where T : Entity
        {
            protected readonly Dictionary<Guid, JsonElement> Rows = [];
            public void Seed(JsonElement raw) => Rows.Add(raw.GetProperty("id").GetGuid(), raw);
            public Task<IReadOnlyList<T>> GetAllAsync() => Task.FromResult<IReadOnlyList<T>>([.. Rows.Values.Select(Read<T>).Where(r => !r.IsDeleted)]);
            public Task<T?> GetAsync(Guid id) => Task.FromResult(Rows.TryGetValue(id, out var raw) && Read<T>(raw) is { IsDeleted: false } r ? r : null);
            public async Task DeleteAsync(Guid id)
            {
                if (await GetAsync(id) is not { } r) return;
                TouchUpdated(r);
                r.DeletedAt = r.UpdatedAt;
                Capture(r);
            }
            public virtual Task SaveAsync(T r)
            {
                var errors = r switch { AttachedFile f => f.Validate(), Place p => p.Validate(), Plant p => p.Validate(Today), Propagation p => p.Validate(Today), TimelineEntry => Array.Empty<string>(), _ => throw new InvalidOperationException() };
                if (errors.Count != 0) throw new InvalidOperationException(errors[0]);
                if (r.CreatedAt == default) r.CreatedAt = Now;
                TouchUpdated(r);
                Capture(r);
                return Task.CompletedTask;
            }
            private void TouchUpdated(T r)
            {
                r.TouchUpdatedAt(Now);
                var fromWeb = r.UpdatedAt;
                if (!Rows.TryGetValue(r.Id, out var raw) || !raw.TryGetProperty("updatedAt", out var exact) ||
                    exact.ValueKind != JsonValueKind.String || !exact.TryGetDateTimeOffset(out var fromSync))
                    return;
                // The raw writer must not move either of the two known clocks backwards through small skew.
                // Apply the very same Core clock correction to each before choosing the greater candidate.
                r.UpdatedAt = fromSync;
                r.TouchUpdatedAt(Now);
                if (r.UpdatedAt <= fromWeb) r.UpdatedAt = fromWeb;
            }
            private void Capture(T r)
            {
                var output = JsonNode.Parse(Json(r).GetRawText())!.AsObject();
                if (Rows.TryGetValue(r.Id, out var old))
                {
                    var before = JsonNode.Parse(Json(Read<T>(old)).GetRawText())!.AsObject();
                    var preserved = JsonNode.Parse(old.GetRawText())!.AsObject();
                    foreach (var (key, value) in output)
                    {
                        if (PreserveSyncStamp(preserved, key, before[key], value)) continue;
                        if (JsonNode.DeepEquals(value, before[key])) continue;
                        var names = preserved.Select(p => p.Key).Where(n => n.Equals(key, StringComparison.OrdinalIgnoreCase)).ToArray();
                        foreach (var duplicate in names.SkipLast(1)) preserved.Remove(duplicate);
                        preserved[names.LastOrDefault() ?? key] = value?.DeepClone();
                    }
                    output = preserved;
                }
                Rows[r.Id] = Json(output);
                Assert.True(RecordStamp.TryRead(Rows[r.Id], out var stamp));
                Assert.Equal(r.UpdatedAt, stamp.UpdatedAt);
                Assert.Equal(r.DeletedAt, stamp.DeletedAt);
                if (RecordStamp.TryRead(old, out var previous) && previous.UpdatedAt <= Now.AddMinutes(5))
                    Assert.True(SyncRules.Replaces(stamp, Rows[r.Id].GetRawText(), previous, old.GetRawText()));
                writes.Add(new { kind, record = output });
            }
        }
        private sealed class Files(List<object> writes) : Store<AttachedFile>("files", writes), IFileRepository;
        private sealed class Rooms(List<object> writes, Func<Guid>? allocate = null) : Store<Place>("places", writes), IPlaceRepository
        {
            public override Task SaveAsync(Place place)
            {
                if (allocate is not null && !Rows.ContainsKey(place.Id) && place.CreatedAt == default) place.Id = allocate();
                return base.SaveAsync(place);
            }
            public Task<Places> GetPlacesAsync() => Task.FromResult(new Places(Rows.Values.Select(Read<Place>).Where(p => !p.IsDeleted || p.MergedIntoId.HasValue)));
        }
        private static readonly DateTimeOffset Old = Now.AddDays(-2);
        private static JsonElement File(int n, bool deleted = false, int owner = 80, string type = "Plant") =>
            Json(new { id = Id(n), subjectId = Id(owner).ToString().ToUpperInvariant(), subjectType = type, NAME = "Paper", size = "2",
                contentType = "application/pdf", createdAt = Old, updatedAt = Old, deletedAt = deleted ? Old : (DateTimeOffset?)null, future = new { ok = true } });
        private static JsonElement Room(int n, int? parent = null, bool left = true, bool deleted = false, int? merged = null) =>
            Json(new { id = Id(n), name = "Place " + n, roomId = parent.HasValue ? Id(parent.Value).ToString().ToUpperInvariant() : null,
                LEFTON = left ? Today.AddDays(-4) : (DateOnly?)null, mergedIntoId = merged.HasValue ? Id(merged.Value) : (Guid?)null,
                createdAt = Old, updatedAt = Old, deletedAt = deleted ? Old : (DateTimeOffset?)null, future = new { keep = true } });

        public static async Task Examples()
        {
            var cases = new List<Case>();
            async Task Example(string title, string action, JsonElement[] input, int n = 1, string? name = "Paper", long size = 10,
                FileSubject type = FileSubject.Plant, Guid? owner = null, CollectionRole role = CollectionRole.Editor)
            {
                var writes = new List<object>();
                var files = new Files(writes);
                var rooms = new Rooms(writes);
                var kind = action == "useAgain" ? "places" : "files";
                foreach (var row in input) { if (kind == "files") files.Seed(row); else rooms.Seed(row); }
                var fs = new FileService(files, Time);
                var moving = new MovingService(rooms, new FakePlantRepository(), new FakePropagationRepository(), new FakeTimelineRepository(), Time);
                var subject = owner ?? Id(80);
                var refused = !HelperSync.MaySend(kind, Json(new { }), new MemberAccess(Id(50), role, false, false));
                bool? renamed = null;
                if (!refused) try
                {
                    switch (action)
                    {
                        case "add": await fs.AddAsync(type, subject, Id(n), name!, "application/pdf", size); break;
                        case "rename": renamed = await fs.RenameAsync(Id(n), name); break;
                        case "delete": await fs.DeleteAsync(Id(n)); break;
                        case "useAgain": await moving.UseAgainAsync(Id(n)); break;
                        default: throw new NotSupportedException();
                    }
                }
                catch (Exception e) when (e is ArgumentException or InvalidOperationException or JsonException) { refused = true; }
                cases.Add(new(title, new { action, rows = input, id = Id(n), name, size, type, subjectId = subject, role, person = Id(50), now = Now },
                    new { refused, renamed, writes }));
            }
            await Example("Add to a plant that has an older attachment.", "add", [File(2)], name:"  label.pdf  ");
            await Example("Add blank name to a propagation.", "add", [], name:" \u0085 ", type:FileSubject.Propagation);
            await Example("Add a long name to an order.", "add", [], name:new string('a',199) + " bbb", type:FileSubject.Order);
            await Example("The twentieth file fits.", "add", [.. Enumerable.Range(10,19).Select(i => File(i))]);
            await Example("The twenty-first file cannot fit.", "add", [.. Enumerable.Range(10,20).Select(i => File(i))]);
            await Example("Other subjects and deleted files do not consume slots.", "add", [.. Enumerable.Range(10,19).Select(i => File(i)),File(40,true),File(41,owner:90),File(42,type:"Order")]);
            await Example("A missing subject is invalid.", "add", [], owner:Guid.Empty);
            await Example("Negative file size is invalid.", "add", [], size:-1);
            await Example("New metadata with the same id replaces old values.", "add", [File(1,true)], name:"Replacement");
            await Example("Rename retains unknown fields and quoted size.", "rename", [File(1)], name:"  Label  ");
            await Example("An unchanged trimmed name succeeds without saving.", "rename", [File(1)], name:" Paper ");
            await Example("A missing name is rejected without saving.", "rename", [File(1)], name:null);
            await Example("A long name is rejected rather than cut.", "rename", [File(1)], name:new string('z',201));
            await Example("A missing file cannot be renamed.", "rename", []);
            await Example("A deleted file cannot be renamed.", "rename", [File(1,true)]);
            await Example("Delete keeps the previous metadata.", "delete", [File(1)]);
            await Example("An absent file is not written.", "delete", []);
            await Example("Deleting twice is a no-op.", "delete", [File(1,true)]);
            await Example("Restore only marked spots then the room.", "useAgain", [Room(1), Room(4,1), Room(2,1), Room(3,1,false), Room(5)]);
            await Example("The chosen spot leads to its room.", "useAgain", [Room(1),Room(2,1)], n:2);
            await Example("A merged room resolves to its survivor.", "useAgain", [Room(1,deleted:true,merged:3),Room(2,1),Room(3)]);
            await Example("A room already in use causes no writes.", "useAgain", [Room(1,left:false)]);
            await Example("Missing and deleted rooms cannot be restored.", "useAgain", [Room(1,deleted:true)]);
            var shadow = JsonNode.Parse(File(1).GetRawText())!.AsObject();
            shadow["NaMe"] = "Second";
            shadow["SIZE"] = "9223372036854775807";
            await Example("The last spelling of the name wins and a long quoted size survives.", "rename", [Json(shadow)], name:"Third");
            await Example("Rename to the last stored name skips the write.", "rename", [Json(shadow)], name:"Second");
            await Example("A UTF-16 cut through a surrogate pair is visible in serialized metadata.", "add", [], name:new string('q',199) + "🌿ending");
            var invalid = JsonNode.Parse(File(1).GetRawText())!.AsObject();
            invalid["subjectId"] = null;
            await Example("An unreadable subject must not count as empty capacity.", "add", [Json(invalid)],n:2);
            var offset = JsonNode.Parse(Room(1).GetRawText())!.AsObject();
            offset["UPDATEDAT"] = JsonNode.Parse(Json(Now.AddTicks(3).ToOffset(TimeSpan.FromHours(2))).GetRawText());
            await Example("Room edits use the last timestamp spelling and retain the prior offset.", "useAgain", [Json(offset)]);
            var liveAgain = JsonNode.Parse(File(1, deleted: true).GetRawText())!.AsObject();
            liveAgain["DeletedAt"] = null;
            await Example("Renaming a live attachment cannot give sync the shadowed deletion.", "rename", [Json(liveAgain)], name: "New");
            var reversed = JsonNode.Parse(Room(1).GetRawText())!.AsObject();
            reversed.Remove("updatedAt");
            reversed["UPDATEDAT"] = JsonNode.Parse(Json(Old).GetRawText());
            reversed["updatedAt"] = JsonNode.Parse(Json(Now.AddTicks(7)).GetRawText());
            await Example("The exact timestamp can also be the last spelling.", "useAgain", [Json(reversed)]);
            var alias = JsonNode.Parse(File(1).GetRawText())!.AsObject();
            alias.Remove("updatedAt");
            alias.Remove("deletedAt");
            alias["UpdatedAt"] = JsonNode.Parse(Json(Old).GetRawText());
            alias["DeletedAt"] = null;
            await Example("Deleting supplies the sync stamps even when only older spellings existed.", "delete", [Json(alias)]);
            var deleted = JsonNode.Parse(File(1).GetRawText())!.AsObject();
            deleted["updatedAT"] = JsonNode.Parse(Json(Now.AddTicks(3)).GetRawText());
            deleted["DeletedAt"] = null;
            await Example("Deleting preserves both spellings of each stamp.", "delete", [Json(deleted)]);
            JsonElement ConflictingClock(DateTimeOffset exact, DateTimeOffset last)
            {
                var node = JsonNode.Parse(File(1).GetRawText())!.AsObject();
                node["updatedAt"] = JsonSerializer.SerializeToNode(exact);
                node["UpdatedAt"] = JsonSerializer.SerializeToNode(last);
                return Json(node);
            }
            var close = Now.AddSeconds(5);
            var far = Now.AddDays(5);
            await Example("A rename advances past a newer exact sync clock.", "rename",
                [ConflictingClock(close, Old)], name: "New");
            await Example("A rename advances past a newer web clock.", "rename",
                [ConflictingClock(Old, close)], name: "New");
            await Example("A wildly advanced web clock cannot hide the newer usable sync clock.", "rename",
                [ConflictingClock(close, far)], name: "New");
            await Example("A widely advanced sync clock does not drag the deletion timestamp forward.", "delete",
                [ConflictingClock(far, close)]);
            await Example("Two badly advanced clocks can be corrected.", "rename",
                [ConflictingClock(far, far)], name: "New");
            static JsonElement RoomField(string key, JsonNode? value)
            {
                var node = JsonNode.Parse(Room(1).GetRawText())!.AsObject();
                node[key] = value;
                return Json(node);
            }
            await Example("A null outdoors flag makes the old room unreadable.", "useAgain", [RoomField("outdoors", null)]);
            await Example("A quoted frost-free flag is not a boolean.", "useAgain", [RoomField("frostFree", "true")]);
            await Example("A future unknown room flag may be null and survives reopening.", "useAgain", [RoomField("futureFlag", null)]);
            await Example("A real false outdoors flag is readable.", "useAgain", [RoomField("outdoors", false)]);
            foreach (var rawSize in new[] { "٢", "２", "+5", "0005", " 5", "5 ", "9223372036854775808" })
            {
                var node = JsonNode.Parse(File(1).GetRawText())!.AsObject();
                node["size"] = rawSize;
                await Example("Renaming metadata with a quoted Int64 [" + rawSize + "].", "rename", [Json(node)], name:"New");
            }
            foreach (var role in new[] { CollectionRole.Helper, CollectionRole.Viewer })
            foreach (var action in new[] { "add", "rename", "delete", "useAgain" })
                await Example(role + " access for " + action, action, action == "useAgain" ? [Room(1)] : [File(1)], role:role);
            Check("moving-and-files.json", "Synthetic file metadata writes and reopening rooms from the C# services.", cases);
        }
    }
}
