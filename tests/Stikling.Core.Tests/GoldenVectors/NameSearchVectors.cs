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
                // Made up names that tie on every key but the one their query is about
                new GenusNames { Name = "Qolda", Now = "Qnewa" },
                new GenusNames { Name = "Qoldb", Species = ["wwwwwwww"] },
                new GenusNames { Name = "Qculx", Species = ["wwwwwwww"], Cultivars = [new("Aa")] },
                new GenusNames { Name = "Qcomb", Species = ["a", "wwwww"] },
                new GenusNames { Name = "Qknow", Species = ["a", "wwwww"] },
                new GenusNames { Name = "Qlen", Species = ["aaaaaaa", "bb"] },
                new GenusNames { Name = "Qevex", Species = ["aa"] },
                new GenusNames { Name = "Qtie", Species = ["bb", "aa"] },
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
                new("Qculx", null, "Bb", ["Qculx with a long everyday name"]),
                new("Qcomb", "a", null, ["Jolly one"]),
                new("Qcomb", "wwwww", null, ["Jolly two"], Common: true),
                new("Qknow", "wwwww", null, ["Jolly three"]),
                new("Qzed", "a", null, ["Qran with a long name"]),
                new("Qzed", "b", null, ["Jolly four", "Qran b"]),
                new("Qevex", "aa", null, ["Jolly five"]),
                new("Qzed", "d", null, ["Qevex yy"]),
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
            // Your own names: the most used first, then A to Z, and those that start with what's typed first
            new() { Genus = "Qown", Species = "cc" },
            new() { Genus = "Qown", Species = "bb" },
            new() { Genus = "Qown", Species = "aa" },
            new() { Genus = "Qown", Species = "yy" },
            new() { Genus = "Qown", Species = "yy" },
            new() { Genus = "Zed", Species = "qownb", Cultivar = "Qowna" },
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
            ("qold", "en", 8),
            ("qcul", "en", 8),
            ("qcom", "en", 8),
            ("qkno", "en", 8),
            ("qran", "en", 8),
            ("qlen", "en", 8),
            ("qeve", "en", 8),
            ("qtie", "en", 8),
            ("qown", "en", 8),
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
