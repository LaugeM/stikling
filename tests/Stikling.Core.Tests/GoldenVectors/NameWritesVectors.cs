using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.Plants;
using Stikling.Core.Settings;
using Stikling.Core.Tidy;
using Stikling.Core.Today;
using Stikling.Core.SoilMixes;
using Stikling.Core.Products;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Name_writes_match_the_changes_made_by_the_services() => NameWrites.Run();

    private static class NameWrites
    {
        private static Guid Target => Id(1);
        private static Guid Fresh => Id(2);
        private static JsonElement Row(Guid id, object values)
        {
            var node = JsonSerializer.SerializeToNode(values)!.AsObject();
            node["id"] = id.ToString();
            node["future"] = new JsonObject { ["keep"] = 42 };
            return JsonSerializer.SerializeToElement(node);
        }

        // Capture the real service writes at the repository boundary, including the repository clock.
        private class Store<T>(string kind, List<object> writes, bool replaceRandom = false) where T : Entity
        {
            public Dictionary<Guid, JsonElement> Stored { get; } = [];
            public void Seed(JsonElement row) => Stored[row.GetProperty("id").GetGuid()] = row;
            public Task<IReadOnlyList<T>> GetAllAsync() => Task.FromResult<IReadOnlyList<T>>(
                Stored.Values.Select(Read<T>).Where(r => !r.IsDeleted).ToList());
            public Task<T?> GetAsync(Guid id) => Task.FromResult(Stored.TryGetValue(id, out var raw) &&
                Read<T>(raw) is { IsDeleted: false } row ? row : null);
            public Task SaveAsync(T row)
            {
                if (row is SavedView v && v.Validate().Count != 0) throw new InvalidOperationException();
                if (replaceRandom && !Stored.ContainsKey(row.Id)) row.Id = Fresh;
                if (row.CreatedAt == default) row.CreatedAt = Now;
                row.TouchUpdatedAt(Now);
                Capture(row);
                return Task.CompletedTask;
            }
            public async Task DeleteAsync(Guid id)
            {
                if (await GetAsync(id) is not { } row) return;
                row.TouchUpdatedAt(Now);
                row.DeletedAt = row.UpdatedAt;
                Capture(row);
            }
            private void Capture(T row)
            {
                var after = JsonNode.Parse(Json(row).GetRawText())!.AsObject();
                if (Stored.TryGetValue(row.Id, out var old))
                {
                    var before = JsonNode.Parse(Json(Read<T>(old)).GetRawText())!.AsObject();
                    var merged = JsonNode.Parse(old.GetRawText())!.AsObject();
                    foreach (var (key, value) in after)
                    {
                        if (JsonNode.DeepEquals(before[key], value)) continue;
                        var keys = merged.Select(p => p.Key).Where(k => k.Equals(key,StringComparison.OrdinalIgnoreCase)).ToList();
                        foreach (var shadow in keys.SkipLast(1)) merged.Remove(shadow);
                        merged[keys.LastOrDefault() ?? key] = value?.DeepClone();
                    }
                    after = merged;
                }
                Stored[row.Id] = JsonSerializer.SerializeToElement(after);
                writes.Add(new { kind, record = after });
            }
        }
        private sealed class Views(List<object> w) : Store<SavedView>("savedViews", w, true), ISavedViewRepository;
        private sealed class Notes(List<object> w) : Store<NameNote>("nameNotes", w), INameNoteRepository
        {
            public Task<IReadOnlyList<NameNote>> GetStoredAsync() => Task.FromResult<IReadOnlyList<NameNote>>(Stored.Values.Select(Read<NameNote>).ToList());
        }
        private sealed class Checks(List<object> w) : Store<NameCheck>("nameChecks", w, true), INameCheckRepository;
        private sealed class PutOffs(List<object> w) : Store<PutOff>("putOffs", w), IPutOffRepository;
        private sealed class Products(List<object> w) : Store<Product>("products", w), IProductRepository;
        private sealed class Mixes(List<object> w) : Store<SoilMix>("soilMixes", w), ISoilMixRepository;

        public static async Task Run()
        {
            var cases = new List<Case>();
            async Task One(string title, string op, object args, params (string kind,JsonElement row)[] seeds)
            {
                var data = Json(args);
                string? S(string k) => data.TryGetProperty(k, out var v) ? v.GetString() : null;
                var writes = new List<object>();
                var v = new Views(writes); var n = new Notes(writes); var c = new Checks(writes);
                var p = new FakePlantRepository(); var ph = new FakePhotoRepository(); var pr = new FakePropagationRepository();
                var capturedPlants = new Store<Plant>("plants",writes);
                var put = new PutOffs(writes); var products = new Products(writes); var mixes = new Mixes(writes);
                var supply = new FakeSupplyRepository(); var logs = new FakeCareLogRepository(); var feeds = new FakeFeedRepository();
                var plogs = new FakePropagationCareLogRepository();
                var dict = new PlantNameData { Genera = [new GenusNames {Name="Sansevieria", Now="Dracaena",
                    Synonyms=new Dictionary<string,string>{{"snake", "Dracaena trifasciata"}}}] };
                var names = new NameNoteService(n,new PlantNameService(new FakePlantNameSource(dict),p,pr,
                    new SettingsService(new FakeSettingsRepository()),new FakeDeviceLanguages("en-GB")));
                var views = new SavedViewService(v);
                var tidy = new TidyService(p,pr,ph,new FakePlaceRepository(),products,logs,plogs,feeds,supply,mixes,put,
                    new FakeSoilBatchRepository(),new FakeFeedMixingRepository(),v,new FakeCareIntervalRepository());
                bool refused = false; bool? result = null;
                CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(S("lang") ?? "en-GB");
                try
                {
                    foreach (var (kind, row) in seeds)
                    {
                        var key = row.GetProperty("id").GetGuid();
                        switch (kind)
                        {
                            case "plants": p.Plants[key] = Read<Plant>(row); capturedPlants.Seed(row); break;
                            case "careLogs": logs.Logs.Add(Read<CareLog>(row)); break;
                            case "propagationCareLogs": plogs.Logs.Add(Read<PropagationCareLog>(row)); break;
                            case "feeds": feeds.Feeds[key] = Read<Feed>(row); break;
                            case "photos": ph.Photos[key] = Read<Photo>(row); break;
                            case "savedViews": v.Seed(row); break;
                            case "nameNotes": n.Seed(row); break;
                            case "putOffs": put.Seed(row); break;
                            case "products": products.Seed(row); break;
                            case "soilMixes": mixes.Seed(row); break;
                            case "supplies": supply.Supplies[key] = Read<Supply>(row); break;
                            case "propagations": pr.Propagations[key] = Read<Propagation>(row); break;
                            default: throw new Exception(kind);
                        }
                    }
                    switch(op)
                    {
                        case "saveView": await views.SaveAsync(S("name")!, Read<PlantListFilters>(data.GetProperty("filters")), S("sort"),S("layout"),S("columns"),S("tableSort")); break;
                        case "deleteView": await views.DeleteAsync(Target); break;
                        case "note": await names.SaveAsync(Enum.Parse<NameLevel>(S("level")!),S("genus"),S("species"),S("cultivar"),S("text"));break;
                        case "check": await new NameCheckService(c,p,ph,Time).AppendAsync(Target,DateOnly.ParseExact(S("day")!,"yyyy-MM-dd"),S("how"),S("photo") is {} f ? Guid.Parse(f) : null); break;
                        case "notSame": await tidy.NotTheSameAsync(Fresh,Target); break;
                        case "removeProduct": result=await tidy.RemoveProductAsync(Target); break;
                        case "removeTag":
                            result=await tidy.RemoveTagAsync(S("tag")!);
                            foreach(var plant in p.Plants.Values)
                                if(!Read<Plant>(capturedPlants.Stored[plant.Id]).Tags.SequenceEqual(plant.Tags))
                                    await capturedPlants.SaveAsync(plant);
                            break;
                        case "removeMix": result=await tidy.RemoveMixAsync(Target);break;
                        default: throw new Exception(op);
                    }
                }
                catch (JsonException) { refused = true; } // A typed source row could not be loaded.
                catch (InvalidOperationException) { refused = true; }
                finally { CultureInfo.CurrentCulture = CultureInfo.InvariantCulture; }
                cases.Add(new(title,new {op, args=data, now=Now, target=Target, fresh=Fresh, rows=seeds.Select(x=>new{x.kind, record=x.row}).ToArray()}, new{ refused, result, writes }));
            }
            var empty=new {};
            var date=Now.AddDays(-2);
            var view=Row(Target,new {NAME="Aal",filters="q=old",layout="Grid",updatedAt=Now});
            await One("A new named view stores its ordered escaped filters","saveView",new{name=" Frost ",filters=new{ search="  blå & + ", genus=" Hoya ", noGenus=true,tags=new[]{"XX","  Rare  Plant ","xx"},picks=new[]{new {fieldId=(Guid?)null,value="a+b"},new {fieldId=(Guid?)Target,value="A:B"}},quarantine=true}, layout="Table",columns="Name",tableSort="Color"});
            await One("A Danish name matches its double-a spelling","saveView",new{name=" Ål ",lang="da-DK",filters=empty},("savedViews",view));
            await One("An English name does not match double-a","saveView",new{name="Ål",filters=empty},("savedViews",view));
            await One("Case shadows and untouched defaults are preserved","saveView",new{name=" OLD ",filters=empty},("savedViews",Row(Target,new Dictionary<string,string>{{"name","shadow"},{"NaMe","Old"},{"unknownNumber","2.50"}})));
            await One("A missing filter property is not added by saving defaults","saveView",new{name="Aal",filters=empty},("savedViews",Row(Target,new{name="Aal"})));
            await One("A blank view refuses to save","saveView",new{name="   ",filters=empty},("savedViews",view));
            await One("Deleting preserves unknown fields","deleteView",empty,("savedViews",view));
            await One("Deleting a missing view writes nothing","deleteView",empty);
            await One("A removed name makes a fresh view","saveView",new{name="Aal",filters=empty},("savedViews",Row(Target,new{name="Aal",deletedAt=date})));
            foreach(var kind in new[]{"Genus","Species","Cultivar"})
                await One("A note gets a stable id for "+kind,"note",new{ level=kind, genus=" Sansevieria ",species="snake",cultivar=" ’Moon-Light’ ",text="  green  "});
            var nid=NameNote.IdFor(NameLevel.Genus,"hoya");
            foreach(var pair in new[]{("unchanged","hello"),("remove","  "),("edit","edited")})
                await One("A live note can "+pair.Item1,"note",new{level="Genus",genus="HOYA",text=pair.Item2},("nameNotes",Row(nid,new{level="Genus",key="hoya",TEXT="hello",updatedAt=Now})));
            await One("The old numeric level retains its wire representation","note",new{level="Genus",genus="hoya",text="changed"},("nameNotes",Row(nid,new{level=0,key="hoya",text="old"})));
            await One("The default note level is not materialized","note",new{level="Genus",genus="hoya",text="changed"},("nameNotes",Row(nid,new{key="hoya",text="old"})));
            await One("A removed note is restored","note",new{level="Genus",genus="hoya",text="hello"},("nameNotes",Row(nid,new{level="Genus",key="hoya",text="deleted",deletedAt=date})));
            await One("An absent blank note is left absent","note",new{level="Genus",genus="hoya",text=""});
            await One("A missing species cannot have a note","note",new{level="Species",genus="hoya",text="hi"});
            await One("Long notes are refused","note",new{level="Genus",genus="hoya",text=new string('x',2001)});
            var photo=Id(3);
            foreach(var q in new[]{"Cf","Aff","Sp","Unknown","Future"})
                await One("A name check with qualifier "+q,"check",new{day="2026-10-31",how=" SELLERTAG ",photo=photo.ToString()},("plants",Row(Target,new{ NAMEQUALIFIER=q})),("photos",Row(photo,new{subjectType="Plant",subjectId=Target.ToString().ToUpperInvariant()})));
            foreach(var pair in new[]{("ref","2026-11-01"),("future","2026-11-02"),("default","0001-01-01"),("foreign","2026-11-01"),("otherkind","2026-11-01"),("deleted","2026-11-01")})
                await One("A check with "+pair.Item1,"check",new{ day=pair.Item2,how="unexpected",photo=photo.ToString()},("plants",Row(Target,new{nameQualifier="Sp"})),("photos",Row(photo,new{subjectType=pair.Item1=="otherkind"?"Pot":"Plant",subjectId=pair.Item1=="foreign"?Fresh:Target,isReference=pair.Item1=="ref",deletedAt=pair.Item1=="deleted"?(DateTimeOffset?)date:null})));
            await One("A missing plant cannot be checked","check",new{day="2026-11-01"});
            var key=TidyChecks.SameKey(Target,Fresh); var pid=PutOff.IdFor(key);
            await One("Two ids mark a fixed pair permanently","notSame",empty);
            await One("An existing put-off keeps its other fields","notSame",empty,("putOffs",Row(pid,new{key,until="2027-01-01"})));
            await One("A tombstoned pair is restored with the fixed id","notSame",empty,("putOffs",Row(pid,new{key,until="2027-01-01",createdAt=date,updatedAt=Now.AddMinutes(1),deletedAt=date})));
            foreach(var op in new[]{"removeMix","removeProduct"})
            {
                var kind=op=="removeMix"?"soilMixes":"products";
                await One("An absent record returns false for "+op,op,empty);
                await One("A deleted record returns false for "+op,op,empty,(kind,Row(Target,new{deletedAt=date})));
                await One("An unused record can be removed for "+op,op,empty,(kind,Row(Target,new{name="Demo"})));
                var reference=op=="removeMix"?("propagations",Row(Fresh,new{soilMixId=Target.ToString().ToUpperInvariant()})):("supplies",Row(Fresh,new{productId=Target.ToString().ToUpperInvariant()}));
                await One("A fresh reference prevents "+op,op,empty,(kind,Row(Target,new{name="Demo"})),reference);
            }
            foreach(var kind in new[]{"careLogs","propagationCareLogs","feeds"})
            {
                var ds = new[]{new { productId=Target.ToString().ToUpperInvariant() }};
                await One("A live product dose is respected on "+kind,"removeProduct",empty,("products",Row(Target,new{name="Demo"})),(kind,Row(Fresh,new { products=ds })));
                await One("A deleted product dose is ignored on "+kind,"removeProduct",empty,("products",Row(Target,new{name="Demo"})),(kind,Row(Fresh,new { products=ds,deletedAt=date })));
            }
            await One("A live plant still needs its mix","removeMix",empty,("soilMixes",Row(Target,empty)),("plants",Row(Fresh,new{soilMixId=Target})));
            await One("A tag in use cannot be removed elsewhere","removeTag",new{tag="Blue leaf"},("plants",Row(Target,new{nickname="House",tags=new[]{"Blue  leaf"}})),("plants",Row(Fresh,new{nickname="Gone",livesElsewhere=true,tags=new[]{"blue leaf"}})));
            await One("Two departed plants drop the same tag but keep unrelated fields","removeTag",new{tag=" Blue  LEAF "},("plants",Row(Target,new{nickname="First",status="Sold",tags=new[]{"Blue leaf","green  tips","Green tips"}})),("plants",Row(Fresh,new{nickname="Second",status="Died",tags=new[]{"blue leaf"}})));
            await One("A tag stays while a plant that lives elsewhere has it","removeTag",new{tag="Blue leaf"},("plants",Row(Target,new{nickname="Gone",status="Sold",tags=new[]{"Blue leaf"}})),("plants",Row(Fresh,new{nickname="Away",livesElsewhere=true,tags=new[]{"blue leaf"}})));
            await One("A tag stays while a plant that is potted in with another has it","removeTag",new{tag="Blue leaf"},("plants",Row(Target,new{nickname="Gone",status="Sold",tags=new[]{"Blue leaf"}})),("plants",Row(Fresh,new{nickname="Away",pottedWithPlantId=Target,tags=new[]{"blue leaf"}})));
            await One("A tag that nobody has is already gone","removeTag",new{tag="untouched"},("plants",Row(Target,new{nickname="fern",tags=new[]{"Rare"}})));
            var checkArgs = new { day = "2026-10-30", photo = photo.ToString() };
            var candidate = ("plants", Row(Target, new { nameQualifier = "Cf", futureField = "leave intact" }));
            var goodPhoto = ("photos", Row(photo, new { subjectId = Target, takenAt = Now }));
            await One("A selected photo with an unreadable date cannot be evidence", "check", checkArgs, candidate,
                ("photos", Row(photo, new { subjectId = Target, TaKeNAt = "not-a-date" })));
            await One("A plant with an unreadable price cannot be checked", "check", checkArgs,
                ("plants", Row(Target, new { nameQualifier = "Cf", PrIcEPaid = "not-money" })), goodPhoto);
            await One("A valid selected photo and a quoted price allow the check despite a future field", "check", checkArgs,
                ("plants", Row(Target, new { nameQualifier = "Cf", PrIcEPaid = "2.50", futureField = new { price = "unknown" } })), goodPhoto);
            foreach (var kind in new[] { "careLogs", "propagationCareLogs", "feeds" })
            {
                foreach (var amount in new[] { "not-money", "2.50" })
                {
                    var doses = new[] { new { productId = (Guid?)null, AmoUnT = amount, futureDose = new { x = 1 } } };
                    await One($"Reading {kind} with dose amount {amount} before deleting an unused product", "removeProduct", empty,
                        ("products", Row(Target, new { name = "Demo" })), (kind, Row(Fresh, new { products = doses })));
                }
            }
            Check("name-writes.json","Names, saved views and tidy actions from the C# services.",cases);
        }
    }
}
