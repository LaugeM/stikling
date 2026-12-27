using System.Net.Http.Json;
using System.Text.Json;
using System.Text.Json.Serialization;
using Stikling.Core.Propagations;

namespace Stikling.Web.Services;

public sealed class BundledFirstRoots(HttpClient http) : IFirstRootSource
{
    private FirstRootEstimate[]? estimates;

    public async Task<IReadOnlyList<FirstRootEstimate>> LoadAsync()
    {
        try
        {
            return estimates ??= await http.GetFromJsonAsync(
                "data/first-roots.json", FirstRootJson.Default.FirstRootEstimateArray) ?? [];
        }
        catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException or JsonException)
        {
            // The first visit can be offline. Leave the cache empty for the next visit.
            return [];
        }
    }
}

[JsonSourceGenerationOptions(PropertyNamingPolicy = JsonKnownNamingPolicy.CamelCase)]
[JsonSerializable(typeof(FirstRootEstimate[]))]
internal partial class FirstRootJson : JsonSerializerContext { }
