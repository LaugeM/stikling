using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Edits;
using Stikling.Core.Models;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task A_form_is_put_together_with_a_newer_version()
    {
        Check("form-edits.json", "A form saved after its record was changed elsewhere, with what is stored or asked at each save.",
            await FormEditExamples.BuildAsync());
    }

    private static class FormEditExamples
    {
        private static readonly string[] Fields = ["nickname", "notes", "quarantinedSince", "quarantineDays", "tags", "ownFields", "pricePaid"];
        private static readonly string[][] Groups = [["quarantinedSince", "quarantineDays"]];
        private static readonly string[] Sets = ["tags"];
        private static readonly string[] Keyed = ["ownFields"];

        /// <summary>One press on Save. <paramref name="Picks"/> answers what the save before it asked.</summary>
        private sealed record Save(Action<Plant> Typed, Action<Plant> Elsewhere, params (string Field, EditChoice Choice)[] Picks);

        public static async Task<List<Case>> BuildAsync()
        {
            var (first, second) = (Id(201), Id(202));
            const EditChoice mine = EditChoice.Mine;
            const EditChoice newer = EditChoice.Newer;
            return
            [
                await CaseAsync("Changes to different fields go together.", _ => { }, [],
                    new Save(p => p.Nickname = "Typed", p => p.Notes = "Newer")),
                await CaseAsync("A field cleared elsewhere stays cleared.", _ => { }, [],
                    new Save(p => p.Nickname = "Typed", p => p.Notes = null)),
                await CaseAsync("The same change in both places is no question.", _ => { }, [],
                    new Save(p => p.Nickname = "Same", p => p.Nickname = "Same")),
                await CaseAsync("Spaces and line endings are no change.", p => p.Notes = "One\nTwo", [],
                    new Save(p => p.Notes = " One\r\nTwo ", p => p.Notes = "Newer")),
                await CaseAsync("A field changed in both places is asked about, and the typed value can be kept.", _ => { }, [],
                    new Save(p => p.Nickname = "Typed", p => p.Nickname = "Newer"),
                    new Save(p => p.Nickname = "Typed", p => p.Nickname = "Newer", ("nickname", mine))),
                await CaseAsync("The newer value can be picked.", _ => { }, [],
                    new Save(p => p.Nickname = "Typed", p => p.Nickname = "Newer"),
                    new Save(p => p.Nickname = "Typed", p => p.Nickname = "Newer", ("nickname", newer))),
                await CaseAsync("One of two questions left open is asked again with the other answered.", _ => { }, [],
                    new Save(p => (p.Nickname, p.Notes) = ("Typed", "Typed"), p => (p.Nickname, p.Notes) = ("Newer", "Newer")),
                    new Save(p => (p.Nickname, p.Notes) = ("Typed", "Typed"), p => (p.Nickname, p.Notes) = ("Newer", "Newer"), ("nickname", mine))),
                await CaseAsync("A newer value than the one that was answered is asked about again.", _ => { }, [],
                    new Save(p => p.Nickname = "Typed", p => p.Nickname = "Newer"),
                    new Save(p => p.Nickname = "Typed", p => p.Nickname = "Newest", ("nickname", mine))),
                await CaseAsync("Typing more after keeping what was typed is not asked about again.", _ => { }, [],
                    new Save(p => p.Nickname = "Typed", p => p.Nickname = "Newer"),
                    new Save(p => p.Nickname = "Typed more", p => p.Nickname = "Newer", ("nickname", mine))),
                await CaseAsync("Typing more after picking the newer value is asked about again.", _ => { }, [],
                    new Save(p => p.Nickname = "Typed", p => p.Nickname = "Newer"),
                    new Save(p => p.Nickname = "Typed more", p => p.Nickname = "Newer", ("nickname", newer))),
                await CaseAsync("Fields that belong together are chosen as one.", _ => { }, [],
                    new Save(p => p.QuarantineDays = 30, p => p.QuarantinedSince = Today.AddDays(-2)),
                    new Save(p => p.QuarantineDays = 30, p => p.QuarantinedSince = Today.AddDays(-2), ("quarantinedSince", mine))),
                await CaseAsync("What each side added to and took off a list goes together.", p => p.Tags = ["kept", "off here", "off there"], [],
                    new Save(p => p.Tags = ["kept", "off there", "typed"], p => p.Tags = ["kept", "off here", "newer"])),
                await CaseAsync("Each entry of a field with keys stands on its own.", p => p.OwnFields = new() { [first] = "Before", [second] = "Before" }, [],
                    new Save(p => p.OwnFields = new() { [first] = "Typed", [second] = "Before" }, p => p.OwnFields = new() { [first] = "Before", [second] = "Newer" })),
                await CaseAsync("An entry removed in the form and changed elsewhere is asked about.", p => p.OwnFields = new() { [first] = "Before", [second] = "Before" }, [],
                    new Save(p => p.OwnFields = new() { [second] = "Before" }, p => p.OwnFields = new() { [first] = "Newer", [second] = "Before" }),
                    new Save(p => p.OwnFields = new() { [second] = "Before" }, p => p.OwnFields = new() { [first] = "Newer", [second] = "Before" }, ($"ownFields/{first}", mine))),
                await CaseAsync("A newer value that doesn't fit is asked about with the reason.", p => (p.Nickname, p.Notes) = (null, null), [["nickname", "notes"]],
                    new Save(p => p.Nickname = "Typed", p => p.Notes = "Newer"),
                    new Save(p => p.Nickname = "Typed", p => p.Notes = "Newer", ("notes", newer)),
                    new Save(p => p.Nickname = "Typed", p => p.Notes = "Newer", ("notes", mine))),
                await CaseAsync("Two newer values that only fit when both are left out are asked about together.",
                    p => (p.Nickname, p.Notes, p.QuarantineDays) = (null, null, null), [["nickname", "notes"], ["nickname", "quarantineDays"]],
                    new Save(p => p.Nickname = "Typed", p => (p.Notes, p.QuarantineDays, p.Tags) = ("Newer", 20, ["newer"]))),
                await CaseAsync("A list only the newer version changed is asked about when it doesn't fit.", p => p.Nickname = null, [["nickname", "tags"]],
                    new Save(p => p.Nickname = "Typed", p => p.Tags = ["newer"]),
                    new Save(p => p.Nickname = "Typed", p => p.Tags = ["newer"], ("tags", mine))),
                await CaseAsync("The same number written in another way is no change.", p => p.PricePaid = 5m, [],
                    new Save(p => p.PricePaid = 5.0m, p => p.PricePaid = 7m)),
                await CaseAsync("The same number typed in both places is no question.", p => p.PricePaid = 5m, [],
                    new Save(p => p.PricePaid = 7.00m, p => p.PricePaid = 7m)),
                await CaseAsync("Something wrong that no newer value is to blame for is refused.", p => (p.Nickname, p.Notes) = (null, null), [["nickname", "notes"]],
                    new Save(p => (p.Nickname, p.Notes) = ("Typed", "Typed"), p => p.Tags = ["newer"]))
            ];
        }

        private static async Task<Case> CaseAsync(string name, Action<Plant> start, string[][] notBoth, params Save[] saves)
        {
            Plant Made(Action<Plant>? change = null, int minutes = 0)
            {
                var plant = new Plant
                {
                    Id = Id(200), Nickname = "Before", Notes = "Before", QuarantinedSince = Today.AddDays(-9), QuarantineDays = 14,
                    CreatedAt = Now.AddDays(-9), UpdatedAt = Now.AddMinutes(minutes)
                };
                start(plant);
                change?.Invoke(plant);
                return plant;
            }

            IReadOnlyList<string> Wrong(Plant plant)
            {
                var row = Shown(plant);
                return [.. notBoth.Where(pair => pair.All(field => row[field] is not (null or JsonArray { Count: 0 }))).Select(pair => string.Join('+', pair))];
            }

            var edit = new RecordEdit<Plant>(Made());
            var (steps, results) = (new List<object>(), new List<object>());
            foreach (var (save, index) in saves.Select((s, i) => (s, i)))
            {
                foreach (var (field, choice) in save.Picks)
                    edit.Conflicts.Single(c => NameOf(c) == field).Choice = choice;
                var (typed, stored) = (Made(save.Typed), Made(save.Elsewhere, index + 1));
                steps.Add(new { mine = Shown(typed), newer = Shown(stored), picks = save.Picks.ToDictionary(p => p.Field, p => p.Choice) });

                Plant? written = null;
                var outcome = await edit.SaveAsync(typed, _ => Task.FromResult<Plant?>(stored), (_, record) =>
                {
                    written = record;
                    return Task.CompletedTask;
                }, Wrong);

                Assert.Equal(outcome.Saved, written is not null);
                // Listed now, since the next save changes the questions
                results.Add(written is not null ? new { saved = Shown(written) }
                    : edit.Conflicts.Count == 0 ? new { refused = outcome.Errors }
                    : new { asked = edit.Conflicts.OrderBy(NameOf, StringComparer.Ordinal).Select(c => Asked(c, edit)).ToList(), reasons = outcome.Errors.Count > 0 ? outcome.Errors : edit.Reasons });
            }
            return new Case(name, new { groups = Groups, sets = Sets, keyed = Keyed, notBoth, opened = Shown(Made()), saves = steps }, results);
        }

        private static string Wire(string field) => JsonNamingPolicy.CamelCase.ConvertName(field);

        private static string NameOf(EditConflict conflict) => Wire(conflict.Fields[0]) + (conflict.Key is { } key ? "/" + key : "");

        private static object Asked(EditConflict conflict, RecordEdit edit)
        {
            JsonObject Values(Entity? side)
            {
                var row = Shown((Plant)side!);
                return new JsonObject(conflict.Fields.Select(Wire).Select(field => KeyValuePair.Create(field,
                    (conflict.Key is { } key ? row[field]?[key] : row[field])?.DeepClone())));
            }
            return new { fields = conflict.Fields.Select(Wire), conflict.Key, mine = Values(edit.Mine), newer = Values(edit.Newer), conflict.WasTyped, conflict.Choice };
        }

        private static JsonObject Shown(Plant plant)
        {
            var row = JsonSerializer.SerializeToNode(plant, JsonSerializerOptions.Web)!.AsObject();
            return new JsonObject(Fields.Select(field => KeyValuePair.Create(field, row[field]?.DeepClone())));
        }
    }
}
