using System.Globalization;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    private sealed record Case(string Name, object Input, object? Expected);

    private static readonly DateTimeOffset Now = new DateTimeOffset(2026, 11, 1, 12, 0, 0, TimeSpan.Zero).AddTicks(1234567);
    private static readonly DateOnly Today = DateOnly.FromDateTime(Now.UtcDateTime);
    private static readonly FixedTime Time = new(Now);

    private static Guid Id(int n) => new($"abcdef00-1234-4567-89ab-{n:000000000000}");

    public GoldenVectors()
    {
        CultureInfo.CurrentCulture = CultureInfo.InvariantCulture;
        CultureInfo.CurrentUICulture = CultureInfo.InvariantCulture;
    }

    private static JsonElement Json(object? value) => JsonSerializer.SerializeToElement(value, JsonSerializerOptions.Web);
    private static T Read<T>(JsonElement data) => data.Deserialize<T>(JsonSerializerOptions.Web)!;

    // The envelope also contains enums that Core never stores, such as WateringMode.
    private static readonly JsonSerializerOptions Format = new(JsonSerializerDefaults.Web)
    {
        WriteIndented = true,
        NewLine = "\n",
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
        Converters = { new JsonStringEnumConverter() }
    };

    private static void Check(string file, string description, IReadOnlyList<Case> cases)
    {
        Assert.NotEmpty(cases);
        Assert.Distinct(cases.Select(c => c.Name));
        var directory = GoldenVectorsDirectory();
        var path = Path.Combine(directory, file);
        var bytes = JsonSerializer.SerializeToUtf8Bytes(new { description, cases }, Format);
        byte[] expected = [.. bytes, (byte)'\n'];
        if (Environment.GetEnvironmentVariable("UPDATE_GOLDEN_VECTORS") == "1")
        {
            Directory.CreateDirectory(directory);
            File.WriteAllBytes(path, expected);
            return;
        }

        Assert.True(File.Exists(path) && File.ReadAllBytes(path).AsSpan().SequenceEqual(expected),
            $"tests/golden-vectors/{file} is missing or stale. Regenerate with " +
            "dotnet test tests/Stikling.Core.Tests --filter FullyQualifiedName~GoldenVectors --environment UPDATE_GOLDEN_VECTORS=1");
    }

    private static string GoldenVectorsDirectory()
    {
        var root = new DirectoryInfo(AppContext.BaseDirectory);
        while (root is not null && !File.Exists(Path.Combine(root.FullName, "Stikling.slnx")))
            root = root.Parent;
        Assert.NotNull(root);
        var directory = Path.Combine(root.FullName, "tests", "golden-vectors");
        Directory.CreateDirectory(directory);
        return directory;
    }
}
