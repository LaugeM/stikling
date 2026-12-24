using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Plants;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Tags_screen_reads_tags_and_the_plants_to_pick()
    {
        var before = CultureInfo.CurrentCulture;
        var beforeUi = CultureInfo.CurrentUICulture;
        try
        {
            var cases = new List<Case>();
            foreach (var language in new[] { "en", "da" })
            {
                CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                var names = new[] { "Aal", "Ål", "aAl", "A-b", "Ab", "A b", "a/b", "a.b",
                    "Oeuf", "Œuf", "Straße", "Strasse", "Æble", "Aeble", "Café", "Cafe\u0301", "Quiet" };
                List<Plant> plants = [.. names.Select((n, i) => new Plant { Id = Id(i + 1), Nickname = n, Tags = [n] })];
                plants[0].Tags.AddRange(["  On   shelf ", "on shelf", "\u0085", ""]);
                plants[1].Tags.Add("ON SHELF");
                plants.Add(new() { Id = Id(80), Nickname = "Gone", Tags = ["On shelf", "Only on gone"], Status = PlantStatus.GivenAway });
                plants.Add(new() { Id = Id(81), Nickname = "Elsewhere", Tags = ["Elsewhere"], LivesElsewhere = true });
                plants.Add(new() { Id = Id(82), Nickname = "Potted in", Tags = ["Potted in"], PottedWithPlantId = Id(1) });
                plants.Add(new() { Id = Id(83), Nickname = "Deleted", Tags = ["Removed"], DeletedAt = Now });
                plants.Add(new() { Id = Id(84), NameQualifier = NameQualifier.Unknown });
                plants.Add(new() { Id = Id(85), Genus = "hoya", Species = "CARNOSA" });
                string[] searches = ["", "  ", "Ål", "aAl", "cafÉ", " cafe\u0301 ", "Æ", "STRASSE", "a-b", "no such plant"];
                var active = plants.Where(p => !p.IsDeleted && p.InCollection)
                    .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase).ToList();
                var input = new { language, plants = plants.Select(p => new { p.Id,p.Nickname,p.Genus,p.Species,p.NameQualifier,
                    p.Tags,p.Status,p.PottedWithPlantId,p.LivesElsewhere,p.DeletedAt }), searches };
                cases.Add(new(language, input, new { tags = PlantTags.InUse(plants),
                    active = active.Select(p => new { p.Id, name = p.DisplayName }).ToArray(),
                    hits = searches.Select(q => active.Where(p => string.IsNullOrWhiteSpace(q) ||
                        p.DisplayName.Contains(q.Trim(), StringComparison.CurrentCultureIgnoreCase)).Select(p => p.Id).ToArray()).ToArray() }));
            }
            Check("tags-screen.json", "Read tag counts and active plant choices and filter their display names in the web culture.", cases);
        }
        finally { CultureInfo.CurrentCulture = before; CultureInfo.CurrentUICulture = beforeUi; }
    }

    [Fact]
    public async Task Tags_screen_review_reads_existing_numeric_fields_before_writes()
    {
        var cases = new List<Case>();
        async Task<object> Action(JsonElement input, bool rename)
        {
            var plant = Read<Plant>(input);
            var plants = new FakePlantRepository();
            plants.Plants[plant.Id] = plant;
            var history = new FakeTimelineRepository();
            var service = new PlantService(plants, history, Time);
            var changed = rename
                ? await service.RenameTagAsync("Old", "New")
                : await service.AddTagsAsync(plant.InCollection ? [plant] : [], ["New"]);
            return new { changed, tags = plant.Tags, history = history.Entries.Count };
        }
        async Task Add(string name, string field, object? value)
        {
            var row = Json(new Dictionary<string, object?>
            {
                ["id"] = Id(1), ["Nickname"] = "Mina", ["Tags"] = new[] { "Old" },
                ["future"] = "keep me", [field] = value
            });
            var input = new { row, checkPicker = field.Equals("status", StringComparison.OrdinalIgnoreCase) };
            object result;
            try
            {
                var plant = Read<Plant>(row);
                result = new { accepted = true, active = plant.InCollection,
                    add = await Action(row, rename: false), rename = await Action(row, rename: true) };
            }
            catch (JsonException)
            {
                result = new { accepted = false };
            }
            cases.Add(new(name, input, result));
        }

        await Add("Price as text", "pricePaid", "2.50");
        await Add("Price as a number", "pricePaid", 2.50m);
        await Add("Price with a different spelling", "PRICEpAid", "2.50");
        await Add("Price with a leading sign", "pricePaid", "+2.50");
        await Add("Price with a missing whole part", "pricePaid", ".5");
        await Add("Price with a trailing point", "pricePaid", "5.");
        await Add("Price with leading zeroes", "pricePaid", "002.50");
        await Add("Price with an exponent", "pricePaid", "25e-1");
        await Add("Price as whitespace padded text", "pricePaid", " 2.50 ");
        await Add("Price with a suffix", "pricePaid", "2f");
        await Add("Price with a hexadecimal prefix", "pricePaid", "0x1.0p0");
        await Add("Price above the largest decimal", "pricePaid", "79228162514264337593543950336");
        await Add("Another decimal field as text", "soldPrice", "5.00");
        await Add("Status as Arabic Indic zero", "status", "٠");
        await Add("Status as ASCII zero", "status", "0");
        await Add("Status as padded ASCII zero", "status", " 0 ");
        await Add("Status as a JSON number", "status", 0);
        await Add("Status with fractional text", "status", "0.0");
        await Add("Status with another case", "status", "aCtIvE");
        await Add("Future status as number", "status", 101);
        await Add("Future status as text", "status", "101");
        await Add("Future status as non ASCII digits", "status", "١٠١");
        Check("tags-screen-review.json", "Read a plant with a legacy quoted decimal or status before adding and renaming a tag.", cases);
    }
}
