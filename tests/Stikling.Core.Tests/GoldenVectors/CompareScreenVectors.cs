using System.Globalization;
using Stikling.Core.Compare;
using Stikling.Core.Crosses;
using Stikling.Core.Leaves;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Sharing;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void The_comparison_pages_read_shared_lists_and_a_pair_without_saving_them()
    {
        Check("compare-screen.json", "Read a shared list, compare it with a personal collection and read a pair of parents.", CompareScreenExamples.Build());
    }

    // Companion reference to the Kotlin column test: exercise the indexed repositories' service
    // contracts on synthetic events directly rather than computing a second independent oracle.
    [Fact]
    public async Task The_selected_seedling_only_inherits_earlier_leaves_and_reads_live_measurements()
    {
        var t = new FakeTimelineRepository();
        var leaves = new FakeLeafRepository();
        var seed = new Propagation { Id = Id(3) };
        var child = new Plant { Id = Id(4), FromPropagationId = seed.Id, AcquiredOn = LooseDate.Of(2026, 2) };
        leaves.Leaves[Id(8)] = new Leaf { Id = Id(8), SubjectId = seed.Id, On = new(2026, 2, 28), Rating = Variegation.Low };
        leaves.Leaves[Id(9)] = new Leaf { Id = Id(9), SubjectId = seed.Id, On = new(2026, 3, 1), Rating = Variegation.High };
        var leafBook = new LeafService(leaves, t, Time);
        Assert.Equal(Variegation.Low, (await leafBook.ForPlantAsync(child)).First().Leaf.Rating);
        Assert.Equal(Variegation.High, (await leafBook.ForPropagationAsync(seed.Id)).First().Leaf.Rating);
        var measures = new FakeMeasurementRepository();
        t.Entries.Add(new() { Id = Id(12), SubjectId = seed.Id });
        t.Entries.Add(new() { Id = Id(13), SubjectId = seed.Id, DeletedAt = Now });
        void Reading(int id, int entry, int day, decimal value) => measures.Measurements[Id(id)] =
            new() { Id = Id(id), EntryId = Id(entry), SubjectId = seed.Id, Kind = MeasureKind.Height,
                MeasuredAt = new DateTimeOffset(2026, 3, day, 8, 0, 0, TimeSpan.Zero), Value = value };
        Reading(15, 12, 2, 17); Reading(16, 12, 1, 2); Reading(17, 13, 3, 99);
        var service = new MeasurementService(measures, new FakeOwnMeasureKindRepository(), t, Time);
        Assert.Equal(17m, (await service.ForSubjectAsync(seed.Id)).MaxBy(m => m.MeasuredAt)!.Value);
        Assert.Empty(await service.ForSubjectAsync(child.Id));
    }

    private static class CompareScreenExamples
    {
        public static List<Case> Build()
        {
            var result = new List<Case>();
            foreach (var address in new[] { "", "@ferns", "/s/@HAVE", "https://share.stikling.app/@ferns/plants?from=list",
                "@admin", "http://localhost:3000/s/Abcdefghijklmnopqrstuv#x", "Abcdefghijklmnopqrstuv", "@bad--name", "@ab", "@a_b", "Hoya carnosa" })
                result.Add(new("Address " + address, new { action = "address", address }, FriendAddress.Of(address)));
            foreach (var contact in new[] { "guest@example.net", "https://example.net/swap", "https://", "mailto:guest@example.net", "two people", "a@b", "ab@example.net?subject=wrong" })
                result.Add(new("Contact " + contact, new { action = "contact", contact }, PublicPageRules.IsContact(contact)));
            foreach (var language in new[] { "en", "da" })
            {
                CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(language);
                CultureInfo.CurrentUICulture = CultureInfo.CurrentCulture;
                var dictionary = CompareTestData.Dictionary;
                var shared = new System.Resources.ResourceManager("Stikling.Core.Resources.Shared", typeof(Plant).Assembly);
                string W(string key) => shared.GetString(key, CultureInfo.CurrentUICulture)!;
                var texts = new[] {
                    "", "Hoya carnosa;#17 Monstera deliciosa 'Albo' ×2;123",
                    "Swiss cheese plant;Monstera borsigiana;Hoya carnosa Krimson Queen",
                    "Wishlist\n- Hoya carnosa\n  Not part of its name\n- 123",
                    W("WishlistTextHeading") + "\n- Hoya carnosa\n  a private note\n- 99",
                    W("SwapListHeading") + "\n" + W("SwapListCuttings") + "\nHoya × 2, " + W("SwapStageRooted") + "\n" + W("SwapListPlants") + "\nMonstera deliciosa",
                    "#42 Hoya carnosa (Wax plant)\n" + W("KeptInStikling"), new string('A', 121),
                    W("SwapListHeading") + "\n" + W("SwapListCuttings") + "\nHoya\u00A0×\u00A03, " + W("SwapStageRooted"),
                    W("SwapListHeading") + "\n" + W("SwapListCuttings") + "\nHoya\u202F×\u20033\u2009,\u00A0" + W("SwapStageRooted"),
                    "#17\u00A0Hoya carnosa\u202F×\u00A02;#42\u2003Monstera deliciosa\u00A0'Unlisted'",
                    "Hoya carnosa\u00A0“Green”\nMonstera deliciosa\u202F(Wax plant)\n" + W("KeptInStikling"),
                    W("SwapListHeading") + "\n" + W("SwapListCuttings") + "\nHoya\u0085×\u00853, " + W("SwapStageRooted")
                    };
                for (var i = 0; i < texts.Length; i++)
                {
                    var r = ListTextReader.Read(texts[i], dictionary);
                    result.Add(new($"List {language} {i}.", new { action = "read", language, text = texts[i] },
                        new { r.Kind, plants = r.Plants.Select(p => new { p.Name, p.Genus, p.Species, p.Cultivar, p.Spare, p.SpareCount, p.Stage }),
                            wishes = r.Wishes, r.UnreadLines }));
                }
                var wants = new[] { new Wish { Id = Id(101), Genus = "Monstera", Species = "deliciosa", Cultivar = "Albo" },
                    new Wish { Id = Id(102), Name = "Special", GotOn = Today } };
                var mine = new[] { new Plant { Id = Id(201), Genus = "Hoya", Species = "carnosa", Nickname = "Milk" },
                    new Plant { Id = Id(202), Genus = "Hoya", Species = "carnosa", Nickname = "Star", Spare = SpareMark.UpForSwap } };
                var batch = new Propagation { Id = Id(301), Genus = "Hoya", Species = "kerrii", InitialCount = 2, SpareCount = 2 };
                var friends = new FriendPlant[] {
                    new(null, SubjectType.Plant, "Half moon","Monstera","borsigiana","Albo",FriendSpare.None,0,null,null),
                    new(null, SubjectType.Propagation,"Dark","Monstera","deliciosa",null,FriendSpare.Cuttings,2,PropagationStage.Rooted,null),
                    new(null, SubjectType.Plant,"Extras","Alocasia",null,null,FriendSpare.UpForSwap,0,null,null),
                    new(null, SubjectType.Plant,"Hoya","Hoya","carnosa",null,FriendSpare.None,0,null,null) };
                var requests = new[] { new FriendWish("Wax", "Hoya", "carnosa", null), new FriendWish("Heart", "Hoya", "kerrii", null) };
                var friend = new FriendList(null, friends, requests, true, null, []);
                var comparison = ListComparison.Compare(friend, wants, mine, [batch], dictionary);
                result.Add(new("Match " + language, new { action = "match", language, friend, wishes = wants.Select(w => Json(w)),
                    plants = mine.Select(p => Json(p)), propagations = new[] { Json(batch) } }, new {
                    forYou = comparison.ForYou.Select(m => new { m.Theirs.Name, wish = m.Mine.Id, m.Kind, m.Difference }),
                    forThem = comparison.ForThem.Select(m => new { m.Id, m.Name, m.Kind, m.Difference, m.IsSpare, m.CanMarkUpForSwap }),
                    more = comparison.More.Select(p => p.Name), reply = SwapReplyText.Write(comparison, null).ReplaceLineEndings("\n"), counts = ListComparison.CountsLine(comparison) }));
                var c1 = new Cross { Id = Id(401), PodParentName = "Leaf", PollenParentName = "Bud", Name = "Test A", PollinatedOn = Today };
                var c2 = new Cross { Id = Id(402), PodParentName = "BUD", PollenParentName = "Leaf", PollinatedOn = Today.AddDays(-2), Outcome = CrossOutcome.Took, PodsSet = 0 };
                var c3 = new Cross { Id = Id(403), PodParentName = "Other", PollenParentName = "Leaf", PollinatedOn = Today };
                var lot = new SeedLot { Id = Id(404), CrossId = c2.Id };
                var seedling = new Propagation { Id = Id(405), SeedLotId = lot.Id, InitialCount = 6, SeedsGerminated = 3, StartedOn = Today };
                var book = new CrossBook([c1,c2,c3], [lot], [seedling], []);
                var pair = book.PairOf(c1);
                result.Add(new("Parents " + language, new { action = "pair", language, id = c1.Id, crosses = new[] { Json(c1), Json(c2), Json(c3) },
                    seedLots = new[] { Json(lot) }, propagations = new[] { Json(seedling) } }, new { rows = pair.Rows.Select(r => r.View.Cross.Id),
                    pair.Count, pair.Took, pair.Sown, pair.CameUp, pair.Alive, pair.Kept, pair.Passed }));
            }
            result.Add(Columns());
            return result;
        }

        // The measurements on a seedling's card: a renamed own kind, a removed one that has a name and one without
        private static Case Columns()
        {
            var cross = new Cross { Id = Id(601), PodParentName = "Leaf", PollenParentName = "Bud", PollinatedOn = Today };
            var lot = new SeedLot { Id = Id(602), CrossId = cross.Id };
            var batch = new Propagation { Id = Id(603), SeedLotId = lot.Id, StartedOn = Today };
            var entry = new TimelineEntry { Id = Id(604), SubjectId = batch.Id, SubjectType = SubjectType.Propagation, OccurredAt = Now };
            Measurement Reading(int id, MeasureKind? kind, OwnMeasureKind? own, string? then, decimal value) => new()
                { Id = Id(id), EntryId = entry.Id, SubjectId = batch.Id, Kind = kind, OwnKindId = own?.Id, OwnKindName = then,
                  MeasuredAt = Now, Value = value };
            var renamed = new OwnMeasureKind { Id = Id(611), Name = "Leaf span" };
            var nameless = new OwnMeasureKind { Id = Id(612), Name = "", DeletedAt = Now };
            var removed = new OwnMeasureKind { Id = Id(613), Name = "Nodes", DeletedAt = Now };
            var readings = new[] { Reading(621, null, renamed, "Span", 12), Reading(622, null, nameless, "Width then", 4),
                Reading(623, null, removed, "Knots", 7), Reading(624, MeasureKind.Height, null, null, 17) };
            var timeline = new FakeTimelineRepository();
            timeline.Entries.Add(entry);
            var measures = new FakeMeasurementRepository();
            foreach (var reading in readings) measures.Measurements[reading.Id] = reading;
            var kinds = new FakeOwnMeasureKindRepository();
            foreach (var kind in new[] { renamed, nameless, removed }) kinds.Kinds[kind.Id] = kind;
            var shown = new MeasurementService(measures, kinds, timeline, Time).ForSubjectAsync(batch.Id).GetAwaiter().GetResult();
            return new("Own measurement kinds on a card", new { action = "columns", crossId = cross.Id, ids = batch.Id,
                crosses = new[] { Json(cross) }, seedLots = new[] { Json(lot) }, propagations = new[] { Json(batch) },
                timeline = new[] { Json(entry) }, measurements = readings.Select(r => Json(r)), ownMeasureKinds = new[] { Json(renamed), Json(nameless), Json(removed) } },
                shown.OrderBy(m => m.Id).Select(m => new { ownId = m.OwnKindId, ownName = m.OwnKindName,
                    value = m.Value.ToString(CultureInfo.InvariantCulture) }).ToArray());
        }
    }
}
