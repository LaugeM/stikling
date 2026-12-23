using Stikling.Core.Models;
using Stikling.Core.Names;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Name_search_answers_the_same()
    {
        var names = new PlantNameData
        {
            Genera =
            [
                new GenusNames { Name = "Alocasia", Species = ["× mortfontanensis", "zebrina"], Cultivars = [new("Polly")] },
                new GenusNames { Name = "Crassula", Species = ["ovata", "perforata"] },
                new GenusNames
                {
                    Name = "Dracaena", Species = ["fragrans", "trifasciata"],
                    Cultivars = [new("Moonshine", "trifasciata")],
                },
                new GenusNames
                {
                    Name = "Epipremnum", Species = ["aureum", "pinnatum"],
                    Cultivars = [new("Marble Queen", "aureum"), new("N'Joy", "aureum")],
                },
                new GenusNames { Name = "Hoya", Species = ["carnosa", "obovata"] },
                new GenusNames { Name = "Pachira", Species = ["aquatica"] },
                new GenusNames { Name = "Philodendron", Species = ["hederaceum"] },
                new GenusNames { Name = "Pothos", Species = ["scandens"] },
                new GenusNames
                {
                    Name = "Sansevieria", Now = "Dracaena",
                    Synonyms = new Dictionary<string, string> { ["trifasciata"] = "Dracaena trifasciata" },
                },
                new GenusNames { Name = "Thaumatophyllum", Now = "Philodendron" },
            ],
        };
        var english = new EverydayNameData
        {
            Language = "en",
            Plants =
            [
                new("Crassula", "ovata", null, ["Jade plant", "Money tree"], Common: true),
                new("Dracaena", "trifasciata", null, ["Snake plant", "Mother-in-law's tongue"], Common: true),
                new("Epipremnum", "aureum", null, ["Pothos", "Devil's ivy"], Common: true),
                new("Epipremnum", "aureum", "Marble Queen", ["Marble queen pothos"]),
                new("Hoya", null, null, ["Wax plant"], Common: true),
                new("Hoya", "carnosa", null, ["Hoya carnosa", "Porcelain flower"]),
                new("Pachira", "aquatica", null, ["Money tree"]),
            ],
        };
        var danish = new EverydayNameData
        {
            Language = "da",
            Plants =
            [
                new("Crassula", "ovata", null, ["Pengetræ"]),
                new("Dracaena", "trifasciata", null, ["Svigermors tunge"]),
                new("Epipremnum", "aureum", null, ["Gyldenranke"]),
            ],
        };
        Plant[] plants =
        [
            new() { Genus = "Crassula", Species = "perforata" },
            new() { Genus = "Hoya", Species = "carnosa", Cultivar = "'Home Made'" },
        ];
        var files = new[] { english, danish };
        var used = plants.Select(p => new { p.Genus, p.Species, p.Cultivar }).ToList();
        var cases = new List<Case>
        {
            new("shared", new { kind = "shared", data = new { names.Genera }, everyday = files, used }, null),
        };
        (string Text, string Shown, int Max)[] queries =
        [
            ("snake", "en", 8),
            ("snake plant", "en", 8),
            ("tongue", "en", 8),
            ("mother in law", "en", 8),
            ("mother-in-law", "en", 8),
            ("dracaena tri", "en", 8),
            (" DRACAENA   TRI ", "en", 8),
            ("Sansevieria tri", "en", 8),
            ("sansevieria", "en", 8),
            ("pothos", "en", 8),
            ("crassula", "en", 8),
            ("perforata", "en", 8),
            ("home", "en", 8),
            ("svigermor", "da", 8),
            ("svigermors tunge", "da", 8),
            ("PENGETRÆ", "da", 8),
            ("pengetræ", "da", 8),
            ("'Marble Queen'", "en", 8),
            ("marble queen", "en", 8),
            ("marble queen pothos", "en", 8),
            ("dracaena trifasciata 'Moonshine'", "en", 8),
            ("moonshine", "en", 8),
            ("mort", "en", 8),
            ("× mort", "en", 8),
            ("alocasia × mortfontanensis", "en", 8),
            ("s", "en", 8),
            ("æ", "da", 8),
            (" ", "en", 8),
            ("   ", "en", 8),
            ("zz", "en", 8),
            ("not a plant", "en", 8),
            ("n joy", "en", 8),
            ("n’joy", "en", 8),
            ("thaumatophyllum", "en", 8),
            ("philodendron", "en", 8),
            ("wax plant", "en", 8),
            ("snake", "en", 1),
            ("pothos", "en", 2),
        ];
        for (var i = 0; i < queries.Length; i++)
        {
            var (text, shown, max) = queries[i];
            var suggester = new NameSuggester(new PlantDictionary(names, files, shown), plants, []);
            var expected = suggester.Search(text, max)
                .Select(s => new { s.Genus, s.Species, s.Cultivar, s.Formerly, s.Everyday }).ToList();
            cases.Add(new($"search {i + 1}: {text}", new { kind = "search", text, shown, max }, expected));
        }
        Check("name-search.json", "What the name search box finds, in the web's order, for everyday and botanical names.", cases);
    }
}
