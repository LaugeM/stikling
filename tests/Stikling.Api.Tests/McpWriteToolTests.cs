using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Data;
using Stikling.Api.Mcp;
using Stikling.Core.Sync;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Tests;

/// <summary>
/// The tools at /mcp that write. The pilots are shared by every test in the run and each write counts toward
/// the daily limit, so McpPilot is used for at most 12 writes here, McpPilot3 only for the limit, and every
/// test makes plants of its own.
/// </summary>
[Collection(ApiCollection.Access)]
public class McpWriteToolTests(ApiFactory api)
{
    private record Person(Guid PersonId, Guid CollectionId, HttpClient App);

    private record Stored(Guid Id, Guid? CreatedBy, JsonElement Data);

    private static DateOnly Today =>
        DateOnly.FromDateTime(TimeZoneInfo.ConvertTimeBySystemTimeZoneId(DateTime.UtcNow, "Europe/Copenhagen"));

    private static string Word() => "Zz" + Guid.NewGuid().ToString("N")[..10];

    private async Task<Person> PersonAsync(string clerkUserId)
    {
        var app = api.ClientFor(clerkUserId);
        var me = await app.GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json);
        return new(me!.PersonId, me.Collections.Single().Id, app);
    }

    private static async Task<Guid> AddPlantAsync(Person person, Guid? wateringFeedId = null)
    {
        var id = Guid.NewGuid();
        await PushAsync(person, "plants", new
        {
            id, createdAt = DateTimeOffset.UtcNow, updatedAt = DateTimeOffset.UtcNow, nickname = Word(), wateringFeedId,
        });
        return id;
    }

    private static async Task<Guid> AddFeedAsync(Person person, string name)
    {
        var id = Guid.NewGuid();
        await PushAsync(person, "feeds", new
        {
            id, createdAt = DateTimeOffset.UtcNow, updatedAt = DateTimeOffset.UtcNow, name,
            products = new[] { new { name = "Silica", amount = 1, per = 1 } },
        });
        return id;
    }

    private static async Task<Guid> AddCaseAsync(Person person, Guid plantId, string status, bool withPlan)
    {
        var id = Guid.NewGuid();
        var stepId = Guid.NewGuid();
        await PushAsync(person, "pestCases", new
        {
            id, createdAt = DateTimeOffset.UtcNow, updatedAt = DateTimeOffset.UtcNow,
            pest = "Thrips",
            startedOn = Today.AddDays(-3).ToString("yyyy-MM-dd"),
            status,
            scope = "PickedPlants",
            plantIds = new[] { plantId },
            intervalDays = 5,
            planName = withPlan ? "Thrips plan" : null,
            planSteps = withPlan ? new[] { new { id = stepId, daysAfter = 0, what = "Neem spray" } } : null,
            planStartedOn = withPlan ? Today.ToString("yyyy-MM-dd") : null,
        });
        return stepId;
    }

    private static async Task PushAsync(Person person, string kind, object record)
    {
        var sent = new SyncRecord(kind, JsonSerializer.SerializeToElement(record, ApiFactory.Json));
        var response = await person.App.PostAsJsonAsync($"/collections/{person.CollectionId}/records", new PushRequest([sent]), ApiFactory.Json);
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
    private async Task<string> CallAsync(string clerkUserId, string tool, object arguments, string? scope = "plants:read care:append")
    {
        var body = JsonSerializer.Serialize(new
        {
            jsonrpc = "2.0",
            id = 1,
            method = "tools/call",
            @params = new { name = tool, arguments },
        });
        using var response = await api.CreateClient().SendAsync(Post(api.McpTokenFor(clerkUserId, scope), body));
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);

        var text = await response.Content.ReadAsStringAsync();
        var json = text.Split('\n').Select(l => l.Trim()).FirstOrDefault(l => l.StartsWith("data:"))?[5..].Trim() ?? text;
        var result = JsonDocument.Parse(json).RootElement.GetProperty("result");
        Assert.False(result.TryGetProperty("isError", out var isError) && isError.GetBoolean(), json);
        return result.GetProperty("content")[0].GetProperty("text").GetString()!;
    }

    private async Task<JsonElement> CallJsonAsync(string clerkUserId, string tool, object arguments) =>
        JsonDocument.Parse(await CallAsync(clerkUserId, tool, arguments)).RootElement;

    /// <summary>The records of one kind in the person's collection that pass the filter, read from the database.</summary>
    private async Task<List<Stored>> StoredAsync(Person person, string kind, Func<JsonElement, bool> filter)
    {
        var found = new List<Stored>();
        await api.WithDbAsync(async db =>
        {
            var rows = await db.Records.AsNoTracking().Where(r => r.CollectionId == person.CollectionId && r.Kind == kind).ToListAsync();
            found = [.. rows.Select(r => new Stored(r.Id, r.CreatedBy, JsonDocument.Parse(r.Data).RootElement.Clone())).Where(s => filter(s.Data))];
        });
        return found;
    }

    private static bool ForPlant(JsonElement data, Guid plantId) =>
        data.TryGetProperty("plantId", out var id) && id.GetGuid() == plantId;

    private static bool TreatedPlant(JsonElement data, Guid plantId) =>
        data.TryGetProperty("treatedPlantIds", out var ids) && ids.EnumerateArray().Any(i => i.GetGuid() == plantId);

    private Task<List<Stored>> CareFor(Person person, Guid plantId) => StoredAsync(person, "careLogs", d => ForPlant(d, plantId));

    private Task<List<Stored>> TreatmentsFor(Person person, Guid plantId) =>
        StoredAsync(person, "pestTreatments", d => TreatedPlant(d, plantId));

    [Fact]
    public async Task Watering_a_plant_saves_one_entry_and_a_receipt()
    {
        var person = await PersonAsync(ApiFactory.McpPilot);
        var plantId = await AddPlantAsync(person);

        var answer = await CallJsonAsync(ApiFactory.McpPilot, "log_care", new { plantId, kind = "watered" });

        Assert.StartsWith("Saved: watered", answer.GetProperty("message").GetString());
        Assert.Equal(Today.ToString("yyyy-MM-dd"), answer.GetProperty("date").GetString());
        var saved = Assert.Single(await CareFor(person, plantId));
        Assert.Equal("Watered", saved.Data.GetProperty("kind").GetString());
        Assert.Equal(Today.ToString("yyyy-MM-dd"), saved.Data.GetProperty("occurredOn").GetString());
        Assert.Equal(person.PersonId, saved.CreatedBy);
        await api.WithDbAsync(async db =>
        {
            var receipts = await db.McpReceipts.Where(r => r.PersonId == person.PersonId && r.Tool == "log_care").ToListAsync();
            Assert.Contains(receipts, r => r.Records.Contains(saved.Id.ToString()));
        });
    }

    [Fact]
    public async Task A_moisture_reading_is_saved_and_one_out_of_range_is_refused()
    {
        var person = await PersonAsync(ApiFactory.McpPilot);
        var plantId = await AddPlantAsync(person);

        var answer = await CallJsonAsync(ApiFactory.McpPilot, "log_care", new { plantId, kind = "moisture", moisture = 7 });
        var refused = await CallAsync(ApiFactory.McpPilot, "log_care", new { plantId, kind = "moisture", moisture = 11 });

        Assert.Equal(7, answer.GetProperty("moisture").GetInt32());
        Assert.Equal("Give the moisture reading as a whole number from 0 to 10.", refused);
        var saved = Assert.Single(await CareFor(person, plantId));
        Assert.Equal("MoistureReading", saved.Data.GetProperty("kind").GetString());
        Assert.Equal(7, saved.Data.GetProperty("moisture").GetInt32());
    }

    [Fact]
    public async Task Watering_a_plant_with_a_feed_saves_no_feed_and_says_it_usually_gets_one()
    {
        var person = await PersonAsync(ApiFactory.McpPilot);
        var feedId = await AddFeedAsync(person, "Aroid feed");
        var plantId = await AddPlantAsync(person, feedId);

        var answer = await CallJsonAsync(ApiFactory.McpPilot, "log_care", new { plantId, kind = "watered" });

        Assert.Equal("Aroid feed", answer.GetProperty("usualFeed").GetString());
        Assert.Contains("usually gets Aroid feed", answer.GetProperty("message").GetString());
        var saved = Assert.Single(await CareFor(person, plantId));
        Assert.Equal("Watered", saved.Data.GetProperty("kind").GetString());
    }

    [Theory]
    [InlineData("log_care")]
    [InlineData("log_pest_treatment")]
    public async Task A_token_that_may_only_read_cannot_write(string tool)
    {
        var person = await PersonAsync(ApiFactory.McpPilot);
        var plantId = await AddPlantAsync(person);
        object arguments = tool == "log_care"
            ? new { plantId, kind = "watered" }
            : new { plantIds = new[] { plantId }, pest = "thrips", used = "neem oil" };

        var text = await CallAsync(ApiFactory.McpPilot, tool, arguments, scope: "plants:read");

        Assert.Equal(McpGrants.NoAppendScope, text);
        Assert.Empty(await CareFor(person, plantId));
        Assert.Empty(await TreatmentsFor(person, plantId));
    }

    [Fact]
    public async Task The_same_call_twice_is_saved_once_unless_again_is_true()
    {
        var person = await PersonAsync(ApiFactory.McpPilot);
        var plantId = await AddPlantAsync(person);

        await CallAsync(ApiFactory.McpPilot, "log_care", new { plantId, kind = "watered" });
        var second = await CallAsync(ApiFactory.McpPilot, "log_care", new { plantId, kind = "watered" });

        Assert.StartsWith("The same entry was saved less than 2 minutes ago", second);
        Assert.Single(await CareFor(person, plantId));

        var third = await CallJsonAsync(ApiFactory.McpPilot, "log_care", new { plantId, kind = "watered", again = true });

        Assert.StartsWith("Saved: watered", third.GetProperty("message").GetString());
        Assert.Equal(2, (await CareFor(person, plantId)).Count);
    }

    [Fact]
    public async Task A_person_who_used_the_day_s_writes_gets_the_limit_and_nothing_is_saved()
    {
        var person = await PersonAsync(ApiFactory.McpPilot3);
        var plantId = await AddPlantAsync(person);
        await api.WithDbAsync(async db =>
        {
            for (var i = 0; i < McpReceipts.DailyLimit; i++)
            {
                db.McpReceipts.Add(new McpReceipt
                {
                    Id = Guid.NewGuid(), PersonId = person.PersonId, CollectionId = person.CollectionId, Tool = "log_care",
                    RequestHash = Guid.NewGuid().ToString("N") + Guid.NewGuid().ToString("N"), Records = "[]",
                    CreatedAt = DateTimeOffset.UtcNow,
                });
            }
            await db.SaveChangesAsync();
        });

        var text = await CallAsync(ApiFactory.McpPilot3, "log_care", new { plantId, kind = "watered" });

        Assert.StartsWith("Stikling takes at most 30 entries a day", text);
        Assert.Empty(await CareFor(person, plantId));
    }

    [Fact]
    public async Task A_pest_treatment_with_no_case_asks_which_pest_and_then_opens_a_case()
    {
        var person = await PersonAsync(ApiFactory.McpPilot);
        var plantId = await AddPlantAsync(person);
        var plantIds = new[] { plantId };

        var asked = await CallAsync(ApiFactory.McpPilot, "log_pest_treatment", new { plantIds });
        Assert.StartsWith("There is no open pest case for these plants.", asked);
        Assert.Empty(await TreatmentsFor(person, plantId));

        var saved = await CallJsonAsync(ApiFactory.McpPilot, "log_pest_treatment", new { plantIds, pest = "thrips", used = "neem oil" });

        Assert.True(saved.GetProperty("newCase").GetBoolean());
        Assert.Equal("Thrips", saved.GetProperty("pest").GetString());
        Assert.Contains("against thrips today", saved.GetProperty("message").GetString());
        var treatment = Assert.Single(await TreatmentsFor(person, plantId));
        Assert.Equal("Treated", treatment.Data.GetProperty("kind").GetString());
        Assert.Equal("neem oil", treatment.Data.GetProperty("what").GetString());
        var caseId = saved.GetProperty("caseId").GetGuid();
        var cases = await StoredAsync(person, "pestCases", d => d.GetProperty("plantIds").EnumerateArray().Any(i => i.GetGuid() == plantId));
        Assert.Equal(caseId, Assert.Single(cases).Id);

        var again = await CallAsync(ApiFactory.McpPilot, "log_pest_treatment", new { plantIds, used = "soap" });
        Assert.StartsWith("This pest case already has a treatment today", again);
        Assert.Single(await TreatmentsFor(person, plantId));
    }

    [Fact]
    public async Task A_running_plan_asks_to_confirm_the_step_and_saves_it_when_it_is_confirmed()
    {
        var person = await PersonAsync(ApiFactory.McpPilot);
        var plantId = await AddPlantAsync(person);
        var stepId = await AddCaseAsync(person, plantId, "Active", withPlan: true);
        var plantIds = new[] { plantId };

        var asked = await CallAsync(ApiFactory.McpPilot, "log_pest_treatment", new { plantIds });
        Assert.StartsWith("This is step 1 of", asked);
        Assert.Empty(await TreatmentsFor(person, plantId));

        var saved = await CallJsonAsync(ApiFactory.McpPilot, "log_pest_treatment", new { plantIds, asPlanned = true });

        Assert.False(saved.GetProperty("newCase").GetBoolean());
        Assert.Contains("step 1 of 1 in Thrips plan", saved.GetProperty("step").GetString());
        var treatment = Assert.Single(await TreatmentsFor(person, plantId));
        Assert.Equal(stepId, treatment.Data.GetProperty("planStepId").GetGuid());
        Assert.Equal(1, treatment.Data.GetProperty("planRound").GetInt32());
    }

    [Fact]
    public async Task A_case_being_watched_is_not_treated_from_here()
    {
        var person = await PersonAsync(ApiFactory.McpPilot);
        var plantId = await AddPlantAsync(person);
        await AddCaseAsync(person, plantId, "Monitoring", withPlan: false);

        var text = await CallAsync(ApiFactory.McpPilot, "log_pest_treatment", new { plantIds = new[] { plantId }, used = "neem oil" });

        Assert.StartsWith("This pest case is being watched", text);
        Assert.Empty(await TreatmentsFor(person, plantId));
    }
}
