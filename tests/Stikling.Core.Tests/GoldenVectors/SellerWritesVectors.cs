using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Sellers;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Seller_writes_match_the_records_saved_by_the_service() => SellerWritesSupport.Run();

    private static class SellerWritesSupport
    {
        private static readonly DateTimeOffset Before = RoundNow.AddDays(-5);

        // These repositories capture each write in service order. On an edit only the typed
        // fields which changed are applied to the original row, including its unknown fields.
        private class Store<T>(string kind, JsonElement[] input, List<object> writes,
            Func<T, IReadOnlyList<string>> validate) : IRepository<T> where T : Entity
        {
            private readonly Dictionary<Guid, JsonElement> rows = input.ToDictionary(r => r.GetProperty("id").GetGuid());
            protected IEnumerable<T> All() => rows.OrderBy(r => r.Key).Select(r => Read<T>(r.Value));
            public Task<IReadOnlyList<T>> GetAllAsync() => Task.FromResult<IReadOnlyList<T>>(All().Where(e => !e.IsDeleted).ToList());
            public Task<T?> GetAsync(Guid id) => Task.FromResult(All().FirstOrDefault(e => e.Id == id && !e.IsDeleted));
            public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(All().Any(e => e.Id == id && e.IsDeleted));

            public virtual Task SaveAsync(T e)
            {
                if (validate(e).Count != 0) throw new InvalidOperationException("The record is invalid.");
                if (e.CreatedAt == default) e.CreatedAt = RoundNow;
                e.TouchUpdatedAt(RoundNow);
                Capture(e);
                return Task.CompletedTask;
            }
            public async Task DeleteAsync(Guid id)
            {
                if (await GetAsync(id) is not { } e) return;
                e.TouchUpdatedAt(RoundNow);
                e.DeletedAt = e.UpdatedAt;
                Capture(e);
            }
            protected void Capture(T e)
            {
                var after = Json(e);
                if (rows.TryGetValue(e.Id, out var raw))
                {
                    var before = Json(Read<T>(raw));
                    var merged = JsonNode.Parse(raw.GetRawText())!.AsObject();
                    foreach (var p in after.EnumerateObject())
                        if (!before.TryGetProperty(p.Name, out var old) || !JsonElement.DeepEquals(old, p.Value))
                            merged[p.Name] = JsonNode.Parse(p.Value.GetRawText());
                    after = JsonSerializer.SerializeToElement(merged);
                }
                rows[e.Id] = after;
                writes.Add(new { kind, record = after });
            }
        }

        private sealed class Sellers(JsonElement[] rows, List<object> writes, Guid? replacement)
            : Store<Seller>("sellers", rows, writes, s => s.Validate()), ISellerRepository
        {
            public Task<bool> AddAdoptedAsync(Seller item)
            {
                Capture(item);
                return Task.FromResult(true);
            }

            public Task<SellerList> GetSellersAsync() => Task.FromResult(new SellerList(All()));
            public override Task SaveAsync(Seller seller)
            {
                // In the collision case only, stand in for the Guid.NewGuid() Core calls.
                if (replacement is { } id && seller.CreatedAt == default)
                {
                    Assert.NotEqual(SellerName.IdFor(seller.Name), seller.Id);
                    seller.Id = id;
                }
                return base.SaveAsync(seller);
            }
        }
        private sealed class Plants(JsonElement[] rows, List<object> writes)
            : Store<Plant>("plants", rows, writes, p => p.Validate(RoundDay)), IPlantRepository;
        private sealed class Batches(JsonElement[] rows, List<object> writes)
            : Store<Propagation>("propagations", rows, writes, p => p.Validate(RoundDay)), IPropagationRepository;

        private static JsonElement Seller(Guid id, string name, Guid? into = null, bool deleted = false, string? kind = null) =>
            Json(new { id, name, kind = kind ?? "Shop", notes = "Retained note", mergedIntoId = into,
                createdAt = Before, updatedAt = Before, deletedAt = deleted ? Before : (DateTimeOffset?)null,
                futureSeller = new { preserve = true } });
        private static JsonElement Subject(int n, string? source, Guid? sellerId = null, string? origin = null,
            bool valid = true, bool deleted = false) =>
            Json(new { id = Id(n), nickname = valid ? "Sprout" : "", source, sellerId, origin = origin ?? "Purchased",
                createdAt = Before, updatedAt = Before, deletedAt = deleted ? Before : (DateTimeOffset?)null,
                futureSubject = new[] { "red", "blue" } });

        public static async Task Run()
        {
            var cases = new List<Case>();
            async Task Example(string title, string action, JsonElement[] sellers, JsonElement[]? plants = null,
                JsonElement[]? propagations = null, Guid? id = null, Guid? intoId = null, string? text = null,
                SellerKind kind = SellerKind.Other, string? notes = null, CollectionRole role = CollectionRole.Editor,
                Guid? newId = null, bool blankStandIn = false)
            {
                plants ??= [];
                propagations ??= [];
                var writes = new List<object>();
                var service = new SellerService(new Sellers(sellers, writes, newId), new Plants(plants, writes),
                    new Batches(propagations, writes));
                bool refused = !HelperSync.MaySend("sellers", Json(new { }), new MemberAccess(RoundPerson, role, false, false));
                var failedAfterDelete = false;
                object? result = null;
                if (!refused)
                    try
                    {
                        switch (action)
                        {
                            case "choose":
                                var choice = await service.ChooseAsync(text, kind, id);
                                result = new { SellerId = choice.New?.Id ?? choice.SellerId, choice.Source };
                                break;
                            case "update": await service.UpdateAsync(id!.Value, text, kind, notes); break;
                            case "merge": await service.MergeAsync(id!.Value, intoId!.Value); break;
                            case "delete": await service.DeleteAsync(id!.Value); break;
                            case "adopt": result = await service.AdoptSourcesAsync(); break;
                            default: throw new NotSupportedException(action);
                        }
                    }
                    catch (ArgumentException) { refused = true; }
                    catch (InvalidOperationException) when (blankStandIn)
                    {
                        // The service has already persisted the deletion; only its invalid stand-in fails.
                        failedAfterDelete = true;
                        Assert.Single(writes);
                    }
                Assert.Equal(blankStandIn, failedAfterDelete);
                cases.Add(new(title, new { action, now = RoundNow, role = role.ToString(), personId = RoundPerson, id,
                    intoId, text, kind = kind.ToString(), notes, newId, stored = new { sellers, plants, propagations } },
                    failedAfterDelete ? (object)new { refused, result, writes, invalidStandInAfterDeletion = true }
                        : new { refused, result, writes }));
            }

            var a = Id(101);
            var b = Id(102);
            var c = Id(103);
            var oldId = SellerName.IdFor("Old nursery");
            var lakeId = SellerName.IdFor("Lake");
            await Example("A seller with no name can be deleted without creating a replacement.", "delete", [Seller(a, "")], id:a, blankStandIn:true);
            await Example("Whitespace is not a replacement name.", "delete", [Seller(a, "   ")], id:a, blankStandIn:true);
            var baseline = new[] { Seller(a, "Lake"), Seller(b, "City"), Seller(c, "Former", a, deleted: true) };
            JsonElement[] linked = [Subject(212, "Lake"), Subject(211, "stale", c), Subject(213, "else", b),
                Subject(214, "invalid old plant", a, valid: false), Subject(215, "deleted", a, deleted: true)];
            JsonElement[] props = [Subject(221, "LaKe"), Subject(222, "stale", a), Subject(223, "ignored", a, valid: false)];
            await Example("Blank text clears the choice without a write.", "choose", baseline, text: "\u0085\t ");
            await Example("An existing name is returned with its original spelling.", "choose", baseline, text: " LAKE ");
            await Example("A merged current seller takes precedence over another live seller with that name.", "choose",
                [Seller(a, "City"), Seller(b, "CITY"), Seller(c, "Old", b, deleted: true)], id: c, text: "city");
            await Example("A new seller has a stable id and collapsed spaces.", "choose", baseline, text: "  Ådal\u00a0  Vest  ", kind: SellerKind.OnlineShop);
            await Example("The name id uses invariant lower case even for dotted I and Greek sigma.", "choose", baseline, text: "İSTANBUL ΟΣ");
            await Example("A deleted name id gives the new seller a fresh id.", "choose", [Seller(lakeId,"Lake",deleted:true)], text:"Lake", newId:Id(199));
            await Example("The notes are trimmed without rewriting an unknown seller kind.", "update", [Seller(a,"Lake",kind:"FutureShop")], id:a, text:"Lake", notes:"  new  note  ");
            await Example("Renaming changes id links and text links and skips invalid records.", "update", baseline, linked, props, a, text:"  New\tLake ", kind:SellerKind.Person);
            JsonElement Field(int n, string key, string json)
            {
                var raw = JsonNode.Parse(Subject(n, "Lake", a).GetRawText())!.AsObject();
                raw[key] = JsonNode.Parse(json);
                return JsonSerializer.SerializeToElement(raw);
            }
            await Example("Renaming keeps the stored spelling of case-insensitive plant enums.", "update", baseline,
                [Subject(250, "Lake", a, "gift"), Field(251, "medium", "\"lEcA\"")], id:a, text:"New Lake");
            await Example("Merging preserves numeric enum values on the original raw plants.", "merge", baseline,
                [Field(252, "origin", "3"), Field(253, "status", "2"), Field(254, "origin", "101")], id:a, intoId:b);
            await Example("Deletion skips temperatures just beyond either bound but keeps exact boundary values.", "delete", baseline,
                [Field(255, "lowestTemperature", "40.0000000000000000001"), Field(256, "lowestTemperature", "-60.0000000000000000001"),
                 Field(257, "lowestTemperature", "4e1"), Field(258, "lowestTemperature", "-60")], id:a);
            await Example("Renaming skips oversized corms without losing the rest of the writes.", "update", baseline,
                [Subject(259, "Lake", a)], [Field(260, "cormSizeMm", "200.000000000000000001"), Field(261, "cormSizeMm", "200")],
                id:a, text:"New Lake");
            await Example("Decimal underflow and midpoint rounding are decided by the stored decimal.", "merge", baseline,
                [Field(262, "pricePaid", "-5e-29"), Field(263, "pricePaid", "-6e-29")],
                [Field(264, "cormSizeMm", "5e-29"), Field(265, "cormSizeMm", "6e-29")], id:a, intoId:b);
            await Example("A blank new name is refused.", "update", baseline, id:a, text:" \n ");
            await Example("A merged seller cannot be edited by its old id.", "update", baseline, id:c, text:"City");
            await Example("A merge moves linked records before saving and deleting the source seller.", "merge", baseline, linked, props, a, b);
            await Example("A legacy name follows the stable id of a renamed seller.", "merge",
                [Seller(oldId, "Renamed"), Seller(b,"City")], [Subject(225,"Old nursery")], id:oldId, intoId:b);
            await Example("A seller cannot be merged into itself.", "merge", baseline, id:a, intoId:a);
            await Example("A missing target is refused.", "merge", baseline, id:a, intoId:Id(999));
            await Example("Deletion clears explicit links and keeps source text and a deleted stand-in.", "delete", baseline, linked, props, a);
            await Example("Deletion does not add a stand-in if the stable id is already in use.", "delete",
                [Seller(a, "Lake"), Seller(lakeId, "Other", deleted:true)], linked, props, a);
            await Example("Deleting an old merged id does nothing.", "delete", baseline, id:c);
            await Example("Adoption creates unique sellers in plant then propagation order.", "adopt",
                [Seller(oldId,"Renamed"), Seller(lakeId,"Lake",deleted:true)],
                [Subject(234,"City"), Subject(232,"  friend  ",null, "Gift"),
                 Subject(231,"Lake"), Subject(233,"old nursery"), Subject(235,"ignored",b), Subject(236,"Inactive",deleted:true)],
                [Subject(240,"FRIEND"), Subject(241,"  local\u0085 event")]);
            await Example("Adopting twice leaves an already represented source alone.", "adopt", [Seller(lakeId,"Lake")], [Subject(232," lake ")]);
            foreach (var action in new[] { "choose", "update", "merge", "delete", "adopt" })
                foreach (var role in new[] { CollectionRole.Helper, CollectionRole.Viewer })
                    await Example($"A {role} cannot run the {action} write.", action, baseline, linked, props, a, b, "New", role:role);
            Check("seller-writes.json", "Synthetic seller choices, edits, transfers, deletions and source adoption through SellerService. Check the result and every write in order, preserving unknown fields.", cases);
        }
    }
}
