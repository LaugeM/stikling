using System.Text.Json;
using System.Text.Json.Serialization;

namespace Stikling.Core.Models.Json;

/// <summary>
/// Writes an enum as text and reads a name this version doesn't know as <see cref="Unknown"/>,
/// so a later value can't break reading the record.
/// </summary>
public class TolerantEnumConverter<TEnum> : JsonConverter<TEnum> where TEnum : struct, Enum
{
    /// <summary>What a name this version doesn't know reads as. The first member by default.</summary>
    protected virtual TEnum Unknown => default;

    public override TEnum Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType == JsonTokenType.String
            && Enum.TryParse<TEnum>(reader.GetString(), out var value)
            && Enum.IsDefined(value))
            return value;
        reader.TrySkip();
        return Unknown;
    }

    public override void Write(Utf8JsonWriter writer, TEnum value, JsonSerializerOptions options) =>
        writer.WriteStringValue(value.ToString());
}

/// <summary>Writes an optional enum as text and reads a name this version doesn't know as null.</summary>
public class TolerantNullableEnumConverter<T> : JsonConverter<T?> where T : struct, Enum
{
    public override bool HandleNull => true;

    protected virtual T? ReadName(string? name) =>
        Enum.TryParse<T>(name, out var value) && Enum.IsDefined(value) ? value : null;

    public override T? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        if (reader.TokenType == JsonTokenType.String)
            return ReadName(reader.GetString());
        reader.TrySkip();
        return null;
    }

    public override void Write(Utf8JsonWriter writer, T? value, JsonSerializerOptions options)
    {
        if (value is { } v)
            writer.WriteStringValue(v.ToString());
        else
            writer.WriteNullValue();
    }
}

/// <summary>Writes a list of enums as text and drops the names this version doesn't know, so a later value can't break reading the record.</summary>
public sealed class TolerantEnumListConverter<T> : JsonConverter<List<T>> where T : struct, Enum
{
    public override bool HandleNull => true;

    public override List<T> Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        var list = new List<T>();
        if (reader.TokenType != JsonTokenType.StartArray)
        {
            reader.TrySkip();
            return list;
        }

        while (reader.Read() && reader.TokenType != JsonTokenType.EndArray)
        {
            if (reader.TokenType == JsonTokenType.String
                && Enum.TryParse<T>(reader.GetString(), out var value)
                && Enum.IsDefined(value))
            {
                if (!list.Contains(value))
                    list.Add(value);
            }
            else
                reader.TrySkip();
        }
        return list;
    }

    public override void Write(Utf8JsonWriter writer, List<T> value, JsonSerializerOptions options)
    {
        writer.WriteStartArray();
        foreach (var item in value ?? [])
            writer.WriteStringValue(item.ToString());
        writer.WriteEndArray();
    }
}
