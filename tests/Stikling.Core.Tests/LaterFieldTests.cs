using System.Text.Json;
using System.Text.Json.Serialization.Metadata;
using Stikling.Core.Backup;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Sync;

namespace Stikling.Core.Tests;

/// <summary>A field a later version put inside a record stays when this version saves the record.</summary>
public class LaterFieldTests
{
    private static readonly DateTimeOffset Now = new(2026, 12, 9, 12, 0, 0, TimeSpan.Zero);

    [Fact]
    public void Everything_stored_inside_a_record_has_a_place_for_later_fields()
    {
        var options = new JsonSerializerOptions(JsonSerializerDefaults.Web) { TypeInfoResolver = new DefaultJsonTypeInfoResolver() };
        var seen = new HashSet<Type>();
        var without = new SortedSet<string>();
        foreach (var kind in RecordKinds.All)
            Visit(kind.Type);

        Assert.Contains(typeof(HistoryArg), seen);
        Assert.Empty(without);

        void Visit(Type type)
        {
            if (!seen.Add(type))
                return;
            var info = options.GetTypeInfo(type);
            if (info.ElementType is { } element)
                Visit(element);
            if (info.Kind != JsonTypeInfoKind.Object)
                return;
            if (!info.Properties.Any(p => p.IsExtensionData))
                without.Add(type.Name);
            foreach (var property in info.Properties.Where(p => !p.IsExtensionData))
                Visit(property.PropertyType);
        }
    }

    [Fact]
    public void Later_fields_in_the_history_are_saved_again()
    {
        const string stored = """
            {"lines":[{"key":"MovedFromTo","args":[{"text":"Kitchen","later":1}],"later":2}],"edits":[{"text":"Old","occurredAt":"2026-01-01T00:00:00+00:00","replacedAt":"2026-01-02T00:00:00+00:00","later":3}]}
            """;

        var saved = JsonSerializer.SerializeToElement(JsonSerializer.Deserialize<TimelineEntry>(stored, BackupZip.Json), BackupZip.Json);

        var line = saved.GetProperty("lines")[0];
        Assert.Equal(1, line.GetProperty("args")[0].GetProperty("later").GetInt32());
        Assert.Equal(2, line.GetProperty("later").GetInt32());
        Assert.Equal(3, saved.GetProperty("edits")[0].GetProperty("later").GetInt32());
    }

    [Fact]
    public void Without_later_fields_they_are_written_as_before()
    {
        Assert.Equal("""{"from":"2026-11-01","to":"2026-12-01"}""", Written(new NotLoggedStretch(new(2026, 11, 1), new(2026, 12, 1))));
        Assert.Equal("""{"key":"Moved","args":[{"text":"Kitchen","enum":null,"enums":null,"number":null,"day":null}]}""",
            Written(new HistoryLine { Key = "Moved", Args = [HistoryArg.Of("Kitchen")] }));
        Assert.Equal("""{"text":"Old","occurredAt":"2026-12-09T12:00:00+00:00","replacedAt":"2026-12-09T12:00:00+00:00"}""",
            Written(new TimelineEdit { Text = "Old", OccurredAt = Now, ReplacedAt = Now }));

        static string Written<T>(T value) => JsonSerializer.Serialize(value, new JsonSerializerOptions(BackupZip.Json) { WriteIndented = false });
    }

    [Fact]
    public async Task A_stretch_not_logged_keeps_its_later_fields_when_its_days_change_and_can_be_removed()
    {
        var plants = new FakePlantRepository();
        var service = new PlantService(plants, new FakeTimelineRepository(), new FixedTime(Now));
        var plant = Read();
        await plants.SaveAsync(plant);
        // The page can hold the stretch from an earlier reading of the plant
        var shown = Read().NotLogged[0];

        await service.ChangeNotLoggedAsync(plant, shown, new(2026, 11, 5), new(2026, 12, 1));

        var changed = Assert.Single(plants.Plants[plant.Id].NotLogged);
        Assert.Equal(new NotLoggedStretch(new(2026, 11, 5), new(2026, 12, 1)), changed);
        Assert.Equal(1, changed.ExtensionData!["later"].GetInt32());

        await service.RemoveNotLoggedAsync(plant, new(changed.From, changed.To));
        Assert.Empty(plants.Plants[plant.Id].NotLogged);

        static Plant Read() => JsonSerializer.Deserialize<Plant>(
            """{"id":"11111111-1111-1111-1111-111111111111","nickname":"Fern","notLogged":[{"from":"2026-11-01","to":"2026-12-01","later":1}]}""", BackupZip.Json)!;
    }
}
