using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Data;
using Stikling.Core.Sync;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Tests;

/// <summary>The tools at /mcp, called the way ChatGPT and Claude call them: JSON-RPC over POST.</summary>
[Collection(ApiCollection.Access)]
public class McpToolTests(ApiFactory api)
{
    private record Person(Guid PersonId, Guid CollectionId, HttpClient App);

    private static DateOnly Today =>
        DateOnly.FromDateTime(TimeZoneInfo.ConvertTimeBySystemTimeZoneId(DateTime.UtcNow, "Europe/Copenhagen"));

    private static string Word() => "Zz" + Guid.NewGuid().ToString("N")[..10];

    /// <summary>The person has to exist before they call a tool, which is made by opening the app once.</summary>
    private async Task<Person> PersonAsync(string clerkUserId)
    {
        var app = api.ClientFor(clerkUserId);
        var me = await app.GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json);
        return new(me!.PersonId, me.Collections.Single().Id, app);
    }

    private static async Task<Guid> AddPlantAsync(Person person, string nickname)
    {
        var id = Guid.NewGuid();
        await PushAsync(person, new("plants", JsonSerializer.SerializeToElement(
            new { id, createdAt = DateTimeOffset.UtcNow, updatedAt = DateTimeOffset.UtcNow, nickname }, ApiFactory.Json)));
        return id;
    }

    private static Task AddCareAsync(Person person, Guid plantId, int daysAgo, string kind, string? notes = null) =>
        PushAsync(person, new("careLogs", JsonSerializer.SerializeToElement(
            new
            {
                id = Guid.NewGuid(),
                createdAt = DateTimeOffset.UtcNow,
                updatedAt = DateTimeOffset.UtcNow,
                plantId,
                occurredOn = Today.AddDays(-daysAgo).ToString("yyyy-MM-dd"),
                kind,
                notes,
            }, ApiFactory.Json)));

    private static async Task PushAsync(Person person, SyncRecord record)
    {
        var response = await person.App.PostAsJsonAsync($"/collections/{person.CollectionId}/records", new PushRequest([record]), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    private static HttpRequestMessage Post(string token, string body)
    {
        var request = new HttpRequestMessage(HttpMethod.Post, "/mcp")
        {
            Content = new StringContent(body, Encoding.UTF8, "application/json"),
        };
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        request.Headers.Accept.ParseAdd("application/json");
        request.Headers.Accept.ParseAdd("text/event-stream");
        return request;
    }

    /// <summary>Calls a tool and gives back the text it answered with.</summary>
    private async Task<string> CallAsync(string clerkUserId, string tool, object arguments)
    {
        var body = JsonSerializer.Serialize(new
        {
            jsonrpc = "2.0",
            id = 1,
            method = "tools/call",
            @params = new { name = tool, arguments },
        });
        using var response = await api.CreateClient().SendAsync(Post(api.McpTokenFor(clerkUserId), body));
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);

        // The answer is the JSON-RPC message itself, or the same as one event of a stream
        var text = await response.Content.ReadAsStringAsync();
        var json = text.Split('\n').Select(l => l.Trim()).FirstOrDefault(l => l.StartsWith("data:"))?[5..].Trim() ?? text;
        var result = JsonDocument.Parse(json).RootElement.GetProperty("result");
        Assert.False(result.TryGetProperty("isError", out var isError) && isError.GetBoolean(), json);
        return result.GetProperty("content")[0].GetProperty("text").GetString()!;
    }

    private async Task<JsonElement> CallJsonAsync(string clerkUserId, string tool, object arguments) =>
        JsonDocument.Parse(await CallAsync(clerkUserId, tool, arguments)).RootElement;

    [Fact]
    public async Task A_name_only_one_plant_has_gives_one_candidate()
    {
        var person = await PersonAsync(ApiFactory.McpPilot);
        var word = Word();
        var id = await AddPlantAsync(person, word);
        await AddPlantAsync(person, Word());

        var found = await CallJsonAsync(ApiFactory.McpPilot, "find_plant", new { query = word });

        Assert.Equal(1, found.GetProperty("total").GetInt32());
        var candidate = Assert.Single(found.GetProperty("candidates").EnumerateArray());
        Assert.Equal(id, candidate.GetProperty("id").GetGuid());
        Assert.Equal(word, candidate.GetProperty("name").GetString());
    }

    [Fact]
    public async Task A_word_several_plants_share_gives_several_candidates()
    {
        var person = await PersonAsync(ApiFactory.McpPilot);
        var word = Word();
        await AddPlantAsync(person, $"{word} red");
        await AddPlantAsync(person, $"{word} blue");

        var found = await CallJsonAsync(ApiFactory.McpPilot, "find_plant", new { query = word });

        Assert.Equal(2, found.GetProperty("total").GetInt32());
        Assert.Equal(2, found.GetProperty("candidates").GetArrayLength());
    }

    [Fact]
    public async Task Recent_care_lists_the_entries_in_the_window_newest_first()
    {
        var person = await PersonAsync(ApiFactory.McpPilot);
        var plantId = await AddPlantAsync(person, Word());
        await AddCareAsync(person, plantId, 10, "Fertilised");
        await AddCareAsync(person, plantId, 2, "Watered", "Soaked it");
        await AddCareAsync(person, plantId, 30, "Watered");
        await AddCareAsync(person, Guid.NewGuid(), 1, "Watered");

        var care = await CallJsonAsync(ApiFactory.McpPilot, "recent_care", new { plantId });

        Assert.Equal(14, care.GetProperty("days").GetInt32());
        Assert.Equal(2, care.GetProperty("total").GetInt32());
        var entries = care.GetProperty("entries").EnumerateArray().ToList();
        Assert.Equal([Today.AddDays(-2).ToString("yyyy-MM-dd"), Today.AddDays(-10).ToString("yyyy-MM-dd")],
            entries.Select(e => e.GetProperty("date").GetString()));
        Assert.Equal("Watered", entries[0].GetProperty("kind").GetString());
        Assert.Equal("Soaked it", entries[0].GetProperty("note").GetString());

        var wider = await CallJsonAsync(ApiFactory.McpPilot, "recent_care", new { plantId, days = 60 });
        Assert.Equal(3, wider.GetProperty("entries").GetArrayLength());
    }

    [Fact]
    public async Task Recent_care_names_an_entry_by_the_last_name_its_removed_kind_had()
    {
        var person = await PersonAsync(ApiFactory.McpPilot);
        var plantId = await AddPlantAsync(person, Word());
        var kindId = Guid.NewGuid();
        var now = DateTimeOffset.UtcNow;
        await PushAsync(person, new("ownCareKinds", JsonSerializer.SerializeToElement(
            new { id = kindId, createdAt = now, updatedAt = now, name = "Misted" }, ApiFactory.Json)));
        await PushAsync(person, new("careLogs", JsonSerializer.SerializeToElement(
            new
            {
                id = Guid.NewGuid(), createdAt = now, updatedAt = now, plantId, occurredOn = Today.ToString("yyyy-MM-dd"),
                kind = "Rotated", ownKindId = kindId, ownKindName = "Misted",
            }, ApiFactory.Json)));
        var later = now.AddSeconds(1);
        await PushAsync(person, new("ownCareKinds", JsonSerializer.SerializeToElement(
            new { id = kindId, createdAt = now, updatedAt = later, deletedAt = later, name = "Fogged" }, ApiFactory.Json)));

        var care = await CallJsonAsync(ApiFactory.McpPilot, "recent_care", new { plantId });

        Assert.Equal("Fogged", Assert.Single(care.GetProperty("entries").EnumerateArray()).GetProperty("kind").GetString());
    }

    [Fact]
    public async Task Recent_care_for_an_unknown_plant_says_so()
    {
        await PersonAsync(ApiFactory.McpPilot);

        var text = await CallAsync(ApiFactory.McpPilot, "recent_care", new { plantId = Guid.NewGuid() });

        Assert.Contains("no plant with that id", text);
    }

    [Fact]
    public async Task A_grant_that_is_turned_off_answers_with_the_problem()
    {
        var person = await PersonAsync(ApiFactory.McpPilot2);
        await CallAsync(ApiFactory.McpPilot2, "find_plant", new { query = "anything" });

        await SetEnabledAsync(person.PersonId, false);
        try
        {
            var text = await CallAsync(ApiFactory.McpPilot2, "find_plant", new { query = "anything" });
            Assert.Equal("The connection to Stikling has been turned off for this account.", text);
        }
        finally
        {
            await SetEnabledAsync(person.PersonId, true);
        }

        var again = await CallJsonAsync(ApiFactory.McpPilot2, "find_plant", new { query = "anything" });
        Assert.Equal(0, again.GetProperty("total").GetInt32());
    }

    private Task SetEnabledAsync(Guid personId, bool enabled) =>
        api.WithDbAsync(async db =>
        {
            var grant = await db.McpGrants.SingleAsync(g => g.PersonId == personId);
            grant.Enabled = enabled;
            await db.SaveChangesAsync();
        });

    [Theory]
    [InlineData("GET")]
    [InlineData("DELETE")]
    public async Task Only_post_reaches_mcp(string method)
    {
        using var request = new HttpRequestMessage(new HttpMethod(method), "/mcp");
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", api.McpTokenFor(ApiFactory.McpPilot));
        request.Headers.Accept.ParseAdd("text/event-stream");

        using var response = await api.CreateClient().SendAsync(request);

        Assert.Equal(HttpStatusCode.MethodNotAllowed, response.StatusCode);
    }

    [Fact]
    public async Task A_body_over_16_KB_is_turned_away()
    {
        var query = new string('a', 17 * 1024);
        var body = JsonSerializer.Serialize(new
        {
            jsonrpc = "2.0",
            id = 1,
            method = "tools/call",
            @params = new { name = "find_plant", arguments = new { query } },
        });

        using var response = await api.CreateClient().SendAsync(Post(api.McpTokenFor(ApiFactory.McpPilot), body));

        Assert.Equal(HttpStatusCode.RequestEntityTooLarge, response.StatusCode);
    }

    [Fact]
    public async Task Mcp_is_not_there_when_it_is_turned_off()
    {
        using var factory = api.InEnvironment("Testing", new() { ["Mcp:Enabled"] = "false" });
        var body = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""";

        using var response = await factory.CreateClient().SendAsync(Post(api.McpTokenFor(ApiFactory.McpPilot), body));

        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
    }
}
