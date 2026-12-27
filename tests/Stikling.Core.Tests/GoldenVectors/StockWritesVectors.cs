using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Pots;
using Stikling.Core.Products;
using Stikling.Core.Stock;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Stock_writes_match_the_records_the_service_saves() => StockWritesSupport.Run();

    private static class StockWritesSupport
    {
        private static readonly DateTimeOffset Before = RoundNow.AddDays(-4);
        private static readonly Guid S = Id(101), E = Id(102), I = Id(103), P = Id(104), ProductId = Id(105), Source = Id(106);
        private sealed record Options(string? Text = null, string? Kind = null, decimal? Amount = null,
            decimal? Price = null, Guid? SellerId = null, DateOnly? Day = null, bool RaisePot = false,
            bool Linked = false, int? KeepsMonths = null, bool Empty = false, bool Edit = false);

        private abstract class Repo<T>(string kind, World world) : IRepository<T> where T : Entity
        {
            private readonly Dictionary<Guid, JsonElement> rows = [];
            public void Seed(JsonElement row) => rows.Add(row.GetProperty("id").GetGuid(), row);
            public Task<IReadOnlyList<T>> GetAllAsync() => Task.FromResult<IReadOnlyList<T>>(
                rows.Values.Select(Read<T>).Where(x => !x.IsDeleted).ToList());
            public Task<T?> GetAsync(Guid id) => Task.FromResult(rows.TryGetValue(id, out var r) &&
                Read<T>(r) is { IsDeleted: false } value ? value : null);

            public Task SaveAsync(T value)
            {
                var errors = value switch
                {
                    Supply s => s.Validate(), SupplyEntry e => e.Validate(), ShoppingItem i => i.Validate(),
                    Pot p => p.Validate(), _ => throw new InvalidOperationException("This record is read only.")
                };
                if (errors.Count != 0) throw new InvalidOperationException(string.Join(" ", errors));
                // The service chooses random ids for new lines and entries. Fix them at the repository boundary.
                if (!rows.ContainsKey(value.Id) && value is SupplyEntry or ShoppingItem) value.Id = Id(500 + world.NewIds.Count);
                if (!rows.ContainsKey(value.Id) && (value is not Supply supply || supply.ProductId is null))
                    world.NewIds.Add(value.Id);
                if (value.CreatedAt == default) value.CreatedAt = RoundNow;
                value.TouchUpdatedAt(RoundNow);
                Capture(value);
                return Task.CompletedTask;
            }

            public async Task DeleteAsync(Guid id)
            {
                if (await GetAsync(id) is not { } value) return;
                value.TouchUpdatedAt(RoundNow);
                value.DeletedAt = value.UpdatedAt;
                Capture(value);
            }

            private void Capture(T value)
            {
                var after = Json(value);
                JsonElement record = after;
                if (rows.TryGetValue(value.Id, out var row))
                {
                    var before = Json(Read<T>(row));
                    var merged = JsonNode.Parse(row.GetRawText())!.AsObject();
                    foreach (var prop in after.EnumerateObject())
                        if (!before.TryGetProperty(prop.Name, out var old) || !JsonElement.DeepEquals(old, prop.Value))
                        {
                            // A changed property gets the canonical web spelling. Do not leave a later
                            // case variant that would win on the next case-insensitive deserialization.
                            foreach (var alt in merged.Select(p => p.Key).Where(k => k != prop.Name &&
                                string.Equals(k, prop.Name, StringComparison.OrdinalIgnoreCase)).ToList())
                                merged.Remove(alt);
                            merged[prop.Name] = JsonNode.Parse(prop.Value.GetRawText());
                        }
                    record = Json(merged);
                }
                rows[value.Id] = record;
                world.Writes.Add(new { kind, record });
            }
        }

        private sealed class Supplies(World w) : Repo<Supply>("supplies", w), ISupplyRepository;
        private sealed class Entries(World w) : Repo<SupplyEntry>("supplyEntries", w), ISupplyEntryRepository;
        private sealed class Items(World w) : Repo<ShoppingItem>("shoppingItems", w), IShoppingItemRepository;
        private sealed class Products(World w) : Repo<Product>("products", w), IProductRepository;
        private sealed class Pots(World w) : Repo<Pot>("pots", w), IPotRepository
        {
            public Task<bool> AddAdoptedAsync(Pot item) => throw new NotSupportedException();

            public Task<ContainerList> GetContainersAsync() => throw new NotSupportedException();
        }
        private sealed class World
        {
            public List<object> Writes { get; } = [];
            public List<Guid> NewIds { get; } = [];
        }

        public static async Task Run()
        {
            var cases = new List<Case>();
            var future = new { next = new[] { 4, 9 } };
            var supply = Json(new { id = S, name = "LECA", kind = "Mixing", unit = "Pieces", future, updatedAt = Before });
            var product = Json(new { id = ProductId, name = "  Feed A  ", future });
            var linked = Json(new { id = Supply.IdForProduct(ProductId), productId = ProductId, name = "old", future, createdAt = Before, updatedAt = Before });
            var gone = Json(new { id = Supply.IdForProduct(ProductId), deletedAt = Before, future, createdAt = Before, updatedAt = Before });
            var entry = Json(new { id = E, supplyId = S, kind = "Bought", amount = 2m, at = Before.ToOffset(TimeSpan.FromHours(-2)), future, updatedAt = Before });
            var otherEntry = Json(new { id = Id(204), supplyId = Id(205), kind = "FutureKind", future });
            var used = Json(new { id = Id(206), supplyId = S, usedForId = Source, kind = "Used", future, updatedAt = Before });
            var removed = Json(new { id = Id(207), supplyId = S, usedForId = Source, deletedAt = Before, future });
            var pot = Json(new { id = P, name = "Nursery", topCm = 12.5m, owned = 3, future, updatedAt = Before });
            var item = Json(new { id = I, text = "Pot", potId = P, future, updatedAt = Before });
            var bought = Json(new { id = I, text = "Pot", amount = 2.5m, potId = P, boughtAt = Before, future, updatedAt = Before });

            async Task Add(string name, string action, Options? options = null, JsonElement[]? supplies = null,
                JsonElement[]? entries = null, JsonElement[]? items = null, JsonElement[]? pots = null,
                JsonElement[]? products = null, CollectionRole role = CollectionRole.Editor)
            {
                var opt = options ?? new();
                var w = new World();
                var ss = new Supplies(w); var es = new Entries(w); var ii = new Items(w);
                var pp = new Pots(w); var pr = new Products(w);
                foreach (var x in supplies ?? []) ss.Seed(x);
                foreach (var x in entries ?? []) es.Seed(x);
                foreach (var x in items ?? []) ii.Seed(x);
                foreach (var x in pots ?? []) pp.Seed(x);
                foreach (var x in products ?? []) pr.Seed(x);
                var clock = new FixedTime(RoundNow, TimeSpan.FromHours(1));
                var service = new StockService(ss, es, ii, pr, pp, clock);
                var details = new BoughtDetails(opt.Day ?? RoundDay, opt.Amount, opt.Price, opt.SellerId, opt.RaisePot);
                var kind = action switch
                {
                    "save" or "deleteSupply" or "low" => "supplies",
                    "mark" or "undo" or "entryBought" or "takeOff" or "return" => "supplyEntries", _ => "shoppingItems"
                };
                var refused = !HelperSync.MaySend(kind, Json(new { }), new MemberAccess(RoundPerson, role, false, false));
                var chosen = await pp.GetAsync(P);
                if (!refused)
                    try
                    {
                        switch (action)
                        {
                            case "save":
                                var draft = opt.Edit ? (await ss.GetAsync(opt.Linked ? Supply.IdForProduct(ProductId) : S))! : new Supply { Id = Id(501) };
                                draft.Name = opt.Text; draft.Notes = "  from test  "; draft.KeepsMonths = opt.KeepsMonths;
                                if (!opt.Edit) { draft.Kind = SupplyKind.Mixing; draft.Unit = SupplyUnit.Pieces; }
                                if (opt.Linked) draft.ProductId = ProductId;
                                await service.SaveSupplyAsync(draft); break;
                            case "deleteSupply": await service.DeleteSupplyAsync(S); break;
                            case "mark":
                                await service.MarkAsync(S, Enum.Parse<SupplyEntryKind>(opt.Kind!), opt.Amount, opt.Price, opt.SellerId, clock.GetLocalNow()); break;
                            case "undo": await service.UndoAsync(E); break;
                            case "entryBought":
                                if (await es.GetAsync(E) is { } entry) refused = !(await service.UpdateBoughtAsync(entry, details, new(entry))).Saved; break;
                            case "low": await service.RunningLowForProductAsync((await pr.GetAsync(ProductId))!); break;
                            case "addLine": await service.AddLineAsync(opt.Text); break;
                            case "addPot": await service.AddPotAsync(chosen!); break;
                            case "tick": await service.TickAsync((await ii.GetAsync(I))!); break;
                            case "untick": await service.UntickAsync((await ii.GetAsync(I))!); break;
                            case "itemBought":
                                var line = (await ii.GetAsync(I))!; refused = !(await service.UpdateBoughtAsync(line, details, new(line))).Saved; break;
                            case "deleteLine": await service.DeleteLineAsync(I); break;
                            case "return": await service.ReturnAsync(Source); break;
                            case "takeOff":
                                TakeoffLine Line(decimal? n) => new(S, "LECA", "mixing", n, SupplyUnit.Pieces);
                                await service.TakeOffAsync(Source, opt.Empty ? [] : [Line(1.25m), Line(null), Line(0), Line(-2), Line(3)], opt.Day); break;
                            default: throw new ArgumentOutOfRangeException(nameof(action));
                        }
                    }
                    catch (InvalidOperationException) { refused = true; }
                    catch (JsonException) { refused = true; }
                cases.Add(new Case(name, new { action, options = opt, role = role.ToString(), now = RoundNow,
                    zone = "+01:00", personId = RoundPerson, supplyId = S, entryId = E, itemId = I, potId = P,
                    productId = ProductId, sourceId = Source, familyName = chosen?.FamilyName, newIds = w.NewIds,
                    stored = new { supplies = supplies ?? [], supplyEntries = entries ?? [], shoppingItems = items ?? [],
                        pots = pots ?? [], products = products ?? [] } }, new { refused, writes = w.Writes }));
            }

            await Add("A new loose supply has its name and notes trimmed.", "save", new(Text:"  LECA  ", KeepsMonths:12), supplies:[supply]);
            await Add("Editing preserves an unknown field on a supply.", "save", new(Text:" Pebbles ", Edit:true), supplies:[supply]);
            await Add("A supply without a name is refused.", "save", new(Text:" "));
            await Add("A supply with a shelf life over ten years is refused.", "save", new(Text:"Lava", KeepsMonths:121));
            await Add("A product chooses the id, kind and name.", "save", new(Text:"fallback", Linked:true), products:[product]);
            await Add("A missing product leaves the fallback name.", "save", new(Text:" fallback ", Linked:true));
            await Add("A linked supply keeps its unknown fields when renamed.", "save", new(Text:"fallback", Linked:true, Edit:true), supplies:[linked], products:[product]);
            await Add("Deleting a supply removes only its live entries before the supply.", "deleteSupply", supplies:[supply], entries:[otherEntry, entry, removed, used]);
            await Add("Deleting a missing supply still removes its entries.", "deleteSupply", entries:[entry]);
            foreach (var k in Enum.GetNames<SupplyEntryKind>())
                await Add($"A {k} entry only keeps the relevant purchase details.", "mark", new(Kind:k, Amount:2.75m, Price:13.99m, SellerId:Id(43)), supplies:[supply]);
            await Add("A negative price for a purchase is refused.", "mark", new(Kind:"Bought", Price:-1));
            await Add("Undo soft deletes an entry ahead of the clock.", "undo", entries:[Json(new { id=E, kind="FutureEntry", future, updatedAt=RoundNow.AddSeconds(1) })]);
            await Add("A skewed local stamp keeps its original offset when undo advances one tick.", "undo", entries:[Json(new { id=E, future, updatedAt=RoundNow.AddSeconds(4).ToOffset(TimeSpan.FromHours(-5)) })]);
            await Add("Undo of a missing entry does nothing.", "undo");
            await Add("The purchase details keep a moment on the same local day.", "entryBought",
                new(Day:DateOnly.FromDateTime(Before.DateTime), Amount:4, Price:20, SellerId:Id(43)), entries:[entry]);
            await Add("The purchase details can move to noon of another day.", "entryBought", new(Day:RoundDay.AddDays(-2)), entries:[entry]);
            await Add("Updating a missing purchase does nothing.", "entryBought");
            await Add("Running low creates the product supply first.", "low", products:[product]);
            await Add("Running low reuses a live product supply.", "low", supplies:[linked], products:[product]);
            await Add("Running low brings a deleted product supply back.", "low", supplies:[gone], products:[product]);
            await Add("Text on a new shopping line is trimmed.", "addLine", new(Text:"  Perlite  "), items:[item]);
            await Add("Empty text adds no shopping line.", "addLine", new(Text:"  "));
            await Add("A pot on an open line is not added again.", "addPot", items:[item], pots:[pot]);
            await Add("A pot on a bought line can be added again.", "addPot", items:[bought], pots:[pot]);
            await Add("An unnamed pot uses its generated family and rounded centimetres.", "addPot", pots:[Json(new { id=P, material="Ceramic", group="Outer", colour="White", topCm=12.345m, future })]);
            await Add("Ticking keeps the new local offset even when the instant is unchanged.", "tick", items:[Json(new { id=I, text="Tape", boughtAt=RoundNow.ToOffset(TimeSpan.FromHours(-2)), future })]);
            await Add("Ticking a line keeps an unknown field.", "tick", items:[item]);
            await Add("Unticking a line keeps its purchase details.", "untick", items:[bought]);
            await Add("A first purchase raises owned pots by the whole part only.", "itemBought", new(Amount:2.75m, Price:11.5m, RaisePot:true), items:[item], pots:[pot]);
            await Add("Editing an earlier amount does not add pots again.", "itemBought", new(Amount:7, RaisePot:true), items:[bought], pots:[pot]);
            await Add("A missing pot does not prevent the purchase.", "itemBought", new(Amount:2, RaisePot:true), items:[item]);
            await Add("A previous purchase keeps the selected day at noon.", "itemBought", new(Day:RoundDay.AddDays(-3)), items:[bought]);
            await Add("A negative amount on a line is refused.", "itemBought", new(Amount:-1), items:[item], pots:[pot]);
            await Add("A deleted shopping line keeps an unknown field.", "deleteLine", items:[item]);
            await Add("Only live entries for this mixing are returned.", "return", entries:[entry, removed, used, otherEntry]);
            await Add("Taking off replaces previous use and ignores unselected lines.", "takeOff", new(Day:RoundDay.AddDays(-2)), entries:[used, otherEntry]);
            await Add("An empty takeoff still returns the previous amount.", "takeOff", new(Empty:true), entries:[used]);
            await Add("A viewer cannot take back an entry.", "undo", entries:[entry], role:CollectionRole.Viewer);
            await Add("A helper cannot change the shopping list.", "tick", items:[item], role:CollectionRole.Helper);
            await Add("A helper cannot mark a supply low.", "low", products:[product], role:CollectionRole.Helper);
            // Use raw property names and token types here. Serializing an anonymous object first
            // would camel-case the names before the web reader could exercise them.
            static JsonElement Raw(params (string Name, object? Value)[] props) =>
                Json(props.ToDictionary(p => p.Name, p => p.Value));
            await Add("Deleting a supply finds its entry through a capitalized link.", "deleteSupply",
                entries:[Raw(("id",E),("SupplyId",S),("future",future))]);
            await Add("Return follows a mixed-case source but skips an already deleted entry.", "return",
                entries:[Raw(("id",E),("UsedForID",Source),("future",future)), Raw(("id",Id(207)),("UsedForID",Source),("DeletedAt",Before))]);
            await Add("A case-variant open pot link does not make another line.", "addPot", pots:[pot],
                items:[Raw(("id",I),("PotId",P),("Text","Pot"))]);
            await Add("A mixed-case purchase time means the pot is not on the open list.", "addPot", pots:[pot],
                items:[Raw(("id",I),("PotId",P),("BoughtAt",Before),("Text","Pot"))]);
            await Add("A deleted pot line is not on the open shopping list.", "addPot", pots:[pot],
                items:[Raw(("id",I),("PotId",P),("DeletedAt",Before),("Text","Pot"))]);
            await Add("Ticking a line keeps valid string decimals and their original spelling.", "tick",
                items:[Raw(("id",I),("Text","Perlite"),("AmOuNt","2.50"),("Price","1.05e1"),("future",future))]);
            await Add("A negative price in a string still fails validation.", "tick", items:[Raw(("id",I),("text","Tape"),("price","-1.0"))]);
            await Add("A malformed string price does not become zero.", "tick", items:[Raw(("id",I),("text","Tape"),("price","8x"))]);
            await Add("The first purchase updates a quoted owned count as a JSON number.", "itemBought",
                new(Amount:2.5m,RaisePot:true), items:[Raw(("id",I),("PotId",P),("Text","Pot"))],
                pots:[Raw(("id",P),("Owned","3"),("TopCm","14.50"),("future",future))]);
            await Add("Buying again keeps an unchanged quoted amount and does not increase owned.", "itemBought",
                new(Amount:2.50m,Price:1.75m,RaisePot:true), items:[Raw(("id",I),("PotId",P),("Text","Pot"),("Amount","2.50"),("Price","3.25"),("future",future))], pots:[pot]);
            await Add("The last spelling of a known field is the one the service acts on.", "deleteSupply",
                entries:[Raw(("id",E),("supplyId",Id(200)),("SupplyId",S),("future",future))]);
            await Add("Editing quantity replaces duplicate spellings without leaving a stale value.", "itemBought",
                new(Amount:9), items:[Raw(("id",I),("text","Tape"),("amount","1"),("Amount","3"),("future",future))]);
            Check("stock-writes.json", "Synthetic stock actions, shopping purchases and takeoffs. Expected writes come from StockService, in service order. A save changes only known fields that differ; dates and new ids are fixed.", cases);
        }
    }
}
