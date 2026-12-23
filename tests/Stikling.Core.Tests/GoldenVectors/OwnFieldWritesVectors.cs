using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Fields;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Plants;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Own_field_writes_match_the_records_the_service_saves() => OwnFieldWritesSupport.Run();

    private static class OwnFieldWritesSupport
    {
        private static readonly Guid FieldId = Id(101);
        private static readonly DateTimeOffset Before = RoundNow.AddDays(-1);

        // These repositories capture real service calls and merge changed typed properties into the stored rows.
        private abstract class Rows<T>(string kind, List<object> writes) where T : Entity
        {
            private readonly Dictionary<Guid, JsonElement> rows = [];
            public void Seed(JsonElement row) => rows.Add(row.GetProperty("id").GetGuid(), row);
            protected List<T> All() => rows.OrderBy(x => x.Key.ToString(), StringComparer.Ordinal).Select(x => Read<T>(x.Value)).ToList();
            public Task<IReadOnlyList<T>> GetAllAsync() => Task.FromResult<IReadOnlyList<T>>(All().Where(x => !x.IsDeleted).ToList());
            public Task<T?> GetAsync(Guid id) => Task.FromResult(rows.TryGetValue(id, out var raw) && Read<T>(raw) is { IsDeleted: false } live ? live : null);
            public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(rows.TryGetValue(id, out var raw) && Read<T>(raw).IsDeleted);
            protected abstract IReadOnlyList<string> Validate(T item);
            public Task SaveAsync(T item)
            {
                if (Validate(item).Count != 0) throw new InvalidOperationException();
                if (item.CreatedAt == default) item.CreatedAt = RoundNow;
                item.TouchUpdatedAt(RoundNow);
                Capture(item);
                return Task.CompletedTask;
            }
            public async Task DeleteAsync(Guid id)
            {
                if (await GetAsync(id) is not { } item) return;
                item.TouchUpdatedAt(RoundNow);
                item.DeletedAt = item.UpdatedAt;
                Capture(item);
            }
            private void Capture(T item)
            {
                var after = Json(item);
                if (rows.TryGetValue(item.Id, out var raw))
                {
                    var before = Json(Read<T>(raw));
                    var merged = JsonNode.Parse(raw.GetRawText())!.AsObject();
                    foreach (var prop in after.EnumerateObject())
                        if (!before.TryGetProperty(prop.Name, out var old) || !JsonElement.DeepEquals(old, prop.Value))
                            merged[prop.Name] = JsonNode.Parse(prop.Value.GetRawText());
                    after = Json(merged);
                }
                rows[item.Id] = after;
                writes.Add(new { kind, record = after });
            }
        }

        private sealed class Fields(List<object> writes) : Rows<OwnField>("ownFields", writes), IOwnFieldRepository
        {
            protected override IReadOnlyList<string> Validate(OwnField field) => field.Validate();
            public Task<IReadOnlyList<OwnField>> GetStoredAsync() => Task.FromResult<IReadOnlyList<OwnField>>(All());
        }
        private sealed class Plants(List<object> writes) : Rows<Plant>("plants", writes), IPlantRepository
        {
            protected override IReadOnlyList<string> Validate(Plant plant) => plant.Validate(DateOnly.FromDateTime(RoundNow.UtcDateTime));
        }

        private static JsonElement Field(string kind = "Text", string name = "Label", string[]? choices = null,
            bool link = false, bool several = false, Guid? id = null, bool dead = false) => Json(new {
                id = id ?? FieldId, name, kind, choices = choices ?? [], isLink = link, severalPicks = several,
                updatedAt = Before, createdAt = Before, deletedAt = dead ? Before : (DateTimeOffset?)null, future = new { preserve = 42 } });
        private static JsonElement PlantRow(int n, string? value, bool dead = false)
        {
            Dictionary<Guid, string> own = new() { [Id(102)] = "untouched" };
            if (value is not null) own.Add(FieldId, value);
            return Json(new { id = Id(n), nickname = "Synthetic", ownFields = own, updatedAt = Before, createdAt = Before,
                deletedAt = dead ? Before : (DateTimeOffset?)null, future = new { preserve = 43 } });
        }

        public static async Task Run()
        {
            List<Case> cases = [];
            async Task Example(string name, string action, string? value = null, string? from = null,
                string kind = "Text", string[]? choices = null, bool flag = false,
                JsonElement[]? fields = null, JsonElement[]? plants = null, Guid[]? selected = null, CollectionRole role = CollectionRole.Editor, string culture = "en-US")
            {
                fields ??= [Field()]; plants ??= []; selected ??= [Id(201), Id(202)];
                List<object> writes = [];
                var fs = new Fields(writes); var ps = new Plants(writes);
                foreach (var row in fields) fs.Seed(row);
                foreach (var row in plants) ps.Seed(row);
                var service = new OwnFieldService(fs, ps);
                var refused = false;
                object? result = null;
                var previousCulture = CultureInfo.CurrentCulture;
                try
                {
                    CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(culture);
                    if (!HelperSync.MaySend(action == "value" ? "plants" : "ownFields", Json(new { }), new MemberAccess(RoundPerson, role, false, false)))
                        throw new InvalidOperationException();
                    switch (action)
                    {
                        case "add": result = (await service.AddAsync(value!, Enum.Parse<OwnFieldKind>(kind), choices, flag, flag)).Id; break;
                        case "rename": await service.RenameAsync(FieldId, value!); break;
                        case "kind": await service.SetKindAsync(FieldId, Enum.Parse<OwnFieldKind>(kind)); break;
                        case "link": await service.SetLinkAsync(FieldId, flag); break;
                        case "several": await service.SetSeveralPicksAsync(FieldId, flag); break;
                        case "addChoice": await service.AddChoiceAsync(FieldId, value!); break;
                        case "removeChoice": await service.RemoveChoiceAsync(FieldId, value!); break;
                        case "renameChoice": result = await service.RenameChoiceAsync(FieldId, from!, value!); break;
                        case "remove": await service.RemoveAsync(FieldId); break;
                        case "value": result = await service.SetValueAsync(selected, FieldId, value); break;
                        default: throw new ArgumentOutOfRangeException(nameof(action));
                    }
                }
                catch (InvalidOperationException) { refused = true; }
                catch (JsonException) { refused = true; }
                finally { CultureInfo.CurrentCulture = previousCulture; }
                cases.Add(new Case(name, new { action, culture, value, from, kind, choices, flag, fields, plants, selected, fieldId = FieldId,
                    now = RoundNow, personId = RoundPerson, role = role.ToString() }, new { refused, result, writes }));
            }

            await Example("A new field gets the shared name-based id and tidy choices.", "add", " Ångström ", kind: "Choice", choices: [" Short ", "SHORT", "", "Tall"], flag: true);
            await Example("A live field of the same name is returned even if the spelling differs.", "add", " label ");
            await Example("A renamed and removed field comes back under its old id.", "add", " LABEL ", kind: "Date", fields: [Field(dead: true)]);
            await Example("A stripped tombstone is restored under its deterministic id.", "add", "Leaf", fields: [Json(new { id = OwnField.IdFor("Leaf"), updatedAt = Before, deletedAt = Before, future = 5 })]);
            await Example("Invalid proposed choices are refused even if the name exists.", "add", "Label", choices: [new string('a', 41)]);
            await Example("An empty field name is refused.", "add", "  ");
            await Example("Renaming keeps unknown information.", "rename", " New ");
            await Example("Renaming to the same spelling writes nothing.", "rename", " Label ");
            await Example("Another live name cannot be reused.", "rename", " Twin ", fields: [Field(), Field(name: "twin", id: Id(109))]);
            await Example("A missing field cannot be renamed.", "rename", "x", fields: []);
            await Example("Choices are seeded from live plant values in name order.", "kind", kind: "Choice",
                plants: [PlantRow(203, "c\na"), PlantRow(202, "B\nA"), PlantRow(201, "gone", true), PlantRow(204, new string('x', 41))]);
            await Example("Switching kind keeps existing choices and leaves old plant values alone.", "kind", kind: "Number", fields: [Field("Choice", choices: ["old"])]);
            await Example("An unchanged kind does not rewrite a field.", "kind");
            await Example("A link flag can be stored on any kind.", "link", flag: true, fields: [Field("Date")]);
            await Example("An unchanged link flag leaves the record alone.", "link");
            await Example("Multiple picks can be enabled.", "several", flag: true);
            await Example("An unchanged multiple picks flag writes nothing.", "several");
            await Example("A new choice is trimmed.", "addChoice", " Second ");
            await Example("A duplicate choice keeps its spelling.", "addChoice", " A ", fields: [Field(choices: ["a"])]);
            await Example("An empty choice is refused.", "addChoice", " ");
            await Example("More than fifty choices are refused.", "addChoice", "51", fields: [Field(choices: Enumerable.Range(1, 50).Select(x => x.ToString()).ToArray())]);
            await Example("A removed choice stays on its plants.", "removeChoice", " a ", fields: [Field(choices: ["A", "B"])], plants: [PlantRow(201, "A")]);
            await Example("Removing an unknown choice writes nothing.", "removeChoice", "A");
            await Example("Merging choices updates the matching plants in storage order.", "renameChoice", " green ", "old",
                fields: [Field("Choice", choices: ["Other", "Old", "Green"])], plants: [PlantRow(202, "Old"), PlantRow(201, "OLD\nGreen\nExtra\nOther"), PlantRow(203, "old", true)]);
            await Example("A stale choice on a plant can be renamed.", "renameChoice", "New", "old", plants: [PlantRow(201, "old"), PlantRow(202, "other")]);
            await Example("A blank target cannot replace a choice.", "renameChoice", " ", "old");
            await Example("An overlong rewrite is refused before any record changes.", "renameChoice", new string('q', 40), "Y",
                fields: [Field(choices: ["Y"])], plants: [PlantRow(201, "Y"), PlantRow(202, "Y\n" + new string('p', 188))]);
            await Example("Removing a field leaves plant values untouched.", "remove", plants: [PlantRow(201, "keep")]);
            await Example("Removing an already removed field writes nothing.", "remove", fields: [Field(dead: true)]);
            await Example("Only selected live plants with a changed value are saved.", "value", " new ",
                plants: [PlantRow(204, "old"), PlantRow(203, "old", true), PlantRow(202, "new"), PlantRow(201, "old")], selected: [Id(201), Id(201), Id(202), Id(203)]);
            await Example("Clearing a value removes only that field.", "value", " ", plants: [PlantRow(201, "before"), PlantRow(202, null)]);
            await Example("An unknown future field kind is treated as text.", "value", " value ", fields: [Field("FutureKind")], plants: [PlantRow(201, null)]);
            await Example("Multiple picks keep their first spelling and follow choice order.", "value", "Other\na\n b\nA\n",
                fields: [Field("Choice", choices: ["B", "A"], several: true)], plants: [PlantRow(201, null)]);
            foreach (var s in new[] {"shop.dk/item", "www.unlisted.xy", "Hoya.pubi", "v1.2", "x.yz/path", "not a.site", "mailto:a@shop.dk", "-bad.dk", "a..dk"})
                await Example($"Link input '{s}' follows the web address rules.", "value", s, fields: [Field(link: true)], plants: [PlantRow(201, null)]);
            foreach (var s in new[] {"-12,50001","+0.00005","-0.00005","3.","1e2","1.2.3","79228162514264337593543950335","79228162514264337593543950336","0.000049999999999999999999999999999999"})
                await Example($"Number input '{s}' follows decimal parsing and rounding.", "value", s, fields: [Field("Number")], plants: [PlantRow(201, null)]);
            foreach (var s in new[] {"2024-02-29","2025-02-29","0000-01-01","2026-1-01"})
                await Example($"Date input '{s}' follows calendar validation.", "value", s, fields: [Field("Date")], plants: [PlantRow(201, null)]);
            await Example("Overlong text is refused.", "value", new string('x', 201), plants: [PlantRow(201, null)]);
            await Example("A helper cannot edit a field.", "rename", "No", role: CollectionRole.Helper);
            await Example("A viewer cannot write plant values.", "value", "No", plants: [PlantRow(201, null)], role: CollectionRole.Viewer);
            foreach (var culture in new[] { "da-DK", "en-US" })
            {
                await Example($"The culture {culture} decides whether Aal already exists.", "add", "Aal", fields: [Field(name: "Ål")], culture: culture);
                foreach (var spelling in new[] { "AAl", "aAl", "aaL" })
                    await Example($"The culture {culture} compares ring-a to {spelling}.", "add", spelling, fields: [Field(name: "Ål")], culture: culture);
                await Example($"The culture {culture} compares the micro sign to Greek mu.", "add", "µ", fields: [Field(name: "μ")], culture: culture);
                await Example($"The culture {culture} chooses which multiple picks survive.", "value", "aal\nÅl\nµ\nμ",
                    fields: [Field("Choice", choices: ["μ", "Ål"], several: true)], plants: [PlantRow(201, null)], culture: culture);
                await Example($"Renaming a choice respects {culture} spelling and merges.", "renameChoice", "Aal", "old",
                    fields: [Field("Choice", choices: ["old", "Ål"], several: true)], plants: [PlantRow(201, "old\nÅl")], culture: culture);
            }
            foreach (var (key, token) in new (string, string)[] {
                ("lowestTemperature", "40.000000000000000001"), ("lowestTemperature", "-60.000000000000000001"),
                ("lowestTemperature", "39.999999999999999999"), ("lowestTemperature", "4e1"), ("lowestTemperature", "-60"),
                ("pricePaid", "1e60"), ("pricePaid", "1.25e2"), ("pricePaid", "\"2.5e+1\""),
                ("pricePaid", "-1e-27"), ("pricePaid", "-1e-35"), ("reservoirFillCm", "1e-35"),
                ("pricePaid", "79228162514264337593543950335"), ("soldPrice", "79228162514264337593543950336"),
                ("medium", "\"lEcA\""), ("origin", "\"gift\""), ("origin", "3"), ("status", "101"),
                ("status", "\"active\""), ("status", "\"NotAStatus\""), ("count", "\"2\""), ("count", "\"0\""),
                ("count", "\"many\""), ("count", "\"2.0\""), ("count", "\"2147483648\"") })
            {
                var plant = JsonNode.Parse(PlantRow(201, "old").GetRawText())!.AsObject();
                plant[key] = JsonNode.Parse(token);
                await Example($"A plant storing {key} as {token} follows the web reader and validation.", "value", "new", plants: [Json(plant)]);
            }
            Check("own-field-writes.json", "Apply the field or plant action and compare the result and all stored writes in order. New field keys follow the web order; edits preserve unknown fields.", cases);
        }
    }
}
