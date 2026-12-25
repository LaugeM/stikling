using System.Text.Json;
using Stikling.Core.Sharing;

namespace Stikling.Web.Services;

/// <summary>
/// The tag renames the pages for part of the collection haven't followed yet, kept in <see cref="DeviceFiles"/>
/// for the database that is open, so they wait for the sync of that collection.
/// </summary>
public sealed class PendingTagRenames(DeviceFiles files, CollectionsService collections) : IPendingTagRenames
{
    internal const string Key = "page-tag-renames";

    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    public async Task<IReadOnlyList<RenamePageTagRequest>> LoadAsync()
    {
        var text = await files.GetAsync(await files.KeyForOpenAsync(Key, collections.OpenId));
        if (string.IsNullOrEmpty(text))
            return [];

        try
        {
            return JsonSerializer.Deserialize<List<RenamePageTagRequest>>(text, Json)?
                .Where(r => r is not null && !string.IsNullOrWhiteSpace(r.From) && !string.IsNullOrWhiteSpace(r.To))
                .ToList() ?? [];
        }
        catch (JsonException)
        {
            return [];
        }
    }

    public async Task SaveAsync(IReadOnlyList<RenamePageTagRequest> renames) =>
        await files.SetAsync(
            await files.KeyForOpenAsync(Key, collections.OpenId),
            renames.Count == 0 ? null : JsonSerializer.Serialize(renames, Json));
}
