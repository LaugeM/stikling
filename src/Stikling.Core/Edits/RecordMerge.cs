using System.Collections;
using System.Reflection;
using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.Models.Json;

namespace Stikling.Core.Edits;

/// <summary>What is compared and chosen as one: a field, a group of fields, or one entry of a field with keys.</summary>
/// <param name="Fields">The names of the fields as they are stored.</param>
internal sealed record EditUnit(IReadOnlyList<string> Fields, string? Key)
{
    public string Name => string.Join('+', Fields) + (Key is null ? "" : "/" + Key);
}

/// <param name="Record">The stored version with what the form changed. Fields this version of the app doesn't know stay as stored.</param>
/// <param name="OnlyNewer">The names of the units that took the newer value without asking, since the form didn't change them.</param>
internal sealed record MergeResult(JsonObject Record, IReadOnlyList<EditConflict> Conflicts, IReadOnlyList<string> OnlyNewer);

/// <summary>Puts a form's draft together with a newer version of the record, field by field, as they are stored.</summary>
internal static class RecordMerge
{
    private static readonly JsonSerializerOptions Json = StoredJson.WithoutNulls(new(JsonSerializerDefaults.Web));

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
    /// fields say nothing about what the record held. A pull writes who added it on every record of the kinds a
    /// helper may add, deletions too, so that field says nothing either.
    /// </summary>
    public static bool IsStripped<T>(T record) where T : Entity
    {
        if (!record.IsDeleted)
            return false;
        var (json, empty) = (ToJson(record), ToJson(FromJson<T>([])));
        return FieldsOf(typeof(T)).All(field =>
            field.Value.Name == nameof(IHasCreatedBy.CreatedBy) || Same(json[field.Key], empty[field.Key]));
    }

    /// <summary>Gives a record the values it has in <paramref name="json"/> in every field a form can change.</summary>
    public static void PutBack<T>(T record, JsonObject json) where T : Entity
    {
        var was = FromJson<T>(json);
        foreach (var property in FieldsOf(typeof(T)).Values)
            property.SetValue(record, property.GetValue(was));
    }

    /// <summary>Makes <paramref name="shown"/> the same as <paramref name="stored"/>, with nothing shared between them.</summary>
    public static void CopyTo<T>(T shown, T stored) where T : Entity
    {
        if (ReferenceEquals(shown, stored))
            return;
        var json = ToJson(stored);
        PutBack(shown, json);
        (shown.CreatedAt, shown.UpdatedAt, shown.DeletedAt) = (stored.CreatedAt, stored.UpdatedAt, stored.DeletedAt);
        shown.ExtensionData = FromJson<T>(json).ExtensionData;
    }

    /// <summary>
    /// The opened version to compare with when the record was merged into another one. What the other one has nothing
    /// in was never cleared by anybody, so what was typed there goes in without a question.
    /// </summary>
    public static JsonObject OpenedAs(Type type, JsonObject opened, JsonObject draft, JsonObject into)
    {
        var was = opened.DeepClone().AsObject();
        foreach (var field in FieldsOf(type).Keys.Where(f => IsEmpty(into[f]) && !Same(draft[f], opened[f])))
            was[field] = into[field]?.DeepClone();
        return was;
    }

    /// <param name="opened">The three versions to compare, each with what the form tidies by itself done to it.</param>
    /// <param name="onto">The stored version as it is, which the result starts from.</param>
    /// <param name="alsoAsk">The names of units to ask about though only the newer version changed them.</param>
    /// <param name="answer">What the person picked for a field that was asked about, with the values it is about now.</param>
    public static MergeResult Merge(
        Type type, JsonObject opened, JsonObject draft, JsonObject stored, JsonObject onto, IReadOnlySet<string> alsoAsk,
        Func<EditUnit, JsonNode?, JsonNode?, EditChoice?> answer)
    {
        var fields = FieldsOf(type);
        if (RecordGroups.DayOfStatus(type, fields) is var (status, day)
            && Same(draft[status], stored[status]) && !Same(draft[status], opened[status]))
        {
            draft = draft.DeepClone().AsObject();
            draft[day] = stored[day]?.DeepClone();
        }
        if (RecordGroups.FlagAndLater(type, fields) is var (flag, later))
            draft = WithDayOfSameFlag(draft, stored, flag, later);
        var record = onto.DeepClone().AsObject();
        var conflicts = new List<EditConflict>();
        var onlyNewer = new List<string>();

        void Take(EditUnit unit, JsonNode? was, JsonNode? mine, JsonNode? newer, IReadOnlyList<string> differing, Action useMine)
        {
            if (Same(mine, newer))
                return;
            var typed = !Same(mine, was);
            if (Same(newer, was))
            {
                useMine();
                return;
            }

            var choice = answer(unit, mine, newer);
            if (!typed && choice is null && !alsoAsk.Contains(unit.Name))
            {
                onlyNewer.Add(unit.Name);
                return;
            }
            conflicts.Add(new EditConflict(unit, mine?.DeepClone(), newer?.DeepClone()) { Fields = differing, WasTyped = typed, Choice = choice });
            if (choice == EditChoice.Mine)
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

        return new MergeResult(record, conflicts, onlyNewer);
    }

    // The day a flag was raised is filled in by itself, so the same reason given in two places is the same flag, and
    // it keeps the day it was stored with. When it starts to show counts from that day, so it follows
    private static JsonObject WithDayOfSameFlag(JsonObject draft, JsonObject stored, string flag, string later)
    {
        const string reason = "reason", since = "since", flagSince = "flagSince";
        if (draft[flag] is not JsonObject mine || stored[flag] is not JsonObject newer
            || !Same(mine[reason], newer[reason]) || Same(mine[since], newer[since]))
            return draft;
        var result = draft.DeepClone().AsObject();
        if (result[later] is JsonObject start && Same(start[flagSince], mine[since]))
            start[flagSince] = newer[since]?.DeepClone();
        result[flag]![since] = newer[since]?.DeepClone();
        return result;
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
