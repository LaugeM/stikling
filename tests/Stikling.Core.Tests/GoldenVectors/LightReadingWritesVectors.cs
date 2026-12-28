using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Readings;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Light_and_reading_writes_match_the_services() => LightReadingExamples.Run();

    private static class LightReadingExamples
    {
        private class World
        {
            public List<object> Writes { get; } = [];
            public int NextId { get; set; }
        }
        private sealed class Lamps(World w) : Store<GrowLight>(w, "growLights"), IGrowLightRepository;
        private sealed class Meters(World w) : Store<PlaceReading>(w, "placeReadings"), IPlaceReadingRepository;
        // Existing records keep fields this version cannot read. New records have the service's complete shape.
        private class Store<T>(World world, string kind) : IRepository<T> where T : Entity
        {
            protected World Active => world;
            private readonly Dictionary<Guid, JsonElement> rows = [];
            public void Seed(JsonElement row) => rows.Add(row.GetProperty("id").GetGuid(), row);
            public Task<IReadOnlyList<T>> GetStoredAsync() => Task.FromResult<IReadOnlyList<T>>([.. rows.Values.Select(Read<T>)]);
            public async Task<IReadOnlyList<T>> GetAllAsync() => [.. (await GetStoredAsync()).Where(r => !r.IsDeleted)];
            public Task<T?> GetWithDeletedAsync(Guid id) => Task.FromResult(rows.TryGetValue(id, out var raw) ? Read<T>(raw) : null);
            public Task<T?> GetAsync(Guid id) =>
                Task.FromResult(rows.TryGetValue(id, out var raw) && Read<T>(raw) is { IsDeleted: false } row ? row : null);

            protected void Capture(T row)
            {
                var after = JsonNode.Parse(Json(row).GetRawText())!.AsObject();
                if (rows.TryGetValue(row.Id, out var old))
                {
                    var before = JsonNode.Parse(Json(Read<T>(old)).GetRawText())!.AsObject();
                    var merged = JsonNode.Parse(old.GetRawText())!.AsObject();
                    foreach (var (key, value) in after)
                    {
                        if (JsonNode.DeepEquals(value, before[key])) continue;
                        // Web reads the last case-insensitive match. Patch that spelling, not a second key.
                        var spellings = merged.Select(p => p.Key)
                            .Where(n => n.Equals(key, StringComparison.OrdinalIgnoreCase)).ToArray();
                        foreach (var stale in spellings.SkipLast(1)) merged.Remove(stale);
                        merged[spellings.LastOrDefault() ?? key] = value?.DeepClone();
                    }
                    after = merged;
                }
                rows[row.Id] = Json(after);
                world.Writes.Add(new { kind, record = after });
            }

            public Task SaveAsync(T row)
            {
                if (row is PlaceReading reading && reading.Validate(RoundDay).Count > 0) throw new InvalidOperationException("Invalid reading");
                if (row.CreatedAt == default) row.CreatedAt = RoundNow;
                row.TouchUpdatedAt(RoundNow);
                Capture(row);
                return Task.CompletedTask;
            }

            public async Task DeleteAsync(Guid id)
            {
                if (await GetAsync(id) is not { } row) return;
                row.TouchUpdatedAt(RoundNow);
                row.DeletedAt = row.UpdatedAt;
                Capture(row);
            }
        }

        private sealed class History(World world) : Store<TimelineEntry>(world, "timeline"), ITimelineRepository
        {
            public Task AddAsync(TimelineEntry row)
            {
                row.Id = Id(901 + Active.NextId++);
                row.CreatedBy ??= RoundPerson;
                return SaveAsync(row);
            }
            public Task UpdateAsync(TimelineEntry row)
            {
                row.TouchUpdatedAt(RoundNow);
                Capture(row);
                return Task.CompletedTask;
            }
            public Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid id) => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(int count, IReadOnlySet<Guid> subjects, DateTimeOffset since, IReadOnlySet<Guid>? referencePhotoIds = null) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) => throw new NotSupportedException();
        }

        public static async Task Run()
        {
            var cases = new List<Case>();
            var past = RoundNow.AddDays(-2);
            var zero = Guid.Empty;
            var room = Id(1); var spot = Id(2); var merged = Id(3); var other = Id(4);
            var lamp = Id(10); var meter = Id(11);
            var defaultLamp = GrowLightService.DefaultIdFor(room);
            JsonElement Lamp(Guid? at, string name = "Old name", Guid? id = null, bool dead = false) =>
                Json(new { id = id ?? lamp, name, placeId = at, hoursPerDay = "7.50", Watts = "100", notes = "keep",
                    createdAt = past, updatedAt = past, deletedAt = dead ? past : (DateTimeOffset?)null, unknown = new { preserve = true } });
            var reading = Json(new { id = meter, PlaceId = room, Day = RoundDay, temperatureC = "12.50", lux = "0010", window = "east", futureField = 99, createdAt = past, updatedAt = past });
            var places = new[]{Json(new { id = room }),Json(new { id = spot, roomId = room }),Json(new { id = merged, deletedAt=past, mergedIntoId=room }),Json(new { id = other })};
            var plants = new[]{Json(new {id=Id(31), placeId=room}),Json(new {id=Id(32),placeId=spot}),Json(new {id=Id(33),placeId=other}),Json(new {id=Id(34),placeId=room,livesElsewhere=true}),
                Json(new {id=Id(35),placeId=spot,pottedWithPlantId=Id(32)}),Json(new{id=Id(36),placeId=room,status="Died"}),Json(new{id=Id(37),placeId=merged})};
            var props = new[]{Json(new {id=Id(41),placeId=spot}),Json(new{id=Id(42),placeId=room,stage="Failed"}),Json(new{id=Id(43),placeId=other})};
            async Task Example(string name, string action, object? fields=null, JsonElement[]? rows=null, Guid? id=null, CollectionRole role=CollectionRole.Editor, JsonElement[]? subjects=null)
            {
                var world = new World();
                var l = new Lamps(world); var m = new Meters(world);
                bool isReading=action.EndsWith("Reading",StringComparison.Ordinal);
                var kind = isReading ? "placeReadings":"growLights";
                rows ??= [];
                foreach(var raw in rows) { if(isReading)m.Seed(raw); else l.Seed(raw); }
                var known = new FakePlaceRepository(); foreach(var raw in places){var p=Read<Place>(raw);known.Places[p.Id]=p;}
                var ps = new FakePlantRepository();
                subjects ??= plants;
                var gs = new FakePropagationRepository(); foreach(var raw in props){var p=Read<Propagation>(raw);gs.Propagations[p.Id]=p;}
                var history = new History(world);
                var ls = new GrowLightService(l,ps,gs,known,history,new FixedTime(RoundNow,RoundOffset));
                var rs = new PlaceReadingService(m,known);
                var key = id ?? (isReading ? meter : lamp);
                var patch = Json(fields ?? new {});
                var old = rows.FirstOrDefault(e=>e.GetProperty("id").GetGuid()==key);
                var form = old.ValueKind==JsonValueKind.Undefined ? new JsonObject {["id"]=key} : JsonNode.Parse(old.GetRawText())!.AsObject();
                foreach (var (k, v) in JsonNode.Parse(patch.GetRawText())!.AsObject())
                {
                    // The form changes the typed property even if a stored row contained two spellings.
                    foreach (var spelling in form.Select(p => p.Key).Where(n => n.Equals(k, StringComparison.OrdinalIgnoreCase)).ToArray())
                        form.Remove(spelling);
                    form[k] = v?.DeepClone();
                }
                bool refused = !HelperSync.MaySend(kind,Json(new {}),new MemberAccess(RoundPerson,role,false,false));
                if(!refused) try {
                    foreach (var raw in subjects) { var plant = Read<Plant>(raw); ps.Plants[plant.Id] = plant; }
                    switch(action) {
                        case "saveLight": await ls.SaveAsync(Read<GrowLight>(Json(form))); break;
                        case "saveReading": await rs.SaveAsync(Read<PlaceReading>(Json(form))); break;
                        case "deleteLight": await ls.DeleteAsync(key); break;
                        case "deleteReading": await rs.DeleteAsync(key); break;
                        case "on": case "off": await ls.SetLitAsync(key,action=="on"); break;
                        default: throw new NotSupportedException(action);
                    }
                } catch(Exception e) when(e is InvalidOperationException or JsonException or FormatException){refused=true;}
                cases.Add(new(name,new {action, id=key, fields=patch, rows, places, plants=subjects, propagations=props, role, now=RoundNow, day=RoundDay, personId=RoundPerson, ids=Enumerable.Range(901,world.NextId).Select(i=>Id(i)).ToArray()},
                    new {refused,writes=world.Writes}));
            }
            await Example("A new detached lamp has complete defaults.","saveLight",new {name="  Bar  ",notes="  "});
            await Example("A room lights active plants and propagations including merged places and spots.","saveLight",new {name=" A ",placeId=room,hoursPerDay=7.5m,watts=1});
            await Example("Changing watts preserves the field spelling and unknown data.","saveLight",new {watts=5000},[Lamp(room)]);
            await Example("An equal quoted wattage and duration remain untouched.","saveLight",new {watts=100,hoursPerDay=7.50m},[Lamp(room)]);
            await Example("Moving from room to spot does not remove light from that spot.","saveLight",new {placeId=spot,name="New"},[Lamp(room)]);
            await Example("Moving out of a spot uses distinct names for old and new histories.","saveLight",new {placeId=other,name="New"},[Lamp(spot)]);
            await Example("A merged place and its current place are the same.","saveLight",new {placeId=room},[Lamp(merged)]);
            await Example("A missing location produces no history.","saveLight",new {name="A",placeId=Id(99)});
            await Example("Clearing a location writes removal history.","saveLight",new {placeId=(Guid?)null},[Lamp(room)]);
            await Example("Removing a stored lamp includes its history.","deleteLight",rows:[Lamp(room)]);
            await Example("A deleted light is not deleted twice.","deleteLight",rows:[Lamp(room,dead:true)]);
            await Example("A missing light has no removal record.","deleteLight");
            await Example("Turning a room on creates the same deterministic id.","on",id:room);
            await Example("Turning an already lit room on writes nothing.","on",rows:[Lamp(room)],id:room);
            await Example("Turning a spot on despite a room lamp adds its own default.","on",rows:[Lamp(room)],id:spot);
            await Example("An old default lamp can become live again.","on",rows:[Lamp(room,id:defaultLamp,dead:true)],id:room);
            await Example("A default lamp currently elsewhere is moved back.","on",rows:[Lamp(other,id:defaultLamp)],id:room);
            await Example("Turning a room off removes every direct lamp and leaves spots alone.","off",rows:[Lamp(room),Lamp(room,"Second",Id(12)),Lamp(spot,"Third",Id(13))],id:room);
            await Example("Switching an empty room off writes nothing.","off",id:room);
            foreach(var watts in new[]{-1,0,5001,5000})
                await Example($"The wattage limit is checked at {watts}.","saveLight",new {name="L",watts});
            foreach(var hours in new[]{-0.5m,0m,0.5m,23.999999999999m,24m,24.5m})
                await Example($"The duration limit is checked at {hours}.","saveLight",new {name="L",hoursPerDay=hours});
            await Example("Whitespace alone is not a light name.","saveLight",new {name=" \t "});
            await Example("A new reading trims text, rounds and keeps local time.","saveReading",new {placeId=room,day=RoundDay,time="09:12:34.1200000",temperatureC=-2.25m,notes="  near leaf ",window="  "});
            await Example("Equal quoted values preserve the wire shape.","saveReading",new {temperatureC=12.5m,lux=10},[reading]);
            await Example("Editing a differently spelled field preserves unknown fields.","saveReading",new {placeId=other,notes="  north  "},[reading]);
            await Example("Removing the only remaining value fails.","saveReading",new {placeId=room,day=RoundDay});
            await Example("A reading needs a place.","saveReading",new {placeId=zero,day=RoundDay,lux=1});
            await Example("Tomorrow is refused.","saveReading",new {placeId=room,day=RoundDay.AddDays(1),lux=1});
            await Example("The minimum date is permitted.","saveReading",new {placeId=room,lux=0});
            foreach(var t in new[]{-50.05m,-50.04m,-1.25m,-0.05m,0.05m,59.95m,60.04m,60.05m})
                await Example($"Temperature {t} is rounded before validation.","saveReading",new {placeId=room,day=RoundDay,temperatureC=t});
            foreach(var n in new[]{-1,0,200000,200001})
                await Example($"The lux limit is checked at {n}.","saveReading",new {placeId=room,day=RoundDay,lux=n});
            foreach(var n in new[]{-1,0,100,101})
                await Example($"Humidity limits are checked at {n}.","saveReading",new {placeId=room,day=RoundDay,humidityPercent=n});
            await Example("A reading is soft deleted.","deleteReading",rows:[reading]);
            await Example("A missing reading is not written.","deleteReading");
            JsonElement Raw(JsonElement row, Action<JsonObject> change)
            {
                var node = JsonNode.Parse(row.GetRawText())!.AsObject();
                change(node);
                return Json(node);
            }
            var mixed = Raw(Lamp(room), o => {o["WATTS"]="30"; o["PLACEID"]=room.ToString().ToUpperInvariant();});
            await Example("Changing watts removes shadowed keys and preserves the mixed-case id.","saveLight",new {watts=42},[mixed]);
            await Example("An unreadable quoted wattage must not be silently deleted.","deleteLight",rows:[Raw(Lamp(room),o=>o["watts"]="wrong")]);
            await Example("A fast clock on a removed lamp advances from its old offset.","deleteLight",
                rows:[Raw(Lamp(null),o=>o["updatedAt"]=RoundNow.AddSeconds(40).ToOffset(TimeSpan.FromHours(-5)))]);
            await Example("Restoring a default lamp advances its clock even when it was ahead.","on",
                rows:[Raw(Lamp(room,id:defaultLamp,dead:true),o=>o["updatedAt"]=RoundNow.AddSeconds(40).ToOffset(TimeSpan.FromHours(-5)))],id:room);
            await Example("A missing measurement with a bad date fails to save.","saveReading",new{placeId=room,day="2026-02-31",lux=1});
            await Example("An explicit null date is not a default date.","saveReading",new{placeId=room,day=(string?)null,lux=1});
            await Example("An abbreviated local time is written with seven fractional digits.","saveReading",new{placeId=room,lux=1,time="17:18:19.1"});
            await Example("Uppercase place and quoted light still mean the same thing.","saveReading",new{lux=10,placeId=room},
                [Raw(reading,o=>{o["LUX"]="10";o["placeId"]=room.ToString().ToUpperInvariant();})]);
            await Example("Changing a reading removes its shadowed lux spelling.","saveReading",new{lux=12},[Raw(reading,o=>o["LUX"]="11")]);
            await Example("An unchanged but unreadable temperature cannot be written back.","saveReading",new {notes="change"},
                [Raw(reading,o=>o["temperatureC"]="warm")]);
            await Example("An unreadable old reading cannot be deleted.","deleteReading",rows:[Raw(reading,o=>o["temperatureC"]="wrong")]);
            await Example("An empty place id has a deterministic on switch just as in the service.","on",id:Guid.Empty);
            foreach(var role in new[]{CollectionRole.Viewer,CollectionRole.Helper})
                foreach(var action in new[]{"saveLight","deleteLight","on","off","saveReading","deleteReading"})
                    await Example($"{role} cannot perform {action}.",action,new{name="Valid",placeId=room,lux=1},role:role);
            // Review regressions: the actual web converters decide which legacy spellings are valid.
            foreach (var time in new[] {"08:00", "8:00:00", "8:0", "08:0", "08:0:1", "08:00:0.1",
                "00:00", "8", "0000", "08:00:", "24:00", "08:60:00", "8:2:3.1234567", "08:00:00.12345678",
                "0.08:00:00", "01:02:03.", "008:03:00", "00:002:00", "8:00 PM", "08:00:00Z"})
            {
                await Example($"The web clock reads '{time}' in a new measurement.", "saveReading",new{placeId=room,lux=1,time});
            }
            foreach (var time in new[] {"08:00", "8:00:00"})
            {
                var oldTime = Raw(reading,o => o["time"]=time);
                await Example($"An unrelated edit retains the stored time '{time}'.","saveReading",new{notes="new"},[oldTime]);
                await Example($"A reading stored at '{time}' can be deleted.","deleteReading",rows:[oldTime]);
            }
            foreach (var value in new[] {"1.00000000000000000000000000001", "1.49999999999999999999999999999",
                "2.34999999999999999999999999995", "-0.049999999999999999999999999999",
                "5e-29","6e-29","1.00000000000000000000000000001e+1", "79228162514264337593543950336"})
            {
                await Example($"The room temperature '{value}' follows System.Decimal.","saveReading",new{placeId=room,temperatureC=value});
                await Example($"The light duration '{value}' follows System.Decimal.","saveLight",new{name="window",hoursPerDay=value});
                await Example($"Removing a reading distinguishes precision from overflow for '{value}'.","deleteReading",rows:[Raw(reading,o=>o["temperatureC"]=value)]);
            }
            foreach (var n in new[]{"2","٢","２","+2","-0"})
            {
                await Example($"Lux checks the integer spelling '{n}'.","saveReading",new{placeId=room,lux=n});
                await Example($"Humidity checks the integer spelling '{n}'.","saveReading",new{placeId=room,humidityPercent=n});
                await Example($"Lamp wattage checks the integer spelling '{n}'.","saveLight",new{name="lamp",watts=n});
            }
            foreach (var present in new[]{ false, true })
            {
                var subject = Json(new { id=Id(81),placeId=room });
                if(present) subject=Raw(subject,o=>o["livesElsewhere"]=null);
                await Example($"Adding a lamp distinguishes absent and null livesElsewhere: present={present}.","saveLight",
                    new{name="lamp",placeId=room},subjects:[subject]);
                await Example($"Removing a lamp distinguishes absent and null livesElsewhere: present={present}.","deleteLight",
                    rows:[Lamp(room)],subjects:[subject]);
            }
            Check("light-reading-writes.json","Synthetic writes from GrowLightService and PlaceReadingService. The caller supplies ids for history entries.",cases);
        }
    }
}
