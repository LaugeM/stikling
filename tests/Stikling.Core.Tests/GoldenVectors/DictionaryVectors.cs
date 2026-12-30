using System.Globalization;
using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;
using Stikling.Core.Settings;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    private static readonly PlantNameData DictionaryNames = new()
    {
        Sources = [new("Made up", "Everything", "CC0", "https://example.org", "1")],
        Genera =
        [
            new GenusNames
            {
                Name = "Epipremnum", Family = "Araceae", Species = ["pinnatum", "aureum"],
                Cultivars = [new("neon", "aureum"), new("Marble Queen", "aureum"), new("Cebu Blue", "pinnatum"), new("Global Green")],
            },
            new GenusNames
            {
                Name = "Scindapsus", Family = "Araceae", Species = ["pictus"],
                Synonyms = new Dictionary<string, string> { ["aureus"] = "Epipremnum aureum", ["odd"] = "Nowhere" },
            },
            new GenusNames { Name = "Pothos", Family = "Araceae", Species = ["scandens"], Synonyms = new Dictionary<string, string> { ["Aureus"] = "Epipremnum aureum" } },
            new GenusNames { Name = "Rhaphidophora", Family = "Araceae", Now = "Epipremnum", Species = ["x"], Synonyms = new Dictionary<string, string> { ["korthalsii"] = "Epipremnum pinnatum" } },
            new GenusNames
            {
                Name = "Philodendron", Family = "Araceae",
                Species = ["× evansii", "hederaceum var. oxycardium", "hederaceum", "erubescens"],
                Cultivars = [new("Brasil", "hederaceum"), new("Pink Princess", "erubescens"), new("Same", "hederaceum"), new("Same", "erubescens")],
                Synonyms = new Dictionary<string, string> { ["scandens"] = "Philodendron hederaceum" },
            },
            new GenusNames { Name = "Dracaena", Family = "Asparagaceae", Species = ["trifasciata", "fragrans"] },
            new GenusNames { Name = "Sansevieria", Family = "Asparagaceae", Now = "Dracaena", Synonyms = new Dictionary<string, string> { ["trifasciata"] = "Dracaena trifasciata" } },
            new GenusNames { Name = "Hoya", Family = "Apocynaceae", Species = ["pubicalyx", "carnosa var. compacta", "carnosa", "carnosa subsp. x"] },
            new GenusNames { Name = "Pinguicula", Species = ["moranensis", "vulgaris"] },
            new GenusNames { Name = "Aloe", Family = "Asphodelaceae", Species = ["vera"] },
            new GenusNames { Name = "× Fatshedera", Family = "Araliaceae", Species = ["lizei"] },
        ],
    };

    private static readonly EverydayNameData[] DictionaryEveryday =
    [
        new()
        {
            Language = "en",
            Plants =
            [
                new("Epipremnum", "aureum", null, ["Devil's ivy"], Common: true), new("Epipremnum", "aureum", "Marble Queen", ["Marble queen pothos"]),
                new("Hoya", null, null, ["Hoya", "Wax plant"]), new("Philodendron", "hederaceum", null, ["Heartleaf philodendron"]),
            ],
        },
        new() { Language = "da", Plants = [new("Epipremnum", "aureum", null, ["Gyldenranke"]), new("Hoya", null, null, ["Voksblomst"])] },
    ];

    [Fact]
    public void Dictionary_lays_the_names_out_the_same()
    {
        var cases = new List<Case>();
        foreach (var language in new[] { "en", "da" })
        {
            var browser = new DictionaryBrowser(DictionaryNames, new EverydayNameBook(DictionaryEveryday, language));
            string[] genera = [.. DictionaryNames.Genera.Select(g => g.Name), "epipremnum", " HOYA ", "Fatshedera", "Nothing", ""];
            (string Genus, string Species)[] species = [("Epipremnum", "aureum"), ("epipremnum", "AUREUM"), ("Epipremnum", "pinnatum"),
                ("Philodendron", "evansii"), ("Philodendron", "hederaceum"), ("Philodendron", "hederaceum var. oxycardium"),
                ("Dracaena", "trifasciata"), ("Scindapsus", "aureus"), ("Rhaphidophora", "x"), ("Nothing", "x"), ("Hoya", "")];
            (string Genus, string Name, string? Species)[] cultivars = [("Epipremnum", "NEON", null), ("Epipremnum", "Global Green", null),
                ("Philodendron", "same", null), ("Philodendron", "Same", "erubescens"), ("Philodendron", "Same", "nothing"),
                ("Philodendron", "Lost", null), ("Nothing", "Neon", null)];
            string[] families = [.. browser.Families.Select(f => f.Name), "araceae", "Nothing"];
            (string Genus, string? Family)[] groups = [("Haworthia", "Asphodelaceae"), ("Haworthiopsis", null), ("Aloiampelos", ""),
                ("nepenthes", "Nepenthaceae"), ("Triphyophyllum", "Dioncophyllaceae"), ("Mammillaria", "cactaceae"), ("Lithops", "Aizoaceae"),
                ("Crassula", "Crassulaceae"), ("Phalaenopsis", "Orchidaceae"), ("Tillandsia", "Bromeliaceae"), ("Goeppertia", "Marantaceae"),
                ("Begonia", "Begoniaceae"), ("Roridula", "Roridulaceae"), ("Mystery", null)];
            cases.Add(new(language, new
            {
                language, names = DictionaryNames, everyday = DictionaryEveryday, genera, families,
                species = species.Select(s => new { s.Genus, s.Species }), cultivars = cultivars.Select(c => new { c.Genus, c.Name, c.Species }),
                groups = groups.Select(g => new { g.Genus, g.Family }),
            }, new
            {
                browser.Groups, browser.Families,
                inGroup = browser.Groups.Select(g => browser.GeneraIn(g.Group)), inFamily = families.Select(browser.GeneraInFamily),
                genera = genera.Select(browser.Genus), species = species.Select(s => browser.Species(s.Genus, s.Species)),
                cultivars = cultivars.Select(c => browser.Cultivar(c.Genus, c.Name, c.Species)),
                groupOf = groups.Select(g => DictionaryGroups.Of(g.Genus, g.Family)),
            }));
        }
        Check("dictionary-pages.json", "Lay the names out by group, family, genus, species and cultivar.", cases);
    }

    [Fact]
    public void Dictionary_finds_the_same_areas()
    {
        var data = new PlantRegionData
        {
            Genera =
            [
                new GenusRegions { Name = "Hoya", Family = "Apocynaceae", Species = new Dictionary<string, string> { ["carnosa"] = "CHS JAP  TAI", ["× mix"] = "BOR", ["bare"] = "" } },
                new GenusRegions { Name = "Dracaena", Species = new Dictionary<string, string> { ["trifasciata"] = "NGA ZAI", ["trifasciata var. laurentii"] = "ZAI" } },
                new GenusRegions { Name = "Sansevieria", Now = "Dracaena" },
                new GenusRegions { Name = "Lost", Now = "Nowhere", Species = new Dictionary<string, string> { ["one"] = "DEN" } },
            ],
        };
        var book = new PlantRegionBook(data);
        (string Genus, string Species)[] asked = [("Hoya", "carnosa"), ("hoya", "CARNOSA var. compacta"), ("Hoya", "mix"), ("Hoya", "bare"),
            ("Hoya", "unknown"), ("Hoya", "carnosa f. x"), ("Hoya", "carnosa subsp. a var. b"), ("Dracaena", "trifasciata var. laurentii"),
            ("Dracaena", "trifasciata var. other"), ("Sansevieria", "trifasciata"), ("Lost", "one"), ("Nothing", "one")];
        Check("dictionary-regions.json", "Find where a species grows wild.",
            [.. asked.Select(a => new Case($"{a.Genus} {a.Species}", new { data, a.Genus, a.Species }, book.Find(a.Genus, a.Species, null)?.Areas ?? []))]);
    }

    [Fact]
    public async Task Dictionary_finds_the_same_plants_of_your_own()
    {
        var plants = new FakePlantRepository();
        var propagations = new FakePropagationRepository();
        var wishes = new FakeWishRepository();
        void Plant(int n, string? genus, string? species, Action<Plant>? with = null)
        {
            var plant = new Plant { Id = Id(n), Genus = genus, Species = species };
            with?.Invoke(plant);
            plants.Plants[plant.Id] = plant;
        }
        Plant(1, "Scindapsus", "aureus", p => p.Nickname = "Åse");
        Plant(2, "epipremnum", "Aureum", p => p.Cultivar = "'Neon'");
        Plant(3, "Epipremnum", "pinnatum", p => p.NameQualifier = NameQualifier.Sp);
        Plant(4, "Epipremnum", "aureum", p => { p.Status = PlantStatus.Died; p.GetAgain = GetAgain.Yes; });
        Plant(5, "Epipremnum", null, p => { p.Status = PlantStatus.GivenAway; p.GetAgain = GetAgain.No; });
        Plant(6, "Epipremnum", "aureum", p => p.LivesElsewhere = true);
        Plant(7, "Epipremnum", "aureum", p => p.PottedWithPlantId = Id(1));
        Plant(8, "Philodendron", "hederaceum var. oxycardium");
        Plant(9, "Philodendron", "scandens", p => p.Cultivar = "Brasil");
        Plant(10, "Philodendron", "hederaceum f. small");
        Plant(11, " ", "aureum");
        Plant(12, null, null, p => p.Nickname = "No name");
        Plant(13, "Rhaphidophora", "korthalsii");
        Plant(14, "Rhaphidophora", null);
        Plant(15, "Epipremnum", "aureum", p => p.DeletedAt = Now);
        Plant(16, "Madeupia", "nova", p => { p.Status = PlantStatus.Sold; p.GetAgain = GetAgain.Maybe; });
        Plant(17, "Epipremnum", "aureum", p => { p.NameQualifier = NameQualifier.Cf; p.Status = PlantStatus.Died; });
        void Batch(int n, string? genus, string? species, GrowingMedium medium, PropagationStage stage, Action<Propagation>? with = null)
        {
            var batch = new Propagation { Id = Id(n), Genus = genus, Species = species, Medium = medium, Stage = stage, StartedOn = new(2026, 9, 1), InitialCount = 3 };
            with?.Invoke(batch);
            propagations.Propagations[batch.Id] = batch;
        }
        Batch(30, "Epipremnum", "aureum", GrowingMedium.Water, PropagationStage.Rooting);
        Batch(31, "Epipremnum", "aureum", GrowingMedium.Water, PropagationStage.Rooted, p => { p.RootedOn = new(2026, 9, 21); p.FailedCount = 1; });
        Batch(32, "Scindapsus", "aureus", GrowingMedium.Perlite, PropagationStage.Done, p => { p.RootedOn = new(2026, 9, 12); p.PottedUpCount = 3; });
        Batch(33, "Epipremnum", "pinnatum", GrowingMedium.Perlite, PropagationStage.Failed, p => p.FailedCount = 3);
        Batch(34, "Philodendron", "hederaceum", GrowingMedium.Sphagnum, PropagationStage.Started, p => p.Cultivar = "Brasil");
        void Wish(int n, string? genus, string? species, Action<Wish>? with = null)
        {
            var wish = new Wish { Id = Id(n), Genus = genus, Species = species };
            with?.Invoke(wish);
            wishes.Wishes[wish.Id] = wish;
        }
        Wish(50, "Epipremnum", "pinnatum", w => w.Cultivar = "Cebu Blue");
        Wish(51, "Epipremnum", "aureum", w => w.GotOn = new(2026, 10, 1));
        Wish(52, "Pothos", "Aureus");

        var names = new PlantNameService(new FakePlantNameSource(DictionaryNames), plants, propagations,
            new SettingsService(new FakeSettingsRepository()), new FakeDeviceLanguages("en-GB"));
        var service = new DictionaryService(names, plants, propagations, wishes, new NameNoteService(new FakeNameNoteRepository(), names));
        (string Genus, string? Species, string? Cultivar)[] asked = [("Epipremnum", null, null), ("Epipremnum", "aureum", null),
            ("Epipremnum", "aureum", "Neon"), ("Epipremnum", "pinnatum", "Cebu Blue"), ("Epipremnum", null, "neon"),
            ("Philodendron", "hederaceum", null), ("Philodendron", "hederaceum var. oxycardium", null), ("Philodendron", "hederaceum", "Brasil"),
            ("Rhaphidophora", null, null), ("Madeupia", null, null), ("Hoya", null, null)];
        var expected = new List<object>();
        foreach (var (genus, species, cultivar) in asked)
        {
            var yours = await service.GetYoursAsync(genus, species, cultivar);
            expected.Add(new
            {
                plants = yours.Plants.Select(p => p.Id), propagations = yours.Propagations.Select(p => p.Id), wishes = yours.Wishes.Select(p => p.Id),
                had = yours.Had.Select(p => p.Id), past = yours.Past.Select(p => p.Id), getAgain = new[] { yours.GetAgain.Yes, yours.GetAgain.Maybe, yours.GetAgain.No },
                results = yours.Results.Select(r => new { medium = r.Key, r.Batches, r.Succeeded, r.Failed, r.Growing, days = r.DaysToRoot }),
                yours.HasAnything,
            });
        }
        var owned = await service.GetOwnedCountsAsync();
        Check("dictionary-yours.json", "Find the plants, propagations and wishes that go with a name.",
        [
            new("yours", new
            {
                names = DictionaryNames, plants = plants.Plants.Values, propagations = propagations.Propagations.Values, wishes = wishes.Wishes.Values,
                asked = asked.Select(a => new { a.Genus, a.Species, a.Cultivar }),
            }, new { yours = expected, genera = asked.Select(a => owned.Genus(a.Genus)), species = asked.Select(a => owned.Species(a.Genus, a.Species ?? "")) }),
        ]);
    }

    [Fact]
    public void Your_collection_is_summed_up_the_same()
    {
        var before = CultureInfo.CurrentCulture;
        var beforeUi = CultureInfo.CurrentUICulture;
        try
        {
            var cases = new List<Case>();
            foreach (var language in new[] { "en", "da" })
            {
                CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                Place[] places = [new() { Id = Id(70), Name = "Ærø" }, new() { Id = Id(71), Name = "Shelf", RoomId = Id(70) }, new() { Id = Id(72), Name = "Attic" },
                    new() { Id = Id(73), Name = "Old attic", DeletedAt = Now, MergedIntoId = Id(72) }];
                Plant Plant(int n, string? genus, string? species, int? count = null, int? place = null, LooseDate? got = null, string? nickname = null) => new()
                {
                    Id = Id(n), Genus = genus, Species = species, Count = count, PlaceId = place is { } p ? Id(p) : null, AcquiredOn = got, Nickname = nickname,
                    CreatedAt = Now.AddDays(-n),
                };
                void Add(string name, Plant[] plants, Propagation[] propagations)
                {
                    var s = CollectionSummary.From(plants, propagations, new Places(places), Today);
                    cases.Add(new($"{language} {name}", new { language, today = Today, places, plants, propagations }, new
                    {
                        s.Plants, s.Species, s.Genera, s.ByGenus, s.ByRoom, s.RootingNow, s.RootedThisYear, s.AnyPropagations,
                        longest = s.Longest is { } l ? new { l.Plant.Id, l.Since, l.YearOnly, l.MonthOnly, text = l.Text(Today) } : null,
                    }));
                }
                var gone = Plant(9, "Ficus", "lyrata", got: LooseDate.Of(2001));
                gone.Status = PlantStatus.Died;
                var away = Plant(10, "Ficus", "lyrata");
                away.LivesElsewhere = true;
                var within = Plant(11, "Ficus", "lyrata");
                within.PottedWithPlantId = Id(1);
                var removed = Plant(12, "Ficus", "lyrata");
                removed.DeletedAt = Now;
                var sp = Plant(13, "Hoya", "secret", got: LooseDate.Of(2020, 5));
                sp.NameQualifier = NameQualifier.Sp;
                Add("full", [Plant(1, "Hoya", "carnosa", 4, 71), Plant(2, " hoya ", "Carnosa ", place: 70), Plant(3, "Åbenia", "x", 2, 73),
                    Plant(4, "Zamia", "y", 2, 72), Plant(5, null, "z", 9), Plant(6, "Monstera", null, place: 99), Plant(7, "HOYA", "kerrii", 0),
                    Plant(8, "Aloe", "vera", got: LooseDate.Of(new DateOnly(2020, 5, 20))), gone, away, within, removed, sp],
                    [new() { Id = Id(30), Stage = PropagationStage.Started }, new() { Id = Id(31), Stage = PropagationStage.Rooting },
                     new() { Id = Id(32), Stage = PropagationStage.Rooted, RootedOn = new(2026, 2, 1) }, new() { Id = Id(33), Stage = PropagationStage.Done, RootedOn = new(2025, 12, 31) },
                     new() { Id = Id(34), Stage = PropagationStage.Failed }, new() { Id = Id(35), Stage = PropagationStage.Rooting, DeletedAt = Now }]);
                Add("nothing", [], []);
                Add("a year only", [Plant(1, "Hoya", null, got: LooseDate.Of(2019)), Plant(2, "Hoya", null)], []);
                Add("the same day", [Plant(1, null, null, got: LooseDate.Of(new DateOnly(2026, 9, 2)), nickname: "Zoe"), Plant(2, null, null, got: LooseDate.Of(new DateOnly(2026, 9, 2)), nickname: "Åse"),
                    Plant(3, null, null, got: LooseDate.Of(new DateOnly(2026, 9, 2)), nickname: "Bo")], []);
                Add("added this month", [Plant(1, "Hoya", null)], []);
                Add("one day short of a year", [Plant(1, "Hoya", null, got: LooseDate.Of(new DateOnly(2025, 11, 2)))], []);
            }
            Check("collection-summary.json", "Sum up what the collection is made of.", cases);
        }
        finally
        {
            CultureInfo.CurrentCulture = before;
            CultureInfo.CurrentUICulture = beforeUi;
        }
    }

    [Fact]
    public async Task Name_note_is_saved_or_asked_about_the_same()
    {
        var cases = new List<Case>();
        async Task One(string name, string? opened, string? removedBefore, Func<NameNote, NameNote?>? elsewhere, string typed, string? answer = null, string? second = null)
        {
            var repo = new FakeNameNoteRepository();
            var names = new PlantNameService(new FakePlantNameSource(DictionaryNames), new FakePlantRepository(), new FakePropagationRepository(),
                new SettingsService(new FakeSettingsRepository()), new FakeDeviceLanguages("en-GB"));
            var service = new NameNoteService(repo, names);
            NameNote Note(string text, int hours) => new()
            {
                Id = NameNote.IdFor(NameLevel.Species, "epipremnum aureum"), Level = NameLevel.Species, Key = "epipremnum aureum", Text = text,
                CreatedAt = Now.AddDays(-9), UpdatedAt = Now.AddDays(-9).AddHours(hours),
            };
            NameNote? before = opened is not null ? Note(opened, 0) : null;
            if (removedBefore is not null)
            {
                before = Note(removedBefore, 1);
                before.DeletedAt = before.UpdatedAt;
            }
            if (before is not null)
                repo.Notes[before.Id] = before;
            var beforeJson = before is null ? null : (object)Json(before);
            // The old name finds the note on the one it goes by now
            var shown = await service.GetAsync(NameLevel.Species, "Scindapsus", "aureus");
            // The browser gives a page a copy, so what the page shows is never the stored note itself
            if (shown is not null)
            {
                shown = new()
                {
                    Id = shown.Id, Level = shown.Level, Key = shown.Key, Text = shown.Text, CreatedAt = shown.CreatedAt, UpdatedAt = shown.UpdatedAt,
                };
            }
            var sheet = await service.EditAsync(shown, NameLevel.Species, "Scindapsus", "aureus", null);
            if (elsewhere is not null)
            {
                var changed = elsewhere(Note(opened ?? removedBefore ?? "", 5));
                repo.Notes.Clear();
                if (changed is not null)
                    repo.Notes[changed.Id] = changed;
            }
            var stored = repo.Notes.Values.SingleOrDefault() is { } s ? (object)Json(s) : null;
            var outcome = await service.SaveAsync(sheet, typed);
            string? asked = sheet.Edit.IsGone ? "Deleted" : sheet.Edit.Conflicts.Count > 0 ? "Newer" : null;
            foreach (var given in new[] { answer, second }.OfType<string>())
            {
                Assert.True(sheet.Edit.IsAsking);
                if (given == "BringBack")
                    sheet.Edit.BringBack();
                else
                    sheet.Edit.Conflicts.Single().Choice = Enum.Parse<EditChoice>(given);
                outcome = await service.SaveAsync(sheet, typed);
            }
            var after = repo.Notes.Values.SingleOrDefault();
            cases.Add(new(name, new { genus = "Scindapsus", species = "aureus", before = beforeJson, stored, typed, answer, second }, new
            {
                asked, outcome.Saved, note = after is null ? null : new { after.Id, after.Level, after.Key, after.Text, removed = after.IsDeleted },
            }));
        }
        NameNote Removed(NameNote note)
        {
            note.DeletedAt = note.UpdatedAt;
            return note;
        }
        NameNote With(NameNote note, string text)
        {
            note.Text = text;
            return note;
        }
        await One("first note", null, null, null, "  Likes it warm \n");
        await One("nothing typed", null, null, null, "  ");
        await One("change", "Old", null, null, "New");
        await One("no change", "Old", null, null, " Old ");
        await One("empty it", "Old", null, null, "");
        await One("over one removed before", null, "Gone", null, "Back");
        await One("removed again after that", null, "Gone", Removed, "Back");
        await One("removed again and brought back", null, "Gone", Removed, "Back", "BringBack");
        await One("removed again, brought back as written here", null, "Gone", Removed, "Back", "BringBack", "Mine");
        await One("removed again, brought back as it was", null, "Gone", Removed, "Back", "BringBack", "Newer");
        await One("removed while writing", "Old", null, Removed, "New");
        await One("removed while writing, brought back", "Old", null, Removed, "New", "BringBack");
        await One("changed and removed while writing, brought back", "Old", null, n => Removed(With(n, "Theirs")), "New", "BringBack");
        await One("changed and removed while writing, brought back as written here", "Old", null, n => Removed(With(n, "Theirs")), "New", "BringBack", "Mine");
        await One("removed while emptying it", "Old", null, Removed, "");
        await One("gone from the store", "Old", null, _ => null, "New");
        await One("changed elsewhere", "Old", null, n => With(n, "Theirs"), "Mine");
        await One("changed elsewhere, mine", "Old", null, n => With(n, "Theirs"), "Mine", "Mine");
        await One("changed elsewhere, theirs", "Old", null, n => With(n, "Theirs"), "Mine", "Newer");
        await One("changed elsewhere only", "Old", null, n => With(n, "Theirs"), "Old");
        await One("changed to the same", "Old", null, n => With(n, "Same"), "Same");
        await One("changed elsewhere, emptied here", "Old", null, n => With(n, "Theirs"), "");
        await One("written elsewhere first", null, null, n => With(n, "Theirs"), "Mine");
        await One("written elsewhere, nothing typed", null, null, n => With(n, "Theirs"), "");
        Check("name-note-edits.json", "Save what was written on a name after the note changed somewhere else.", cases);
    }
}
