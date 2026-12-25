using System.Collections;
using System.Reflection;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization.Metadata;
using Stikling.Core.Models;

namespace Stikling.Core.Edits;

/// <summary>What is compared and chosen as one: a field, a group of fields, or one entry of a field with keys.</summary>
/// <param name="Fields">The names of the fields as they are stored.</param>
internal sealed record EditUnit(IReadOnlyList<string> Fields, string? Key)
{
    public string Name => string.Join('+', Fields) + (Key is null ? "" : "/" + Key);
}

/// <param name="Record">The stored version with what the form changed. Fields this version of the app doesn't know stay as stored.</param>
internal sealed record MergeResult(JsonObject Record, IReadOnlyList<EditConflict> Conflicts);

/// <summary>Puts a form's draft together with a newer version of the record, field by field, as they are stored.</summary>
internal static class RecordMerge
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web) { TypeInfoResolver = new DefaultJsonTypeInfoResolver() };

    // The stored version keeps its own, whatever the form had
    private static readonly HashSet<string> OwnedByStorage =
        [nameof(Entity.Id), nameof(Entity.CreatedAt), nameof(Entity.UpdatedAt), nameof(Entity.DeletedAt)];

    public static JsonObject ToJson<T>(T record) where T : Entity => JsonSerializer.SerializeToNode(record, Json)!.AsObject();

    public static T FromJson<T>(JsonObject record) where T : Entity => record.Deserialize<T>(Json)!;

    /// <summary>The stored fields of a kind of record that a form can change, with the property behind each.</summary>
    public static IReadOnlyDictionary<string, PropertyInfo> FieldsOf(Type type) => Json.GetTypeInfo(type).Properties
        .Where(p => p is { Set: not null, IsExtensionData: false, AttributeProvider: PropertyInfo property } && !OwnedByStorage.Contains(property.Name))
        .ToDictionary(p => p.Name, p => (PropertyInfo)p.AttributeProvider!);

    /// <summary>
    /// Whether a deleted record is the copy sync leaves of a deletion, which has only its id and dates. Its empty
    /// fields say nothing about what the record held.
    /// </summary>
    public static bool IsStripped<T>(T record) where T : Entity
    {
        if (!record.IsDeleted)
            return false;
        var (json, empty) = (ToJson(record), ToJson(FromJson<T>([])));
        return FieldsOf(typeof(T)).Keys.All(field => Same(json[field], empty[field]));
    }

    /// <param name="chooseAll">Ask about every newer value the draft doesn't have, not only the ones changed in both.</param>
    /// <param name="answer">What the person picked for a field that was asked about, with the values it is about now.</param>
    public static MergeResult Merge(
        Type type, JsonObject opened, JsonObject draft, JsonObject stored, bool chooseAll, Func<EditUnit, JsonNode?, JsonNode?, EditChoice?> answer)
    {
        var fields = FieldsOf(type);
        var record = stored.DeepClone().AsObject();
        var conflicts = new List<EditConflict>();

        void Take(EditUnit unit, JsonNode? was, JsonNode? mine, JsonNode? newer, IReadOnlyList<string> differing, Action useMine)
        {
            if (Same(mine, newer))
                return;
            var typed = !Same(mine, was);
            var changed = !Same(newer, was);
            if (changed && (typed || chooseAll))
            {
                var choice = answer(unit, mine, newer);
                conflicts.Add(new EditConflict(unit, mine?.DeepClone(), newer?.DeepClone()) { Fields = differing, Choice = choice });
                typed = choice == EditChoice.Mine;
            }
            if (typed)
                useMine();
        }

        foreach (var names in RecordGroups.UnitsOf(type, fields))
        {
            if (names is [var only])
            {
                var property = fields[only].PropertyType;
                if (typeof(IDictionary).IsAssignableFrom(property))
                {
                    foreach (var key in Keys(opened[only]).Union(Keys(draft[only])).Union(Keys(stored[only])))
                    {
                        Take(new EditUnit(names, key), Entry(opened, only, key), Entry(draft, only, key), Entry(stored, only, key), [fields[only].Name], () =>
                        {
                            if (record[only] is not JsonObject entries)
                                record[only] = entries = [];
                            if (draft[only] is JsonObject mine && mine.ContainsKey(key))
                                entries[key] = mine[key]?.DeepClone();
                            else
                                entries.Remove(key);
                        });
                    }
                    continue;
                }

                // Tags, ids and the like: what each side added or took off can go together
                if (IsSet(property) && !Same(draft[only], opened[only]) && !Same(stored[only], opened[only]))
                {
                    record[only] = Together(opened[only], draft[only], stored[only]);
                    continue;
                }
            }

            var differing = names.Where(n => !Same(draft[n], stored[n])).Select(n => fields[n].Name).ToList();
            Take(new EditUnit(names, null), Part(opened, names), Part(draft, names), Part(stored, names), differing, () =>
            {
                foreach (var name in names)
                    record[name] = draft[name]?.DeepClone();
            });
        }

        return new MergeResult(record, conflicts);
    }

    private static JsonNode? Part(JsonObject record, IReadOnlyList<string> names) =>
        names is [var only] ? record[only] : new JsonObject(names.Select(n => KeyValuePair.Create(n, record[n]?.DeepClone())));

    private static IEnumerable<string> Keys(JsonNode? field) => field is JsonObject entries ? entries.Select(e => e.Key) : [];

    private static JsonNode? Entry(JsonObject record, string field, string key) => (record[field] as JsonObject)?[key];

    // A list of plain values, where the order means nothing
    private static bool IsSet(Type type) =>
        type.IsGenericType && type.GetGenericTypeDefinition() == typeof(List<>)
        && type.GetGenericArguments()[0] is var item && (item.IsValueType && (item.IsPrimitive || item.IsEnum || item == typeof(Guid)) || item == typeof(string));

    private static JsonArray Together(JsonNode? opened, JsonNode? draft, JsonNode? stored)
    {
        var (was, mine, newer) = (Items(opened), Items(draft), Items(stored));
        bool In(List<JsonNode?> items, JsonNode? item) => items.Any(i => Same(i, item));
        return new JsonArray([.. newer.Where(i => In(mine, i) || !In(was, i))
            .Concat(mine.Where(i => !In(newer, i) && !In(was, i)))
            .Select(i => i?.DeepClone())]);
    }

    private static List<JsonNode?> Items(JsonNode? list) => list is JsonArray items ? [.. items] : [];

    /// <summary>
    /// Whether two stored values mean the same. Nothing, an empty text and an empty list are alike, so a field
    /// that was opened and left empty isn't a change, and spaces around a text don't count.
    /// </summary>
    public static bool Same(JsonNode? a, JsonNode? b)
    {
        if (IsEmpty(a) || IsEmpty(b))
            return IsEmpty(a) && IsEmpty(b);
        return (a, b) switch
        {
            (JsonObject x, JsonObject y) => Keys(x).Union(Keys(y)).All(key => Same(x[key], y[key])),
            (JsonArray x, JsonArray y) => x.Count == y.Count && x.Zip(y).All(pair => Same(pair.First, pair.Second)),
            (JsonValue x, JsonValue y) => TextOf(x) is { } text ? text == TextOf(y) : JsonNode.DeepEquals(x, y),
            _ => false
        };
    }

    private static bool IsEmpty(JsonNode? node) => node switch
    {
        null => true,
        JsonArray items => items.Count == 0,
        JsonObject entries => entries.Count == 0,
        JsonValue value => TextOf(value) is "",
        _ => false
    };

    // The same text with the line endings one way, since a text box in the browser changes them
    private static string? TextOf(JsonValue value) =>
        value.GetValueKind() == JsonValueKind.String ? value.GetValue<string>().Trim().ReplaceLineEndings("\n") : null;
}
