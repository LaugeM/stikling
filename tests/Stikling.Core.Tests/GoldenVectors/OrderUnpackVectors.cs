using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Wishlist;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Order_unpacking_matches_the_plant_cutting_item_and_wish_writes() => OrderUnpack.Cases();

    private static class OrderUnpack
    {
        private sealed class Items(RoundWorld w) : RoundRepo<OrderItem>(w, i => i.Validate()), IOrderItemRepository;
        private sealed class Wishes(RoundWorld w) : RoundRepo<Wish>(w, v => v.Validate(RoundDay)), IWishRepository;
        private sealed class Plants(RoundWorld w) : RoundRepo<Plant>(w, v => v.Validate(RoundDay)), IPlantRepository
        {
            public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(Stored.TryGetValue(id, out var p) && p.IsDeleted);
        }
        private sealed class Batches(RoundWorld w) : RoundRepo<Propagation>(w, v => v.Validate(RoundDay)), IPropagationRepository
        {
            public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(Stored.TryGetValue(id, out var p) && p.IsDeleted);
        }

        // Match the narrow edits on existing records: changed web fields keep the last matching spelling.
        private static JsonElement After<T>(JsonElement old, JsonElement saved)
        {
            var before = Json(Read<T>(old));
            var merged = JsonNode.Parse(old.GetRawText())!.AsObject();
            foreach (var f in saved.EnumerateObject())
            {
                if (before.TryGetProperty(f.Name, out var was) && JsonElement.DeepEquals(was, f.Value)) continue;
                var key = old.EnumerateObject().LastOrDefault(k => k.Name.Equals(f.Name, StringComparison.OrdinalIgnoreCase));
                merged[key.Value.ValueKind == JsonValueKind.Undefined ? f.Name : key.Name] = JsonNode.Parse(f.Value.GetRawText());
            }
            return Json(merged);
        }

        public static async Task Cases()
        {
            var cases = new List<Case>();
            var order = Id(101); var itemId = Id(201); var wishId = Id(301); var seller = Id(401);
            var old = RoundNow.AddDays(-4);
            var idPlant = NameBasedId.For("order-item-plant:" + itemId);
            var idCutting = NameBasedId.For("order-item-cutting:" + itemId);
            async Task Run(string name, UnpackAs target = UnpackAs.Plant, bool retry = false, bool withWish = false,
                bool noOrder = false, bool noGenus = false, bool skip = false, bool wrongOrder = false,
                bool deletedItem = false, bool got = false, bool mixed = false, bool another = false,
                bool duplicate = false, bool rename = false, bool blankChoice = false, int place = 77,
                bool withSeller = true, bool mergedSeller = false, bool goneSeller = false, bool noWish = false, bool noChoices = false,
                bool invalid = false, bool linked = false, bool deletedTarget = false, string? flagForm = null, string? targetForm = null, string? priceText = null, bool aliasWish = false, int days = -1, CollectionRole role = CollectionRole.Editor, bool expectRefusal = false)
            {
                var store = new FakeOrderRepository();
                var sellers = new FakeSellerRepository();
                var photoRepo = new FakePhotoRepository();
                var orderRaw = Json(new { id = order, sellerId = withSeller ? (Guid?)seller : null, sellerName = "  Moss   Room ", orderedOn = RoundDay.AddDays(-8), future = "unchanged" });
                if (!noOrder) store.Orders[order] = Read<Order>(orderRaw);
                // A gone seller was deleted under a newer name than the order's, itself or the one it was merged into
                var sr = Json(new { id = seller, name = goneSeller && !mergedSeller ? "Moss Cellar" : "Moss Room",
                    mergedIntoId = mergedSeller ? (Guid?)Id(402) : null, deletedAt = mergedSeller || goneSeller ? (DateTimeOffset?)old : null });
                var next = goneSeller ? Json(new { id = Id(402), name = "Fern Room", deletedAt = old }) : Json(new { id = Id(402), name = "Fern Room" });
                foreach (var raw in (withSeller ? (mergedSeller ? new[] {sr, next} : [sr]) : [])) {
                    var s = Read<Seller>(raw); sellers.Sellers[s.Id] = s;
                }
                var item = Json(new { id = itemId, orderId = wrongOrder ? Id(102) : order, name = invalid ? null : "  Tiny plant  ", genus = invalid || noGenus ? null : "Ficta",
                    species = noGenus ? null : "minor", cultivar = noGenus ? null : "Example", price = 3.25m, wishId = withWish ? (Guid?)wishId : null,
                    didNotCome = skip, deletedAt = deletedItem ? (DateTimeOffset?)old : null, future = new[] {9,1}, updatedAt = old });
                if (mixed)
                {
                    var j = JsonNode.Parse(item.GetRawText())!.AsObject();
                    j.Remove("orderId"); j["OrderId"] = order.ToString().ToUpperInvariant(); j["price"] = "3.25"; j["ArrivedOn"] = null;
                    item = Json(j);
                }
                if (linked || priceText is not null)
                {
                    var j = JsonNode.Parse(item.GetRawText())!.AsObject();
                    if (linked) j[target == UnpackAs.Plant ? "plantId" : "propagationId"] = Id(901).ToString();
                    if (priceText is not null) j["price"] = priceText;
                    item = Json(j);
                }
                if (flagForm is not null)
                {
                    var obj = JsonNode.Parse(item.GetRawText())!.AsObject();
                    if (flagForm == "missing") obj.Remove("didNotCome");
                    else obj["DiDNotCome"] = null;
                    item = Json(obj);
                }
                var line2 = Json(new { id = Id(202), orderId = order, genus = "Ficta", future = 5, wishId = withWish ? (Guid?)wishId : null });
                var allItems = another ? new[] {item, line2} : [item];
                var plants = retry && target == UnpackAs.Plant ? new[] {Json(new { id = idPlant, nickname = "Old plant", pricePaid = 400m, deletedAt = deletedTarget ? (DateTimeOffset?)old : null, future = true })} : [];
                var cuttings = retry && target == UnpackAs.Cutting ? new[] {Json(new { id = idCutting, nickname = "Old batch", deletedAt = deletedTarget ? (DateTimeOffset?)old : null, future = true })} : [];
                if (targetForm is not null)
                {
                    var rows = target == UnpackAs.Plant ? plants : cuttings;
                    var obj = JsonNode.Parse(rows[0].GetRawText())!.AsObject();
                    var key = target == UnpackAs.Plant ? "pricePaid" : "initialCount";
                    obj.Remove(key);
                    obj[key.ToUpperInvariant()] = targetForm == "object" ? new JsonObject() : JsonValue.Create(target == UnpackAs.Plant ? "5.50" : "2");
                    rows[0] = Json(obj);
                }
                var wishes = withWish && !noWish ? new[] {Json(new { id = wishId, name = "Fine leaf", gotOn = got ? (DateOnly?)RoundDay.AddDays(-10) : null, future = 4 })} : [];
                var ps = wishes.Length == 0 ? [] : Enumerable.Range(1,3).Select(n => Json(new { id = Id(600+n), subjectId = wishId,
                    subjectType = "Wish", takenAt = old.AddDays(n), deletedAt = n == 3 ? (DateTimeOffset?)old : null, future = n })).ToArray();
                if (aliasWish)
                {
                    JsonElement Alias(JsonElement raw, string key)
                    {
                        var obj = JsonNode.Parse(raw.GetRawText())!.AsObject();
                        var val = obj[key]?.DeepClone(); obj.Remove(key);
                        obj[key.ToUpperInvariant()] = val;
                        return Json(obj);
                    }
                    wishes = wishes.Select(wish => Alias(wish, "gotOn")).ToArray();
                    ps = ps.Select(photo => Alias(Alias(photo, "subjectId"), "takenAt")).ToArray();
                }
                var ids = Enumerable.Range(801,4).Select(Id).ToArray();
                var w = new RoundWorld(RoundPerson, ids, Json(new {}));
                var lines = new Items(w); var ws = new Wishes(w); var bs = new Batches(w); var plantRepo = new Plants(w);

                foreach (var r in wishes) { var t = Read<Wish>(r); ws.Stored[t.Id] = t; }
                foreach (var r in ps) { var t = Read<Photo>(r); photoRepo.Photos[t.Id] = t; }
                // Repositories read stored JSON as web entities before the service sees them.
                bool unreadable = false;
                try
                {
                    foreach (var r in allItems) { var o = Read<OrderItem>(r); lines.Stored[o.Id] = o; }
                    foreach (var r in plants) { var t = Read<Plant>(r); plantRepo.Stored[t.Id] = t; }
                    foreach (var r in cuttings) { var t = Read<Propagation>(r); bs.Stored[t.Id] = t; }
                }
                catch (JsonException) { unreadable = true; }
                var service = new OrderService(store, lines, sellers, plantRepo, bs, new PlantService(plantRepo,w.Timeline,w.Time),
                    new PropagationService(bs,plantRepo,w.Timeline,new FakePropagationCareLogRepository(),new FakeCareLogRepository(),photoRepo,w.Time),
                    ws,new WishService(ws,photoRepo,w.Time));
                Guid? placeId = place == 0 ? null : Id(place);
                var day = RoundDay.AddDays(days);
                var choice = new UnpackChoice { ItemId = itemId, UnpackAs = target, ArrivalNote = "  intact  ", Rating = ArrivalRating.Ok, Problems = [ArrivalProblem.Pests],
                    Name = rename ? " Short name " : (blankChoice ? "  " : null), Cultivar = rename ? null : (blankChoice ? " " : null) };
                UnpackChoice[] choices = noChoices ? [] : duplicate ? [choice,choice] : another ? [choice, new UnpackChoice { ItemId = Id(202), UnpackAs = UnpackAs.Cutting }] : [choice];
                var refused = unreadable || !HelperSync.MaySend("orderItems", item, new MemberAccess(RoundPerson,role,false,false));
                UnpackResult result = new([],[]);
                if (!refused)
                    try { result = await service.UnpackAsync(order,day,placeId,choices,e=>e.ToString()); }
                    catch (InvalidOperationException) { refused = true; }
                Assert.Equal(expectRefusal,refused);
                // Only moved live wish photos were written. Production's photo repository stamps those updates.
                var photos = ps.Where(raw => photoRepo.Photos[raw.GetProperty("id").GetGuid()].SubjectId != wishId)
                    .OrderByDescending(raw => Read<Photo>(raw).TakenAt).Select(raw =>
                    {
                        var p = photoRepo.Photos[raw.GetProperty("id").GetGuid()]; p.TouchUpdatedAt(RoundNow);
                        return After<Photo>(raw,Json(p));
                    });
                // A tombstone that is re-created keeps fields this client could not have known.
                JsonElement NewOrRestored(JsonElement fresh, JsonElement[] previous)
                {
                    if (previous.Length == 0) return fresh;
                    var obj = JsonNode.Parse(previous[0].GetRawText())!.AsObject();
                    foreach (var f in fresh.EnumerateObject()) obj[f.Name] = JsonNode.Parse(f.Value.GetRawText());
                    return Json(obj);
                }
                cases.Add(new Case(name,new { orderId = order, arrivedOn = day, placeId, choices, now = RoundNow, personId = RoundPerson, role = role.ToString(), ids,
                    stored = new { orders = noOrder ? Array.Empty<JsonElement>() : [orderRaw], orderItems = allItems, plants, propagations = cuttings, wishes, photos = ps,
                        sellers = withSeller ? (mergedSeller ? new[]{sr,next} : [sr]) : Array.Empty<JsonElement>() } },
                    new { refused, result, writes = new { plants = plantRepo.Written.Select(f => NewOrRestored(f, plants)), propagations = bs.Written.Select(f => NewOrRestored(f, cuttings)), timeline = w.Timeline.Written,
                        orderItems = lines.Written.Select(row => After<OrderItem>(allItems.Single(i=>i.GetProperty("id").GetGuid() == row.GetProperty("id").GetGuid()),row)),
                        wishes = ws.Written.Select(row => After<Wish>(wishes[0],row)), photos } }));
            }
            await Run("A plant keeps the order's seller, price, location and arrival details.");
            await Run("A cutting gets a started entry and leaves its price on the item.",UnpackAs.Cutting);
            await Run("A named plant without a genus gets a trimmed nickname.",noGenus:true);
            await Run("A cutting without a genus keeps its nickname.",UnpackAs.Cutting,noGenus:true);
            await Run("A choice can replace the full botanical name.",rename:true);
            await Run("Whitespace in the choice does not replace names.",blankChoice:true);
            await Run("A missing arrival flag defaults to false.",flagForm:"missing");
            await Run("An explicit null arrival flag is unreadable even under an alias.",flagForm:"null",withWish:true,expectRefusal:true);
            await Run("A retry cannot link a plant whose stored price is an object.",retry:true,withWish:true,targetForm:"object",expectRefusal:true);
            await Run("A retry cannot link a cutting whose initial count is an object.",UnpackAs.Cutting,retry:true,withWish:true,targetForm:"object",expectRefusal:true);
            await Run("A retry can link a plant with a quoted decimal price.",retry:true,withWish:true,targetForm:"quoted");
            await Run("A retry can link a cutting with a quoted integer count.",UnpackAs.Cutting,retry:true,withWish:true,targetForm:"quoted");
            await Run("An earlier plant is only linked and is never overwritten.",retry:true,withWish:true);
            await Run("An earlier cutting is only linked and is never overwritten.",UnpackAs.Cutting,retry:true,withWish:true);
            await Run("A wish and its live photos move to the new plant.",withWish:true);
            await Run("A wish and its live photos move to the new cutting.",UnpackAs.Cutting,withWish:true);
            await Run("The same wish is only moved once when unpacking two items.",withWish:true,another:true);
            await Run("A wish that was already got is left alone.",withWish:true,got:true);
            await Run("An item can refer to a wish which is gone.",withWish:true,noWish:true);
            await Run("Items marked as not coming stay untouched.",skip:true);
            await Run("An order which is gone cannot be unpacked.",noOrder:true);
            await Run("Deleted items are not unpacked.",deletedItem:true);
            await Run("An item of another order is not unpacked.",wrongOrder:true);
            await Run("A repeated choice creates one plant.",duplicate:true);
            await Run("A missing location and a name-only seller are allowed.",place:0,withSeller:false);
            await Run("The seller follows its merge.",mergedSeller:true);
            await Run("A deleted seller gives its last name and no link.",goneSeller:true);
            await Run("A seller merged into a deleted one gives that one's last name and no link.",UnpackAs.Cutting,mergedSeller:true,goneSeller:true);
            await Run("Capitalized fields and a quoted price remain readable.",mixed:true);
            await Run("A cutting on the current day gets the local current time.",UnpackAs.Cutting,days:0);
            await Run("A plant recreated over its tombstone keeps the unknown fields.",retry:true,deletedTarget:true);
            await Run("A cutting recreated over its tombstone keeps the unknown fields.",UnpackAs.Cutting,retry:true,deletedTarget:true);
            await Run("An already linked plant is not unpacked.",linked:true);
            await Run("An already linked cutting is not unpacked.",UnpackAs.Cutting,linked:true);
            await Run("A decimal with trailing zeroes preserves its amount.",priceText:"2.50");
            await Run("A precise price above the range of a double remains exact.",priceText:"73001009007199254740.25");
            await Run("Alternate field spellings survive moving a wish and its photos.",withWish:true,aliasWish:true);
            await Run("An empty list does not create records.",noChoices:true);
            await Run("A nameless cutting is refused.",UnpackAs.Cutting,invalid:true,expectRefusal:true);
            await Run("A nameless plant is refused.",invalid:true,expectRefusal:true);
            await Run("A viewer cannot unpack an order.",role:CollectionRole.Viewer,expectRefusal:true);
            await Run("A helper cannot unpack an order.",role:CollectionRole.Helper,expectRefusal:true);
            Check("order-unpacking.json", "Unpack chosen synthetic order items with the real services. Compare new IDs, refusals and sequential writes within each store.", cases);
        }
    }
}
