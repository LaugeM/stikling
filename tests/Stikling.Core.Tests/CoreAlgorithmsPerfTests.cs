using System.Globalization;
using System.Text;
using Stikling.Core.Away;
using Stikling.Core.Backup;
using Stikling.Core.Compare;
using Stikling.Core.Crosses;
using Stikling.Core.Feeds;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Pots;
using Stikling.Core.Products;
using Stikling.Core.Rooms;
using Stikling.Core.Search;

namespace Stikling.Core.Tests;

/// <summary>
/// The rules that look records up once instead of reading every record for each plant. Each is checked against
/// the plain way of working the same thing out on a made-up collection, and the ones that were slowest are also
/// checked to allocate in step with the size of the collection rather than its square.
/// </summary>
public class CoreAlgorithmsPerfTests
{
    private static readonly DateTimeOffset Now = new(2026, 12, 20, 12, 0, 0, TimeSpan.Zero);
    private static readonly DateOnly Today = new(2026, 12, 20);
    private static readonly CultureInfo English = CultureInfo.GetCultureInfo("en-GB");

    /// <summary>A collection with everything pointing at everything, the same every time for a size.</summary>
    private sealed class Sample
    {
        private static readonly string[] Genera = ["Monstera", "Hoya", "hoya", "Alocasia", ""];
        private static readonly string[] Species = ["deliciosa", "carnosa", "zebrina", ""];
        private static readonly string?[] Cultivars = [null, "Albo", "'Krimson Queen'"];
        private static readonly string?[] Notes = [null, null, "Rød blæst ved vinduet", "Repotted into fresh soil"];

        private readonly Random random = new(42);

        public List<Place> Places { get; } = [];
        public List<Plant> Plants { get; } = [];
        public List<Propagation> Propagations { get; } = [];
        public List<CareLog> Logs { get; } = [];
        public List<Photo> Photos { get; } = [];
        public List<TimelineEntry> Timeline { get; } = [];
        public List<Pot> Pots { get; } = [];
        public List<Feed> Feeds { get; } = [];
        public List<Product> Products { get; } = [];
        public List<Cross> Crosses { get; } = [];
        public List<SeedLot> Lots { get; } = [];
        public List<PestCase> Cases { get; } = [];
        public List<PestTreatment> Treatments { get; } = [];

        private T Pick<T>(IReadOnlyList<T> from) => from[random.Next(from.Count)];

        private DateTimeOffset? Sometimes() => random.Next(15) == 0 ? Now : null;

        private Guid Id()
        {
            var bytes = new byte[16];
            random.NextBytes(bytes);
            return new Guid(bytes);
        }

        public Sample(int count = 200)
        {
            for (var i = 0; i < 8; i++)
                Places.Add(new Place { Id = Id(), Name = $"Room {i}", CreatedAt = Now.AddDays(i), RoomId = i > 4 ? Places[i - 5].Id : null });
            for (var i = 0; i < 20; i++)
            {
                Pots.Add(new Pot { Id = Id(), Name = $"Pot {i}", Owned = 9, ForPropagation = i % 4 == 0, CreatedAt = Now.AddDays(i), DeletedAt = Sometimes() });
                Feeds.Add(new Feed { Id = Id(), Name = $"Feed {i}", DeletedAt = Sometimes() });
                Products.Add(new Product { Id = Id(), Name = $"Product {i}", DeletedAt = Sometimes() });
            }
            for (var i = 0; i < count; i++)
            {
                Plants.Add(new Plant
                {
                    Id = Id(), Genus = Pick(Genera), Species = Pick(Species), Cultivar = Pick(Cultivars), Notes = Pick(Notes),
                    Nickname = random.Next(3) == 0 ? $"Plant {random.Next(20)}" : null, CreatedAt = Now.AddMinutes(-i),
                    PlaceId = Pick(Places).Id, ParentPlantId = i > 0 && random.Next(2) == 0 ? Pick(Plants).Id : null,
                    PottedWithPlantId = i > 0 && random.Next(20) == 0 ? Pick(Plants).Id : null,
                    InnerPotId = random.Next(2) == 0 ? Pick(Pots).Id : null, OuterPotId = random.Next(2) == 0 ? Pick(Pots).Id : null,
                    Status = random.Next(6) == 0 ? Pick(Enum.GetValues<PlantStatus>()) : PlantStatus.Active,
                    PotsTaken = Pick(Enum.GetValues<PotsTaken>()), DeletedAt = Sometimes()
                });
            }
            for (var i = 0; i < 20; i++)
                Crosses.Add(new Cross { Id = Id(), PodParentPlantId = Pick(Plants).Id, PollenParentPlantId = Pick(Plants).Id, PollinatedOn = Today.AddDays(-i), DeletedAt = Sometimes() });
            for (var i = 0; i < 40; i++)
                Lots.Add(new SeedLot { Id = Id(), CrossId = random.Next(4) == 0 ? null : Pick(Crosses).Id, CollectedOn = Today.AddDays(-random.Next(5)), CreatedAt = Now.AddMinutes(-i), DeletedAt = Sometimes() });
            for (var i = 0; i < count / 2; i++)
            {
                Propagations.Add(new Propagation
                {
                    Id = Id(), Genus = Pick(Genera), Species = Pick(Species), Cultivar = Pick(Cultivars), CreatedAt = Now.AddMinutes(-i),
                    StartedOn = Today.AddDays(-random.Next(40)), ParentPlantId = Pick(Plants).Id, PlaceId = Pick(Places).Id,
                    SeedLotId = random.Next(2) == 0 ? Pick(Lots).Id : null, SpareCount = random.Next(2),
                    ContainerPotId = random.Next(2) == 0 ? Pick(Pots).Id : null, Container = $"pot {random.Next(20)}", DeletedAt = Sometimes()
                });
            }
            foreach (var plant in Plants.Where((_, i) => i % 3 == 0))
                plant.FromPropagationId = Pick(Propagations).Id;

            (SubjectType Type, Guid Id) Subject() => random.Next(3) == 0
                ? (SubjectType.Propagation, Pick(Propagations).Id)
                : (SubjectType.Plant, Pick(Plants).Id);

            for (var i = 0; i < count * 5; i++)
            {
                Logs.Add(new CareLog
                {
                    Id = Id(), PlantId = Subject().Id, Kind = Pick(Enum.GetValues<CareKind>()), OccurredOn = Today.AddDays(-random.Next(60)),
                    CreatedAt = Now.AddMinutes(-i), Notes = Pick(Notes), FeedId = random.Next(2) == 0 ? Pick(Feeds).Id : null,
                    Products = [new ProductDose { ProductId = Pick(Products).Id }, new ProductDose { Name = "Typed in" }], DeletedAt = Sometimes()
                });
            }
            for (var i = 0; i < count * 2; i++)
            {
                var (type, id) = Subject();
                Photos.Add(new Photo { Id = Id(), SubjectType = type, SubjectId = id, TakenAt = Now.AddHours(-random.Next(900)), Width = 900, Height = 900, DeletedAt = Sometimes() });
            }
            for (var i = 0; i < count * 2; i++)
            {
                var (type, id) = Subject();
                Timeline.Add(new TimelineEntry
                {
                    Id = Id(), SubjectType = type, SubjectId = id, Kind = Pick(Enum.GetValues<TimelineKind>()), Text = Pick(Notes) ?? $"Note {i}",
                    OccurredAt = Now.AddHours(-random.Next(900)), PhotoIds = [Pick(Photos).Id], DeletedAt = Sometimes()
                });
            }
            for (var i = 0; i < 30; i++)
            {
                Cases.Add(new PestCase
                {
                    Id = Id(), StartedOn = Today.AddDays(-i), Status = Pick(Enum.GetValues<PestCaseStatus>()), PlaceId = Pick(Places).Id,
                    Scope = i % 10 == 0 ? PestScope.Everywhere : i % 3 == 0 ? PestScope.Room : PestScope.PickedPlants,
                    PlantIds = [Pick(Plants).Id, Pick(Plants).Id], FoundOnPlantIds = i % 4 == 0 ? [Pick(Plants).Id] : [], DeletedAt = Sometimes()
                });
            }
            for (var i = 0; i < count; i++)
            {
                Treatments.Add(new PestTreatment
                {
                    Id = Id(), CaseId = i % 4 == 0 ? Guid.Empty : Pick(Cases).Id, PlantId = i % 4 == 0 ? Pick(Plants).Id : null,
                    Kind = Pick(Enum.GetValues<PestTreatmentKind>()), OccurredOn = Today.AddDays(-random.Next(50)),
                    CreatedAt = Now.AddMinutes(-i), OnTrap = random.Next(2) == 0 ? 3 : null, DeletedAt = Sometimes()
                });
            }
        }

        public Places Rooms => new(Places);

        public BackupData Data => new()
        {
            Places = Places, Plants = Plants, Propagations = Propagations, CareLogs = Logs, Photos = Photos, Timeline = Timeline
        };

        public FriendList Friend() => new("Friend",
            [.. Plants.Select((p, i) => new FriendPlant(p.Id, SubjectType.Plant, p.DisplayName, p.Genus, p.Species, i % 2 == 0 ? p.Cultivar : "Other",
                i % 3 == 0 ? FriendSpare.UpForSwap : FriendSpare.None, 0, null, null))],
            [.. Plants.Select((p, i) => new FriendWish(p.DisplayName, p.Genus, p.Species, i % 2 == 0 ? p.Cultivar : "Other"))],
            true, null, []);

        public List<Wish> Wishes() =>
            [.. Plants.Where((_, i) => i % 2 == 0).Select(p => new Wish { Id = p.Id, Name = p.DisplayName, Genus = p.Genus, Species = p.Species, Cultivar = p.Cultivar })];
    }

    private static string Html(BackupData data, Places places, IReadOnlyDictionary<Guid, string> images) =>
        ReadablePages.Build(data, places, new ReadableOptions { Culture = English, Today = Today },
            BackupParts.Plan(data, places, long.MaxValue, culture: English), 1, images)[0].Content;

    private static string Section(string html, string anchor)
    {
        var start = html.IndexOf($"<article class=\"page\" id=\"{anchor}\">", StringComparison.Ordinal);
        Assert.True(start >= 0, $"No section {anchor}");
        return html[start..html.IndexOf("</article>", start, StringComparison.Ordinal)];
    }

    // What a call allocates, after a first one so that what is made once doesn't count
    private static long Allocated(Action act)
    {
        act();
        var before = GC.GetAllocatedBytesForCurrentThread();
        act();
        return GC.GetAllocatedBytesForCurrentThread() - before;
    }

    // Twice the collection is about twice the work. Reading everything for each plant makes it four times.
    private static void Follows(Func<Sample, Action> work)
    {
        var small = Allocated(work(new Sample(400)));
        var large = Allocated(work(new Sample(800)));
        Assert.True(large < small * 2.8, $"{small:N0} bytes for 400 plants and {large:N0} for 800");
    }

    [Fact]
    public void A_backup_section_is_the_same_as_when_the_backup_only_has_that_record()
    {
        var all = new Sample();
        var images = all.Photos.Where(p => !p.IsDeleted).ToDictionary(p => p.Id, p => $"data:{p.Id}");
        var html = Html(all.Data, all.Rooms, images);

        var records = all.Plants.Where(p => !p.IsDeleted).Take(40).Select(p => (p.Id, Anchor: ReadablePages.PlantAnchor(p.Id)))
            .Concat(all.Propagations.Where(p => !p.IsDeleted).Take(20).Select(p => (p.Id, Anchor: ReadablePages.CuttingAnchor(p.Id))));
        foreach (var (id, anchor) in records)
        {
            var photos = all.Photos.Where(p => p.SubjectId == id).ToList();
            var alone = new BackupData
            {
                Places = all.Places, Plants = all.Plants, Propagations = all.Propagations,
                CareLogs = [.. all.Logs.Where(l => l.PlantId == id)],
                Photos = photos,
                Timeline = [.. all.Timeline.Where(e => e.SubjectId == id || e.PhotoIds.Any(x => photos.Any(p => p.Id == x)))]
            };
            Assert.Equal(Section(Html(alone, all.Rooms, images), anchor), Section(html, anchor));
        }
    }

    [Fact]
    public void Backup_parts_hold_every_photo_with_its_record()
    {
        var all = new Sample();
        var plan = BackupParts.Plan(all.Data, all.Rooms, 20_000_000, culture: English);

        Assert.True(plan.Count > 1);
        foreach (var part in plan.Parts)
        {
            var expected = all.Photos
                .Where(p => !p.IsDeleted && (part.PlantIds.Contains(p.SubjectId) || part.PropagationIds.Contains(p.SubjectId)))
                .Select(p => p.Id).ToHashSet();
            Assert.Subset(part.PhotoIds.ToHashSet(), expected);
        }
        Assert.Equal(all.Photos.Count(p => !p.IsDeleted), plan.Parts.Sum(p => p.PhotoIds.Count));
    }

    [Fact]
    public void Table_generations_are_the_ones_each_plant_has_on_its_own()
    {
        var all = new Sample();
        var rows = PlantTable.Rows(all.Plants, all.Logs, Today, all.Rooms.NameOf, _ => null, null, all.Plants);

        Assert.Contains(rows, r => r.Generation > 1);
        Assert.All(rows, r => Assert.Equal(PlantLineage.GenerationOf(r.Plant, all.Plants)?.Number, r.Generation));
    }

    [Fact]
    public void Cuttings_in_water_count_the_days_since_anything_was_logged()
    {
        var all = new Sample();
        var time = new FixedTime(Now);
        var rows = BackList.Of(Today, all.Plants, all.Propagations, all.Logs, all.Timeline, [], null, [], all.Rooms, [], default, time, 0)
            .Where(r => r.Reason == BackReason.InWater).ToList();

        Assert.NotEmpty(rows);
        foreach (var row in rows)
        {
            var cutting = (Propagation)row.Subject;
            var last = all.Logs.Where(l => !l.IsDeleted && l.PlantId == cutting.Id).Select(l => l.OccurredOn)
                .Concat(all.Timeline.Where(e => !e.IsDeleted && e.SubjectId == cutting.Id).Select(e => time.LocalDay(e.OccurredAt)))
                .Append(cutting.StartedOn).Max();
            Assert.Equal(Today.DayNumber - last.DayNumber, row.DaysSinceLogged);
        }
    }

    // How names were compared one by one: 0 for exact, 1 for close, null for neither
    private static int? Match((string? G, string? S, string? C, string? Name) wanted, (string? G, string? S, string? C, string? Name) have)
    {
        static string Key(string? text) => (text ?? "").Trim().Trim('\'').ToLowerInvariant();
        if (Key(wanted.G) == "")
            return Key(wanted.Name) != "" && Key(wanted.Name) == Key(have.Name) ? 0 : null;
        if (Key(wanted.G) != Key(have.G))
            return null;
        if (Key(wanted.S) == Key(have.S) && Key(wanted.C) == Key(have.C))
            return 0;
        return Key(wanted.S) != "" && Key(wanted.S) == Key(have.S) ? 1 : null;
    }

    [Fact]
    public void A_comparison_finds_what_comparing_every_pair_finds()
    {
        var all = new Sample();
        var friend = all.Friend();
        // Few enough wishes and plants that some have no match, some a close one and some an exact one
        foreach (var few in new[] { 3, 10, 60 })
        {
            var wishes = all.Wishes().Take(few).ToList();
            var plants = all.Plants.Where(p => !p.IsDeleted && p.InCollection).Take(few).ToList();
            var cuttings = all.Propagations.Where(p => !p.IsDeleted && p.IsActive).Take(few).ToList();
            var result = ListComparison.Compare(friend, wishes, plants, cuttings, null);

            var forYou = friend.Plants
                .Select(p => (Theirs: p, Best: wishes
                    .Select(w => (Wish: w, Kind: Match((w.Genus, w.KnownSpecies, w.Cultivar, w.Name), (p.Genus, p.Species, p.Cultivar, p.Name))))
                    .Where(m => m.Kind is not null).OrderBy(m => m.Kind).FirstOrDefault()))
                .Where(m => m.Best.Wish is not null)
                .Select(m => (m.Theirs.Id, m.Best.Wish.Id, m.Best.Kind)).ToHashSet();
            Assert.Equal(forYou, result.ForYou.Select(m => (m.Theirs.Id, m.Mine.Id, (int?)m.Kind)).ToHashSet());

            var mine = plants.Select(p => (p.Id, Name: (p.Genus, p.KnownSpecies, p.Cultivar, p.Nickname), Spare: p.IsOffered))
                .Concat(cuttings.Select(p => (p.Id, Name: (p.Genus, p.KnownSpecies, p.Cultivar, p.Nickname), Spare: p.SpareAvailable > 0)))
                .ToList();
            var forThem = friend.Wishes
                .Select(w => mine
                    .Select(m => (m.Id, m.Spare, Kind: Match((w.Genus, w.Species, w.Cultivar, w.Name), m.Name)))
                    .Where(m => m.Kind is not null).OrderBy(m => m.Kind).ThenByDescending(m => m.Spare).FirstOrDefault())
                .Where(m => m.Kind is not null)
                .Select(m => (m.Id, m.Kind)).Order().ToList();
            Assert.Equal(forThem, result.ForThem.Select(m => (m.Id, (int?)m.Kind)).Order().ToList());
        }
    }

    [Fact]
    public void Neighbours_were_last_checked_when_their_own_and_their_cases_checks_say()
    {
        var all = new Sample();
        var places = all.Rooms;
        var seen = 0;
        foreach (var item in all.Cases)
        {
            foreach (var (plant, checkedOn) in PestService.Neighbours(item, all.Plants, all.Cases, all.Treatments, places))
            {
                var covering = all.Cases.Where(c => !c.IsDeleted && PestService.Covers(c, plant, places)).Select(c => c.Id).ToList();
                DateOnly? expected = all.Treatments
                    .Where(t => !t.IsDeleted
                        && ((t.Kind == PestTreatmentKind.Checked && (t.PlantId == plant.Id || covering.Contains(t.CaseId)))
                            || (t.Kind == PestTreatmentKind.TrapCount && t.OnTrap is not null && covering.Contains(t.CaseId))))
                    .Select(t => (DateOnly?)t.OccurredOn).Max();
                Assert.Equal(expected, checkedOn);
                Assert.Equal(expected, PestService.LastChecked(plant, all.Cases, all.Treatments, places));
                seen++;
            }
        }
        Assert.True(seen > 0);
    }

    [Fact]
    public void Seedlings_of_a_cross_keep_the_order_of_the_collection()
    {
        var all = new Sample();
        var book = new CrossBook(all.Crosses, all.Lots, all.Propagations, all.Plants);
        var plants = all.Plants.Where(p => !p.IsDeleted).ToList();
        var propagations = all.Propagations.Where(p => !p.IsDeleted).ToList();

        Assert.Contains(book.Crosses, c => book.SeedlingsOf(c).Plants.Count > 1);
        foreach (var cross in book.Crosses)
        {
            var lots = all.Lots.Where(l => !l.IsDeleted && l.CrossId == cross.Id).ToList();
            var sown = propagations.Where(p => lots.Any(l => l.Id == p.SeedLotId)).OrderBy(p => p.StartedOn).ToList();
            var made = plants.Where(p => sown.Any(s => s.Id == p.FromPropagationId))
                .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase).ToList();

            var seedlings = book.SeedlingsOf(cross);
            Assert.Equal(sown, seedlings.Propagations);
            Assert.Equal(made, seedlings.Plants);
        }
    }

    [Fact]
    public void Feeds_products_and_pots_are_counted_as_when_read_one_by_one()
    {
        var all = new Sample();
        var logs = all.Logs.Where(l => !l.IsDeleted).ToList();
        foreach (var use in FeedUse.List(all.Feeds, all.Logs))
        {
            var given = logs.Where(l => l.FeedId == use.Feed.Id).ToList();
            Assert.Equal(given.Select(l => l.PlantId).Distinct().Count(), use.Plants);
            Assert.Equal(given.Select(l => (DateOnly?)l.OccurredOn).Max(), use.LastUsed);
        }
        foreach (var use in ProductUse.List(all.Products, all.Logs))
        {
            var given = logs.Where(l => l.Products.Any(p => p.ProductId == use.Product.Id)).ToList();
            Assert.Equal(given.Select(l => l.PlantId).Distinct().Count(), use.Plants);
            Assert.Equal(given.Select(l => (DateOnly?)l.OccurredOn).Max(), use.LastUsed);
        }

        // One plant with the same pot inside and out counts once
        all.Plants[0].InnerPotId = all.Plants[0].OuterPotId = all.Pots[1].Id;
        var containers = new ContainerList(all.Pots);
        var here = all.Plants.Where(p => !p.IsDeleted && !p.LivesElsewhere).ToList();
        foreach (var use in PotUse.List(all.Pots, all.Plants, all.Propagations))
        {
            Assert.Equal(use.Pot.ForPropagation
                ? all.Propagations.Count(p => !p.IsDeleted && p.IsActive && containers.For(p.ContainerPotId, p.Container)?.Id == use.Pot.Id)
                : here.Count(p => p.Uses(use.Pot.Id)), use.InUse);
            Assert.Equal(use.Pot.ForPropagation ? 0 : here.Count(p => p.TookAway(use.Pot.Id)), use.Gone);
        }
    }

    [Theory]
    [InlineData("Aglaonema 'Silver-Bay'", "aglaonema silver ba")]
    [InlineData("  AGLAONEMA   silver “Bay” ", "aglaonema silver ba")]
    [InlineData("aglaonema × silver’ bay", "aglaonema silver ba")]
    [InlineData("ØRKEN-plante", "ørken plant")]
    public void Names_are_compared_without_case_spaces_quotes_and_the_hybrid_sign(string written, string typed)
    {
        var dictionary = new PlantDictionary(new PlantNameData { Genera = [new GenusNames { Name = written }] });
        var suggester = new NameSuggester(dictionary, [], []);

        // One letter short, since a name that is already there isn't suggested
        Assert.Equal(written, Assert.Single(suggester.Suggest(NameField.Genus, typed, null, null)).Genus);
        Assert.Equal(written, Assert.Single(suggester.Suggest(NameField.Genus, typed.ToUpperInvariant() + " -", null, null)).Genus);
        // Any word in the name can be started on
        Assert.Equal(written, Assert.Single(suggester.Search(typed.Split(' ')[^1])).Genus);
    }

    // What folding did for every character, before plain ASCII and the Danish letters had a shorter way
    private static string FoldedSlowly(string text)
    {
        var folded = new StringBuilder();
        foreach (var c in text.Normalize(NormalizationForm.FormD))
        {
            if (CharUnicodeInfo.GetUnicodeCategory(c) == UnicodeCategory.NonSpacingMark)
                continue;
            folded.Append(char.ToLowerInvariant(c) switch { 'ø' => "o", 'æ' => "ae", var lower => lower.ToString() });
        }
        return folded.ToString();
    }

    [Fact]
    public void Folding_gives_the_same_for_every_letter()
    {
        for (var c = (char)0; c < 0x2000; c++)
        {
            if (CharUnicodeInfo.GetUnicodeCategory(c) != UnicodeCategory.OtherNotAssigned)
                Assert.Equal(FoldedSlowly($"A{c}b"), SearchText.Fold($"A{c}b"));
        }
    }

    [Fact]
    public void Matches_are_marked_in_plain_and_in_accented_text()
    {
        Assert.Equal([new TextRange(4, 4)], TextSnippet.Matches("The PLANT pot", ["plan"]));
        Assert.Equal([new TextRange(4, 5)], TextSnippet.Matches("Den BLÆST der", ["blaest"]));
    }

    [Fact]
    public async Task Found_notes_are_newest_first_then_by_name_with_the_match_marked()
    {
        var plants = new FakePlantRepository();
        var timeline = new FakeTimelineRepository();
        foreach (var (name, daysAgo) in new[] { ("bob", 1), ("Anna", 1), ("Carl", 0), ("Bob", 1), ("Anna", 9) })
        {
            var plant = new Plant { Nickname = name };
            plants.Plants[plant.Id] = plant;
            timeline.Entries.Add(new TimelineEntry { SubjectType = SubjectType.Plant, SubjectId = plant.Id, Kind = TimelineKind.Note, OccurredAt = Now.AddDays(-daysAgo), Text = "New leaf today" });
        }

        var index = await new SearchService(plants, new FakePropagationRepository(), timeline, new FakeCareLogRepository(),
            new FakePropagationCareLogRepository(), new FakeProblemRepository(), new FakeProblemUpdateRepository(), new FakePestCaseRepository(),
            new FakePestTreatments(), new FakeTreatmentRecipeRepository(), new FakeWishRepository(), new FakePotRepository(), new FakeSoilMixRepository(),
            new FakeFeedRepository(), new FakeProductRepository(), new FakePlaceRepository(), new FakeOwnCareKindRepository(), new FakeOwnFieldRepository(),
            new FakeMeasurementRepository(), new FakeOwnMeasureKindRepository(), new FixedTime(Now)).LoadAsync(e => e.ToString(), e => e.ToString());

        var notes = index.Find("leaf").Notes;
        Assert.Equal(["Carl", "Anna", "bob", "Bob", "Anna"], notes.Select(n => n.Title));
        Assert.All(notes, n =>
        {
            Assert.Equal("New leaf today", n.Note!.Snippet);
            Assert.Equal([new TextRange(4, 4)], n.Note.Ranges);
        });
        // Plants are sorted once, and a name that starts with what is typed still goes first
        Assert.Equal(["bob", "Bob"], index.Find("bob").Plants.Select(p => p.Title));
        Assert.Equal("Bob", index.Find("b").Plants[0].Title, ignoreCase: true);
    }

    [Fact]
    public void A_backup_page_follows_the_size_of_the_collection() => Follows(all =>
    {
        var (data, places) = (all.Data, all.Rooms);
        var images = all.Photos.ToDictionary(p => p.Id, _ => "data:x");
        return () => Html(data, places, images);
    });

    [Fact]
    public void The_plant_table_follows_the_size_of_the_collection() => Follows(all =>
        () => PlantTable.Rows(all.Plants, all.Logs, Today, _ => null, _ => null, null, all.Plants));

    [Fact]
    public void A_comparison_follows_the_size_of_the_collection() => Follows(all =>
    {
        var (friend, wishes) = (all.Friend(), all.Wishes());
        return () => ListComparison.Compare(friend, wishes, all.Plants, all.Propagations, null);
    });
}
