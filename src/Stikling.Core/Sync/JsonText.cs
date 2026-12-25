using System.Globalization;
using System.Text.Json;

namespace Stikling.Core.Sync;

/// <summary>
/// JSON can hold half of a surrogate pair when it's escaped, like <c>"\ud800"</c>. It is valid JSON, but the
/// half isn't a character, so it can't be read as text, and a record with it in a name or a value can't be
/// written again. These look at the JSON as text, which finds a half at any depth without parsing it.
/// </summary>
public static class JsonText
{
    private const int EscapeLength = 6;

    /// <summary>Whether everything in the JSON can be read as text and written again.</summary>
    public static bool IsWhole(string json) => NextHalf(json, 0) < 0;

    /// <summary>
    /// The JSON with U+FFFD, the replacement character, in place of each half. The same string when there
    /// is none, and nothing else in it changes.
    /// </summary>
    public static string Repaired(string json)
    {
        var at = NextHalf(json, 0);
        if (at < 0)
            return json;

        var text = json.ToCharArray();
        for (; at >= 0; at = NextHalf(json, at + EscapeLength))
            "\\ufffd".CopyTo(0, text, at, EscapeLength);
        return new string(text);
    }

    /// <summary>The same for JSON that is already parsed.</summary>
    public static JsonElement Repaired(JsonElement data)
    {
        var json = data.GetRawText();
        return IsWhole(json) ? data : JsonElement.Parse(Repaired(json));
    }

    // Where the next half's escape starts, or -1. A backslash in JSON is always the start of an escape
    private static int NextHalf(string json, int from)
    {
        while ((from = json.IndexOf('\\', from)) >= 0)
        {
            if (UnitAt(json, from) is not { } unit)
                from += 2;
            else if (!char.IsSurrogate(unit))
                from += EscapeLength;
            else if (char.IsHighSurrogate(unit) && UnitAt(json, from + EscapeLength) is { } next && char.IsLowSurrogate(next))
                from += 2 * EscapeLength;
            else
                return from;

            if (from >= json.Length)
                return -1;
        }
        return -1;
    }

    // The UTF-16 unit of the \uXXXX that starts here, or null when something else does
    private static char? UnitAt(string json, int at) =>
        at + EscapeLength <= json.Length && json[at] == '\\' && json[at + 1] == 'u'
        && ushort.TryParse(json.AsSpan(at + 2, 4), NumberStyles.AllowHexSpecifier, CultureInfo.InvariantCulture, out var unit)
            ? (char)unit
            : null;
}
