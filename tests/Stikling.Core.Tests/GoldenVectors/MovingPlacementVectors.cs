using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Moving;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Moving_and_file_writes_include_post_move_placement() => MovingAndFiles.Placement();

    private static partial class MovingAndFiles
    {
        private sealed class Plants(List<object> writes) : Store<Plant>("plants",writes), IPlantRepository
        {
            public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(Rows.TryGetValue(id,out var raw) && Read<Plant>(raw).IsDeleted);
        }
        private sealed class Batches(List<object> writes) : Store<Propagation>("propagations",writes), IPropagationRepository
        {
            public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(Rows.TryGetValue(id,out var raw) && Read<Propagation>(raw).IsDeleted);
        }
        private sealed class History(List<object> writes, Func<Guid>? allocate = null) : Store<TimelineEntry>("timeline",writes), ITimelineRepository
        {
            private int count;
            public Task AddAsync(TimelineEntry row)
            {
                row.Id = allocate?.Invoke() ?? Id(901 + count++);
                row.CreatedBy ??= Id(50);
                return SaveAsync(row);
            }
            public Task UpdateAsync(TimelineEntry row) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid id) => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid,TimelineEntry>> GetLatestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(int count,IReadOnlySet<Guid> subjects,DateTimeOffset since,IReadOnlySet<Guid>? referencePhotoIds=null) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid,DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) => throw new NotSupportedException();
        }
        public static async Task Placement()
        {
            var cases = new List<Case>();
            JsonElement PlantRow(int n = 20, int? place = 1, bool away = false, string state = "Active", bool deleted = false) =>
                Json(new { id = Id(n), NICKNAME = "Leaf", STATUS = state, placeID = place is null ? null : Id(place.Value).ToString().ToUpperInvariant(),
                    livesElsewhere = away, createdAt = Old, updatedAt = Old, deletedAt = deleted ? Old : (DateTimeOffset?)null, future = "plant" });
            JsonElement BatchRow(string stage = "Started", int? place = 1) =>
                Json(new { id = Id(30), nickname = "Cutting", stage, startedOn = Today.AddDays(-6), initialCount = "2", placeId = place is null ? null : Id(place.Value).ToString(),
                    createdAt = Old, updatedAt = Old, future = "batch" });
            var positions = new[] { Room(1), Room(2,left:false), Room(3,2,left:false), Room(4,deleted:true,merged:3),Room(5) };
            async Task Example(string title, (SubjectType type,int id,int room)[] moves,JsonElement[]? plants = null,
                JsonElement[]? batches = null, CollectionRole role = CollectionRole.Editor)
            {
                var writes = new List<object>();
                var p = new Plants(writes);
                var b = new Batches(writes);
                var r = new Rooms(writes);
                foreach (var row in positions) r.Seed(row);
                foreach (var row in plants ?? []) p.Seed(row);
                foreach (var row in batches ?? []) b.Seed(row);
                var service = new MovingService(r,p,b,new History(writes),Time);
                var refused = !HelperSync.MaySend("plants",Json(new { }),new MemberAccess(Id(50),role,false,false));
                var count = 0;
                if (!refused) try { count = await service.PlaceAsync(moves.Select(x => (x.type,Id(x.id),Id(x.room)))); }
                catch (Exception e) when (e is ArgumentException or InvalidOperationException or JsonException) { refused = true; }
                cases.Add(new(title,new { now=Now,person=Id(50),role,rooms=positions,plants=plants ?? [],batches=batches ?? [],
                    moves=moves.Select(x => new { x.type, id=Id(x.id),room=Id(x.room) }) },new { refused,count,writes }));
            }
            var plant = SubjectType.Plant;
            var propagation = SubjectType.Propagation;
            await Example("A plant moves from the former room to a spot.",[(plant,20,3)],[PlantRow()]);
            await Example("A merged target resolves to the live spot.",[(propagation,30,4)],batches:[BatchRow()]);
            await Example("A move from nowhere writes a placement line.",[(plant,20,2)],[PlantRow(place:null)]);
            await Example("An unresolvable old id writes a destination-only line.",[(plant,20,2)],[PlantRow(place:99)]);
            await Example("Saving the current room advances the timestamp but makes no line.",[(plant,20,2)],[PlantRow(place:2)]);
            await Example("An old alias and its target name do not cause a line.",[(plant,20,3)],[PlantRow(place:4)]);
            await Example("Repeated instructions read the previously saved location and tick.",[(plant,20,3),(plant,20,2)],[PlantRow()]);
            await Example("Missing inactive away and deleted subjects are skipped.",[(plant,19,3),(plant,20,3),(plant,21,3),(plant,22,3),(propagation,30,3)],
                [PlantRow(away:true),PlantRow(n:21,state:"Died"),PlantRow(n:22,deleted:true)],[BatchRow("Done")]);
            await Example("Mixed subjects preserve input order.",[(propagation,30,3),(plant,20,2)],[PlantRow()],[BatchRow()]);
            await Example("All destination ids are checked before the first write.",[(plant,20,2),(plant,21,1)],[PlantRow(),PlantRow(n:21)]);
            await Example("A missing target is invalid even for a missing plant.",[(plant,20,99)]);
            await Example("Nothing to place yields no writes.",[]);
            await Example("A helper cannot place a plant.",[(plant,20,3)],[PlantRow()],role:CollectionRole.Helper);
            foreach (var countToken in new[] { "٢", "+2" })
            {
                var row = System.Text.Json.Nodes.JsonNode.Parse(BatchRow().GetRawText())!.AsObject();
                row["initialCount"] = countToken;
                await Example("Placing a batch with a quoted Int32 [" + countToken + "].", [(propagation,30,3)], batches:[Json(row)]);
            }
            Check("moving-placement.json","Post-move placement through MovingService, including real serialized location lines.",cases);
        }
    }
}
