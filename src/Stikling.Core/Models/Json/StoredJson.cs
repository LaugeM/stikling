using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.Json.Serialization.Metadata;

namespace Stikling.Core.Models.Json;

/// <summary>
/// The one rule for a JSON null in a stored list or text that this version never has as null. The serializer
/// puts the null in it, and the page that uses it fails. Here such a field gets the value a new record has,
/// which has to be an empty list or an empty text, since it is saved with the next edit. A null in a list is
/// left out. A field that may be null keeps it. A null in a number, date, choice or yes/no that can't be empty
/// isn't covered, and the record still can't be read.
/// Everything that reads stored records uses this: the device, a backup and the server.
/// </summary>
public static class StoredJson
{
    /// <summary>The same options with the rule for the types in <see cref="Models"/>. They write as before.</summary>
    public static JsonSerializerOptions WithoutNulls(JsonSerializerOptions options)
    {
        var stored = new JsonSerializerOptions(options)
        {
            TypeInfoResolver = new DefaultJsonTypeInfoResolver { Modifiers = { KeepDefaults } }
        };
        // Its converters are also used directly, which finds no types until the options are locked
        stored.MakeReadOnly();
        return stored;
    }

    private static void KeepDefaults(JsonTypeInfo type)
    {
        if (type.Kind != JsonTypeInfoKind.Object || type.Type.Namespace != typeof(Entity).Namespace)
            return;

        // None for a record with constructor parameters, which looks after its own
        var create = type.CreateObject;
        var fresh = create?.Invoke();
        foreach (var property in type.Properties)
        {
            if (property.IsExtensionData || property.PropertyType.IsValueType)
                continue;

            property.CustomConverter ??= ConverterFor(property.PropertyType);

            // What a new record starts with says whether the field is ever null
            if (create is null || fresh is null || property is not { Get: { } get, Set: { } set } || get(fresh) is null)
                continue;
            property.Set = (record, value) => set(record, value ?? get(create()));
        }
    }

    private static JsonConverter? ConverterFor(Type type)
    {
        if (!type.IsGenericType)
            return null;

        var definition = type.GetGenericTypeDefinition();
        var converter = definition == typeof(List<>) ? typeof(ListConverter<>)
            : definition == typeof(Dictionary<,>) ? typeof(DictionaryConverter<,>)
            : null;
        return converter is null ? null : (JsonConverter)Activator.CreateInstance(converter.MakeGenericType(type.GetGenericArguments()))!;
    }

    // A type's own converter reads the text once, where the serializer goes through it twice. Only the
    // serializer knows whether the options take a number written as text
    private static T ReadValue<T>(ref Utf8JsonReader reader, JsonConverter<T>? converter, JsonSerializerOptions options) =>
        typeof(T) == typeof(int)
            ? JsonSerializer.Deserialize<T>(ref reader, options)!
            : (converter ?? (JsonConverter<T>)options.GetConverter(typeof(T))).Read(ref reader, typeof(T), options)!;

    private sealed class ListConverter<T> : JsonConverter<List<T>>
    {
        private readonly JsonConverter<T>? items = (JsonConverter<T>?)ConverterFor(typeof(T));

        public override List<T> Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
        {
            if (reader.TokenType != JsonTokenType.StartArray)
                throw new JsonException();

            var list = new List<T>();
            while (reader.Read() && reader.TokenType != JsonTokenType.EndArray)
            {
                if (reader.TokenType != JsonTokenType.Null)
                    list.Add(ReadValue(ref reader, items, options));
                // The values in a line of the history go by their place, and a line that says nothing makes the
                // entry show its text instead of only the lines that are left
                else if (typeof(T) == typeof(HistoryArg))
                    list.Add((T)(object)HistoryArg.None);
                else if (typeof(T) == typeof(HistoryLine))
                    list.Add((T)(object)new HistoryLine());
            }
            return list;
        }

        public override void Write(Utf8JsonWriter writer, List<T> value, JsonSerializerOptions options) =>
            JsonSerializer.Serialize(writer, value, options);
    }

    private sealed class DictionaryConverter<TKey, TValue> : JsonConverter<Dictionary<TKey, TValue>> where TKey : notnull
    {
        private readonly JsonConverter<TValue>? values = (JsonConverter<TValue>?)ConverterFor(typeof(TValue));

        public override Dictionary<TKey, TValue> Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
        {
            if (reader.TokenType != JsonTokenType.StartObject)
                throw new JsonException();

            var keys = (JsonConverter<TKey>)options.GetConverter(typeof(TKey));
            var map = new Dictionary<TKey, TValue>();
            while (reader.Read() && reader.TokenType != JsonTokenType.EndObject)
            {
                var key = keys.ReadAsPropertyName(ref reader, typeof(TKey), options);
                reader.Read();
                if (reader.TokenType == JsonTokenType.Null)
                    map.Remove(key);
                else
                    map[key] = ReadValue(ref reader, values, options);
            }
            return map;
        }

        public override void Write(Utf8JsonWriter writer, Dictionary<TKey, TValue> value, JsonSerializerOptions options) =>
            JsonSerializer.Serialize(writer, value, options);
    }
}
