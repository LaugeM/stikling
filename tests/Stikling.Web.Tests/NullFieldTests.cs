using System.Collections;
using System.IO.Compression;
using System.Reflection;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using System.Text.Json.Serialization.Metadata;
using Stikling.Core;
using Stikling.Core.Backup;
using Stikling.Core.Flowering;
using Stikling.Core.Models;
using Stikling.Core.Sync;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>
/// A stored record with a JSON null where this version always has a value. In a list or a text it reads as an
/// empty one, and an item in a list is left out. In a number, date, choice or yes/no the record can't be read.
/// The records are made from the models, so a new kind of record or a new field is covered without a line here.
/// </summary>
public class NullFieldTests
{
    private const string Id = "11111111-1111-1111-1111-111111111111";
    private const string Kept = "kept";

    // The only fields with a null that are read as something nobody chose, and why that is meant to happen. Both
    // choices already had to read a name from a later version as something, and a null is read the same way
    private static readonly Dictionary<string, (object Value, string Reason)> ReadAsAChoice = new()
    {
        ["OwnField.kind"] = (OwnFieldKind.Text, "Every value of an own field is stored as text, so it shows whole whatever the kind was"),
        ["OwnField.for"] = (OwnFieldSubject.Plants, "Own fields are only on plants, so there is nothing else it could be"),
        ["Seller.kind"] = (SellerKind.Other, "Says that the kind isn't known"),
    };

    // The only list that may be null and reads as empty when it is, and why that is meant to happen
    private static readonly Dictionary<string, string> ReadAsEmpty = new()
    {
        ["Place.windows"] = "Null and empty both mean that no window is written down, and its converter has always read a null this way",
    };

    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web) { TypeInfoResolver = new DefaultJsonTypeInfoResolver() };
    private static readonly NullabilityInfoContext Nullability = new();

    /// <summary>Where the nulls are in the lists of a record.</summary>
    public enum Nulls
    {
        /// <summary>Every list has a null in it.</summary>
        InLists,

        /// <summary>A list that is never null is a null. The others have a null in them, so what is inside them is tried too.</summary>
        ForLists,

        /// <summary>Every list is a null, also one that may be null.</summary>
        ForNullableListsToo
    }

    public static TheoryData<string, Nulls> EveryKind()
    {
        var data = new TheoryData<string, Nulls>();
        foreach (var kind in RecordKinds.All)
        {
            foreach (var nulls in Enum.GetValues<Nulls>())
                data.Add(kind.Name, nulls);
        }
        return data;
    }

    [Theory]
    [MemberData(nameof(EveryKind))]
    public async Task Every_kind_of_record_can_be_read_from_the_device(string kind, Nulls nulls)
    {
        var type = RecordKinds.All.Single(k => k.Name == kind).Type;
        var json = Stored(type, nulls).ToJsonString();
        var browser = new UnreadableRecordTests.Browser();
        browser.Store(kind, json);
        var db = new IndexedDb(browser);

        var all = (IList)await Read(db, nameof(IndexedDb.GetAllAsync), type, kind);
        Check(Assert.Single(all.Cast<object>()), json, nulls);
        Check(await Read(db, nameof(IndexedDb.GetAsync), type, kind, Guid.Parse(Id)), json, nulls);
    }

    [Theory]
    [MemberData(nameof(EveryKind))]
    public async Task Every_kind_of_record_is_in_the_shorter_view_beside_one_that_cannot_be_read(string kind, Nulls nulls)
    {
        var type = RecordKinds.All.Single(k => k.Name == kind).Type;
        var json = Stored(type, nulls).ToJsonString();
        var browser = new UnreadableRecordTests.Browser();
        browser.Store(kind, json, """{"id":"22222222-2222-2222-2222-222222222222","createdAt":"some day"}""");
        var display = new IndexedDb(browser);
        // The shorter view reads through a second instance that knows the first
        typeof(IndexedDb).GetField("displaySource", BindingFlags.NonPublic | BindingFlags.Instance)!
            .SetValue(display, new IndexedDb(browser));

        var all = (IList)await Read(display, nameof(IndexedDb.GetAllAsync), type, kind);

        Check(Assert.Single(all.Cast<object>()), json, nulls);
    }

    [Theory]
    [MemberData(nameof(EveryKind))]
    public async Task Every_kind_of_record_can_be_read_from_a_backup(string kind, Nulls nulls)
    {
        var json = Stored(RecordKinds.All.Single(k => k.Name == kind).Type, nulls).ToJsonString();

        var data = await BackupService.ReadAsync(Backup($$"""{"app":"Stikling","version":1,"{{kind}}":[{{json}}]}"""));

        Check(Assert.Single(BackupData.Lists.Single(l => l.Kind.Name == kind).ListOrNull(data)!), json, nulls);
    }

    public static TheoryData<string> Kinds() => new(RecordKinds.All.Select(k => k.Name));

    [Theory]
    [MemberData(nameof(Kinds))]
    public async Task A_null_in_a_number_a_date_a_choice_or_a_yes_or_no_still_makes_the_record_unreadable(string kind)
    {
        var type = RecordKinds.All.Single(k => k.Name == kind).Type;
        var records = WithOneNullValue(type).ToList();
        Assert.Contains(records, r => r.Field == $"{type.Name}.createdAt");

        foreach (var (field, record) in records)
        {
            if (!field.EndsWith($"{type.Name}.id", StringComparison.Ordinal))
                record["id"] = Id;
            var browser = new UnreadableRecordTests.Browser();
            browser.Store(kind, record.ToJsonString());
            var db = new IndexedDb(browser);
            var backup = Backup($$"""{"app":"Stikling","version":1,"{{kind}}":[{{record.ToJsonString()}}]}""");

            if (ReadAsAChoice.TryGetValue(field, out var choice))
            {
                var read = Assert.Single(((IList)await Read(db, nameof(IndexedDb.GetAllAsync), type, kind)).Cast<object>());
                Assert.Equal(choice.Value, Fields(type).Single(f => $"{type.Name}.{f.Property.Name}" == field).Property.Get!(read));
                await BackupService.ReadAsync(backup);
                continue;
            }

            var error = await Xunit.Record.ExceptionAsync(() => Read(db, nameof(IndexedDb.GetAllAsync), type, kind));
            Assert.True(error is UnreadableRecordException, $"A null in {field} was read as something");
            Assert.True(await Xunit.Record.ExceptionAsync(() => BackupService.ReadAsync(backup)) is JsonException, $"A null in {field} was read from a backup");
        }
    }

    [Theory]
    [InlineData("""  "on":null,  """)]
    [InlineData("")]
    public async Task A_flowering_mark_without_a_day_is_ignored_and_never_gets_one(string on)
    {
        var json = $$"""{"id":"{{Id}}","plantId":"{{Id}}",{{on}}"stage":"InFlower","createdAt":"2026-01-01T00:00:00+00:00"}""";
        var browser = new UnreadableRecordTests.Browser();
        browser.Store(RecordKinds.FloweringMarks.Name, json);
        var marks = new IndexedDbFloweringMarkRepository(new IndexedDb(browser), TimeProvider.System);

        Assert.Empty(Flowerings.Of(await marks.GetAllAsync(), Guid.Parse(Id), new DateOnly(2026, 2, 1)));

        await marks.DeleteAsync(Guid.Parse(Id));
        var deleted = Assert.IsType<FloweringMark>(Assert.Single(browser.Put));
        Assert.True(deleted.IsDeleted);
        AssertHasNoDay(deleted);

        var data = await BackupService.ReadAsync(Backup($$"""{"app":"Stikling","version":1,"floweringMarks":[{{json}}]}"""));
        AssertHasNoDay(Assert.Single(data.FloweringMarks));

        static void AssertHasNoDay(FloweringMark mark) =>
            Assert.Equal(JsonValueKind.Null, JsonSerializer.SerializeToElement(mark, Web).GetProperty("on").ValueKind);
    }

    [Fact]
    public async Task A_backup_with_a_null_record_is_turned_away_with_a_message()
    {
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            BackupService.ReadAsync(Backup("""{"app":"Stikling","version":1,"plants":[null]}""")));
    }

    [Fact]
    public async Task A_null_value_in_a_line_of_the_history_keeps_the_others_in_their_places()
    {
        var browser = new UnreadableRecordTests.Browser();
        browser.Store(RecordKinds.Timeline.Name,
            $$"""{"id":"{{Id}}","text":"Moved","lines":[{"key":"MovedFromTo","args":[null,{"text":"Kitchen"}]},null]}""");

        var entry = Assert.Single(await new IndexedDb(browser).GetAllAsync(RecordKinds.Timeline));

        Assert.Equal([null, "Kitchen"], entry.Lines![0].Args.Select(a => a.Text));
        Assert.Equal(2, entry.Lines.Count);
    }

    [Fact]
    public async Task A_later_null_under_another_spelling_empties_the_list()
    {
        var browser = new UnreadableRecordTests.Browser();
        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Id}}","traits":["Hoya"],"Traits":null}""");

        Assert.Empty(Assert.Single(await new IndexedDb(browser).GetAllAsync(RecordKinds.Plants)).Traits);
    }

    [Fact]
    public async Task What_can_be_null_stays_null()
    {
        var browser = new UnreadableRecordTests.Browser();
        browser.Store(RecordKinds.Promises.Name, $$"""{"id":"{{Id}}","state":null}""");
        browser.Store(RecordKinds.Settings.Name, $$"""{"id":"{{Id}}","roundDays":null}""");
        var db = new IndexedDb(browser);

        Assert.Null(Assert.Single(await db.GetAllAsync(RecordKinds.Promises)).State);
        Assert.Null(Assert.Single(await db.GetAllAsync(RecordKinds.Settings)).RoundDays);
    }

    [Theory]
    [InlineData("""  "photoIds":5  """)]
    [InlineData("""  "photoIds":[5]  """)]
    [InlineData("""  "photoIds":["not an id"]  """)]
    [InlineData("""  "edits":[5]  """)]
    public async Task A_list_with_something_else_in_it_still_counts_as_unreadable(string field)
    {
        var browser = new UnreadableRecordTests.Browser();
        browser.Store(RecordKinds.Timeline.Name, $$"""{"id":"{{Id}}",{{field}}}""");
        var db = new IndexedDb(browser);

        await Assert.ThrowsAsync<UnreadableRecordException>(() => db.GetAllAsync(RecordKinds.Timeline));
        await Assert.ThrowsAsync<UnreadableRecordException>(() => db.GetAsync(RecordKinds.Timeline, Guid.Parse(Id)));
    }

    [Fact]
    public async Task A_flag_for_later_without_its_day_shows_at_once()
    {
        var browser = new UnreadableRecordTests.Browser();
        browser.Store(RecordKinds.Plants.Name,
            $$"""{"id":"{{Id}}","attentionLater":{"flagSince":"2026-01-01","from":null},"attention":{"reason":null,"since":"2026-01-01"} }""");

        var plant = Assert.Single(await new IndexedDb(browser).GetAllAsync(RecordKinds.Plants));

        Assert.Equal("", plant.Attention!.Reason);
        Assert.False(AttentionLater.IsWaiting(plant.Attention, plant.AttentionLater, new DateOnly(2026, 1, 1)));
    }

    private static async Task<object> Read(IndexedDb db, string method, Type type, params object[] args)
    {
        var read = typeof(IndexedDb).GetMethods()
            .Single(m => m.Name == method && m.GetParameters()[0].ParameterType == typeof(string))
            .MakeGenericMethod(type);
        var task = (Task)read.Invoke(db, args)!;
        await task;
        return task.GetType().GetProperty("Result")!.GetValue(task)!;
    }

    private static MemoryStream Backup(string json)
    {
        var stream = new MemoryStream();
        using (var zip = new ZipArchive(stream, ZipArchiveMode.Create, leaveOpen: true))
        using (var entry = zip.CreateEntry(BackupZip.DataFile).Open())
            entry.Write(Encoding.UTF8.GetBytes(json));
        stream.Position = 0;
        return stream;
    }

    // Every null reads as empty or as null, never as something nobody wrote, and saving the record again keeps
    // everything else that was in it
    private static void Check(object record, string json, Nulls nulls)
    {
        AssertNothingMadeUp(record, record.GetType().Name, nulls);
        var saved = JsonSerializer.Serialize(record, record.GetType(), Web);
        Assert.Equal(Count(json), Count(saved));
        Assert.True(Count(json) > 0);

        static int Count(string text) => text.Split($"\"{Kept}\"").Length - 1;
    }

    private static JsonObject Stored(Type type, Nulls nulls)
    {
        var record = Object(type, nulls);
        record["id"] = Id;
        return record;
    }

    private static JsonObject Object(Type type, Nulls nulls)
    {
        var json = new JsonObject();
        foreach (var (property, info) in Fields(type))
        {
            if (property.IsExtensionData)
                json["fromALaterVersion"] = Kept;
            else if (Collection(property.PropertyType) is { } arguments)
            {
                if (nulls == Nulls.ForNullableListsToo || nulls == Nulls.ForLists && info.WriteState != NullabilityState.Nullable)
                    json[property.Name] = null;
                else if (arguments.Length == 1)
                    json[property.Name] = new JsonArray(null, Item(arguments[0], nulls));
                else
                    json[property.Name] = new JsonObject
                    {
                        [arguments[0] == typeof(Guid) ? Guid.NewGuid().ToString() : "a"] = null,
                        [arguments[0] == typeof(Guid) ? Guid.NewGuid().ToString() : "b"] = Item(arguments[1], nulls),
                    };
            }
            else if (Nullable.GetUnderlyingType(property.PropertyType) is not null)
                json[property.Name] = null;
            else if (!property.PropertyType.IsValueType)
                json[property.Name] = info.WriteState != NullabilityState.Nullable || property.PropertyType == typeof(string) || property.PropertyType == typeof(LooseDate)
                    ? null
                    : Item(property.PropertyType, nulls);
        }
        return json;
    }

    private static JsonNode? Item(Type type, Nulls nulls) =>
        type == typeof(string) ? Kept
        : type == typeof(Guid) ? Guid.NewGuid().ToString()
        : type == typeof(int) ? 3
        : type.IsEnum ? Enum.GetNames(type)[0]
        : Collection(type) is { Length: 1 } arguments ? new JsonArray(null, Item(arguments[0], nulls))
        : Object(type, nulls);

    private static IEnumerable<(JsonPropertyInfo Property, NullabilityInfo Info)> Fields(Type type) =>
        Web.GetTypeInfo(type).Properties
            .Where(p => p.Set is not null || p.AssociatedParameter is not null)
            .Select(p => (p, Nullability.Create((PropertyInfo)p.AttributeProvider!)));

    private static Type[]? Collection(Type type) =>
        type.IsGenericType && (type.GetGenericTypeDefinition() == typeof(List<>) || type.GetGenericTypeDefinition() == typeof(Dictionary<,>))
            ? type.GetGenericArguments()
            : null;

    // One record for each field that is a value which can't be empty, also in the objects inside it, with a null
    // in that field only. A null in a list of such values is left out, so those aren't here
    private static IEnumerable<(string Field, JsonObject Record)> WithOneNullValue(Type type)
    {
        foreach (var (property, _) in Fields(type))
        {
            var field = property.PropertyType;
            if (property.IsExtensionData || field == typeof(string) || field == typeof(LooseDate) || Nullable.GetUnderlyingType(field) is not null)
                continue;

            if (field.IsValueType)
                yield return ($"{type.Name}.{property.Name}", new JsonObject { [property.Name] = null });
            else
                foreach (var (inner, value) in InsideOf(field))
                    yield return ($"{type.Name}.{property.Name}.{inner}", new JsonObject { [property.Name] = value });
        }
    }

    private static IEnumerable<(string Field, JsonNode Value)> InsideOf(Type type)
    {
        if (type == typeof(string) || type.IsValueType)
            return [];
        return Collection(type) switch
        {
            { Length: 1 } list => InsideOf(list[0]).Select(i => (i.Field, (JsonNode)new JsonArray(i.Value))),
            { } map => InsideOf(map[1]).Select(i => (i.Field, (JsonNode)new JsonObject { [map[0] == typeof(Guid) ? Id : "a"] = i.Value })),
            null => WithOneNullValue(type).Select(i => (i.Field, (JsonNode)i.Record)),
        };
    }

    private static void AssertNothingMadeUp(object value, string path, Nulls nulls)
    {
        if (value is string || value.GetType().IsValueType || value is LooseDate)
            return;

        if (value is IDictionary map)
        {
            foreach (DictionaryEntry entry in map)
            {
                Assert.True(entry.Value is not null, $"{path} has a null value");
                AssertNothingMadeUp(entry.Value, $"{path}[{entry.Key}]", nulls);
            }
            return;
        }

        if (value is IList list)
        {
            foreach (var item in list)
            {
                Assert.True(item is not null, $"{path} has a null item");
                AssertNothingMadeUp(item, $"{path}[]", nulls);
            }
            return;
        }

        foreach (var (property, info) in Fields(value.GetType()))
        {
            var type = property.PropertyType;
            if (property.IsExtensionData || type.IsValueType && Nullable.GetUnderlyingType(type) is null)
                continue;

            var field = property.Get!(value);
            var name = $"{path}.{property.Name}";
            if (info.WriteState == NullabilityState.Nullable)
            {
                // These had a null, and it says that nothing was chosen
                if (ReadAsEmpty.ContainsKey(name))
                    Assert.True(field is ICollection kept && (nulls != Nulls.ForNullableListsToo || kept.Count == 0), $"{name} was null and isn't empty");
                else if (type.IsValueType || type == typeof(string) || type == typeof(LooseDate)
                    || Collection(type) is not null && nulls == Nulls.ForNullableListsToo)
                    Assert.True(field is null, $"{name} was null and is now {field}");
            }
            else if (type == typeof(string))
                Assert.True(field is "", $"{name} was null and is now {field ?? "still null"}");
            else if (Collection(type) is null)
                Assert.Fail($"{name} is never null and can't be empty, so a null in it would be saved as something nobody chose");
            else
                Assert.True(field is ICollection items && (nulls == Nulls.InLists || items.Count == 0), $"{name} was null and isn't empty");

            if (field is not null)
                AssertNothingMadeUp(field, name, nulls);
        }
    }
}
