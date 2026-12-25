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
using Stikling.Core.Models;
using Stikling.Core.Sync;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>
/// A stored record with a JSON null where this version always has a value: a list, a text, or an item in a list.
/// The records are made from the models, so a new kind of record or a new list is covered without a line here.
/// </summary>
public class NullFieldTests
{
    private const string Id = "11111111-1111-1111-1111-111111111111";
    private const string Kept = "kept";

    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web) { TypeInfoResolver = new DefaultJsonTypeInfoResolver() };
    private static readonly NullabilityInfoContext Nullability = new();

    public static TheoryData<string, bool> EveryKind()
    {
        var data = new TheoryData<string, bool>();
        foreach (var kind in RecordKinds.All)
        {
            data.Add(kind.Name, true);
            data.Add(kind.Name, false);
        }
        return data;
    }

    [Theory]
    [MemberData(nameof(EveryKind))]
    public async Task Every_kind_of_record_can_be_read_from_the_device(string kind, bool wholeListsAreNull)
    {
        var type = RecordKinds.All.Single(k => k.Name == kind).Type;
        var json = Stored(type, wholeListsAreNull).ToJsonString();
        var browser = new UnreadableRecordTests.Browser();
        browser.Store(kind, json);
        var db = new IndexedDb(browser);

        var all = (IList)await Read(db, nameof(IndexedDb.GetAllAsync), type, kind);
        Check(Assert.Single(all.Cast<object>()), json);
        Check(await Read(db, nameof(IndexedDb.GetAsync), type, kind, Guid.Parse(Id)), json);
    }

    [Theory]
    [MemberData(nameof(EveryKind))]
    public async Task Every_kind_of_record_is_in_the_shorter_view_beside_one_that_cannot_be_read(string kind, bool wholeListsAreNull)
    {
        var type = RecordKinds.All.Single(k => k.Name == kind).Type;
        var json = Stored(type, wholeListsAreNull).ToJsonString();
        var browser = new UnreadableRecordTests.Browser();
        browser.Store(kind, json, """{"id":"22222222-2222-2222-2222-222222222222","createdAt":"some day"}""");
        var display = new IndexedDb(browser);
        // The shorter view reads through a second instance that knows the first
        typeof(IndexedDb).GetField("displaySource", BindingFlags.NonPublic | BindingFlags.Instance)!
            .SetValue(display, new IndexedDb(browser));

        var all = (IList)await Read(display, nameof(IndexedDb.GetAllAsync), type, kind);

        Check(Assert.Single(all.Cast<object>()), json);
    }

    [Theory]
    [MemberData(nameof(EveryKind))]
    public async Task Every_kind_of_record_can_be_read_from_a_backup(string kind, bool wholeListsAreNull)
    {
        var json = Stored(RecordKinds.All.Single(k => k.Name == kind).Type, wholeListsAreNull).ToJsonString();

        var data = await BackupService.ReadAsync(Backup($$"""{"app":"Stikling","version":1,"{{kind}}":[{{json}}]}"""));

        Check(Assert.Single(BackupData.Lists.Single(l => l.Kind.Name == kind).ListOrNull(data)!), json);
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

    // Nothing that is never null is null, and saving it again keeps everything else that was in it
    private static void Check(object record, string json)
    {
        AssertNoNulls(record, record.GetType().Name);
        var saved = JsonSerializer.Serialize(record, record.GetType(), Web);
        Assert.Equal(Count(json), Count(saved));
        Assert.True(Count(json) > 0);

        static int Count(string text) => text.Split($"\"{Kept}\"").Length - 1;
    }

    private static JsonObject Stored(Type type, bool wholeListsAreNull)
    {
        var record = Object(type, wholeListsAreNull);
        record["id"] = Id;
        return record;
    }

    private static JsonObject Object(Type type, bool wholeListsAreNull)
    {
        var json = new JsonObject();
        foreach (var (property, info) in Fields(type))
        {
            if (property.IsExtensionData)
                json["fromALaterVersion"] = Kept;
            else if (Collection(property.PropertyType) is { } arguments)
            {
                // A list that may be null has a meaning of its own then, so only its items are tried
                if (wholeListsAreNull && info.WriteState != NullabilityState.Nullable)
                    json[property.Name] = null;
                else if (arguments.Length == 1)
                    json[property.Name] = new JsonArray(null, Item(arguments[0], wholeListsAreNull));
                else
                    json[property.Name] = new JsonObject
                    {
                        [arguments[0] == typeof(Guid) ? Guid.NewGuid().ToString() : "a"] = null,
                        [arguments[0] == typeof(Guid) ? Guid.NewGuid().ToString() : "b"] = Item(arguments[1], wholeListsAreNull),
                    };
            }
            else if (!property.PropertyType.IsValueType)
                json[property.Name] = info.WriteState != NullabilityState.Nullable || property.PropertyType == typeof(string) || property.PropertyType == typeof(LooseDate)
                    ? null
                    : Item(property.PropertyType, wholeListsAreNull);
        }
        return json;
    }

    private static JsonNode? Item(Type type, bool wholeListsAreNull) =>
        type == typeof(string) ? Kept
        : type == typeof(Guid) ? Guid.NewGuid().ToString()
        : type == typeof(int) ? 3
        : type.IsEnum ? Enum.GetNames(type)[0]
        : Collection(type) is { Length: 1 } arguments ? new JsonArray(null, Item(arguments[0], wholeListsAreNull))
        : Object(type, wholeListsAreNull);

    private static IEnumerable<(JsonPropertyInfo Property, NullabilityInfo Info)> Fields(Type type) =>
        Web.GetTypeInfo(type).Properties
            .Where(p => p.Set is not null || p.AssociatedParameter is not null)
            .Select(p => (p, Nullability.Create((PropertyInfo)p.AttributeProvider!)));

    private static Type[]? Collection(Type type) =>
        type.IsGenericType && (type.GetGenericTypeDefinition() == typeof(List<>) || type.GetGenericTypeDefinition() == typeof(Dictionary<,>))
            ? type.GetGenericArguments()
            : null;

    private static void AssertNoNulls(object value, string path)
    {
        if (value is string || value.GetType().IsValueType || value is LooseDate)
            return;

        if (value is IDictionary map)
        {
            foreach (DictionaryEntry entry in map)
            {
                Assert.True(entry.Value is not null, $"{path} has a null value");
                AssertNoNulls(entry.Value, $"{path}[{entry.Key}]");
            }
            return;
        }

        if (value is IList list)
        {
            foreach (var item in list)
            {
                Assert.True(item is not null, $"{path} has a null item");
                AssertNoNulls(item, $"{path}[]");
            }
            return;
        }

        foreach (var (property, info) in Fields(value.GetType()))
        {
            if (property.IsExtensionData || property.PropertyType.IsValueType)
                continue;
            var field = property.Get!(value);
            Assert.True(field is not null || info.WriteState == NullabilityState.Nullable, $"{path}.{property.Name} is null");
            if (field is not null)
                AssertNoNulls(field, $"{path}.{property.Name}");
        }
    }
}
