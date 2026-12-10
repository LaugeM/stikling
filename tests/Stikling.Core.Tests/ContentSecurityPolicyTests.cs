using System.Text.Json;
using System.Text.RegularExpressions;

namespace Stikling.Core.Tests;

/// <summary>
/// The policy in .github/scripts/prepare-pages.py only applies on stikling.app, so an image host missing from it
/// works locally and breaks in production. These read the script and the settings it is built from.
/// </summary>
public class ContentSecurityPolicyTests
{
    [Fact]
    public void Images_from_the_api_are_allowed()
    {
        // SharedCopies.PhotoAddress loads a sent plant's photos from the API, shown on Received
        var api = Origin(ApiAddress());
        Assert.Contains(api, ImageSources());
    }

    [Fact]
    public void Images_from_the_share_host_are_allowed()
    {
        // The public pages give Compare the addresses of a friend's covers on the share host
        Assert.Contains("https://" + ShareDomain(), ImageSources());
    }

    [Fact]
    public void Clerk_avatars_are_still_allowed()
    {
        Assert.Contains("https://img.clerk.com", ImageSources());
    }

    // The img-src sources, with the script's {API} and {SHARE} filled in
    private static IReadOnlyList<string> ImageSources()
    {
        var script = File.ReadAllText(RepoFile(".github", "scripts", "prepare-pages.py"));
        var line = Regex.Match(script, "\"img-src ([^\"]*)\"", RegexOptions.ECMAScript);
        Assert.True(line.Success, "No img-src directive found in prepare-pages.py");
        var share = Regex.Match(script, "^SHARE = \"([^\"]*)\"", RegexOptions.Multiline | RegexOptions.ECMAScript);
        Assert.True(share.Success, "No SHARE constant found in prepare-pages.py");
        return line.Groups[1].Value
            .Replace("{API}", Origin(ApiAddress()))
            .Replace("{SHARE}", share.Groups[1].Value)
            .Split(' ', StringSplitOptions.RemoveEmptyEntries);
    }

    private static string ApiAddress()
    {
        using var settings = JsonDocument.Parse(File.ReadAllText(RepoFile("src", "Stikling.Web", "wwwroot", "appsettings.Production.json")));
        return settings.RootElement.GetProperty("Api").GetProperty("Address").GetString()!;
    }

    private static string ShareDomain()
    {
        var parameters = File.ReadAllText(RepoFile("infra", "main.bicepparam"));
        var match = Regex.Match(parameters, @"param shareDomain = '([^']+)'", RegexOptions.ECMAScript);
        Assert.True(match.Success, "No shareDomain in infra/main.bicepparam");
        return match.Groups[1].Value;
    }

    private static string Origin(string address) => new Uri(address).GetLeftPart(UriPartial.Authority);

    private static string RepoFile(params string[] path)
    {
        var folder = new DirectoryInfo(AppContext.BaseDirectory);
        while (folder is not null && !File.Exists(Path.Combine(folder.FullName, "Stikling.slnx")))
            folder = folder.Parent;
        return Path.Combine([folder?.FullName ?? throw new InvalidOperationException("Stikling.slnx not found."), .. path]);
    }
}
