using System.Text.Json;
using System.Text.Json.Serialization;
using Stikling.Core.Sync;

namespace Stikling.Api.Sync;

/// <summary>
/// What <c>GET /collections/{id}/records</c> answers with. A device reads it as <see cref="PullResponse"/>, so
/// the two have the same fields. Here a record is the text it is stored as, which is written straight into
/// the answer instead of being parsed first.
/// </summary>
internal sealed record PulledPage(List<PulledRecord> Records, long Next, bool More, bool StartOver = false);

/// <summary>One record in a <see cref="PulledPage"/>, read as <see cref="SyncRecord"/> on the device.</summary>
internal sealed record PulledRecord(string Kind, [property: JsonConverter(typeof(StoredJsonConverter))] string Data, Guid? CreatedBy);

/// <summary>Writes a string that is JSON already as it is. The writer still checks it, so a broken record can't break the page around it.</summary>
internal sealed class StoredJsonConverter : JsonConverter<string>
{
    public override string Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options) =>
        throw new NotSupportedException("Only written, never read.");

    public override void Write(Utf8JsonWriter writer, string value, JsonSerializerOptions options) => writer.WriteRawValue(value);
}
