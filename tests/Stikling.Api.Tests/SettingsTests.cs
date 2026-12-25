using System.Data.Common;
using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Data.SqlClient;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Api.Data;

namespace Stikling.Api.Tests;

[Collection(ApiCollection.Notifications)]
public class SettingsTests(ApiFactory api)
{
    private static readonly DateTimeOffset Monday = new(2026, 9, 28, 12, 0, 0, TimeSpan.Zero);
    private static readonly Guid SettingsId = Guid.NewGuid();

    private static JsonElement Settings(DateTimeOffset updatedAt, string theme) =>
        JsonSerializer.SerializeToElement(new { id = SettingsId, updatedAt, theme }, ApiFactory.Json);

    private static async Task<string?> PutTheme(HttpClient client, DateTimeOffset updatedAt, string theme)
    {
        var response = await client.PutAsJsonAsync("/me/settings", Settings(updatedAt, theme), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        return (await response.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("theme").GetString();
    }

    private static async Task<string?> GetTheme(HttpClient client) =>
        (await client.GetFromJsonAsync<JsonElement>("/me/settings")).GetProperty("theme").GetString();

    [Fact]
    public async Task There_are_none_until_a_device_sends_them()
    {
        var client = api.ClientFor(ApiFactory.NewClerkUserId());

        var response = await client.GetAsync("/me/settings");

        Assert.Equal(HttpStatusCode.NoContent, response.StatusCode);
    }

    [Fact]
    public async Task Settings_sent_from_one_device_reach_the_others()
    {
        var clerkUserId = ApiFactory.NewClerkUserId();
        var computer = api.ClientFor(clerkUserId);
        var phone = api.ClientFor(clerkUserId);

        await PutTheme(computer, Monday, "Dark");

        Assert.Equal("Dark", await GetTheme(phone));
    }

    [Fact]
    public async Task The_newest_settings_are_kept()
    {
        var client = api.ClientFor(ApiFactory.NewClerkUserId());
        await PutTheme(client, Monday.AddHours(1), "Dark");

        var kept = await PutTheme(client, Monday, "Light");

        Assert.Equal("Dark", kept);
        Assert.Equal("Dark", await GetTheme(client));
        Assert.Equal("Light", await PutTheme(client, Monday.AddHours(2), "Light"));
    }

    private static async Task<HttpResponseMessage> CreateAsync(HttpClient client, DateTimeOffset at, string theme)
    {
        using var request = new HttpRequestMessage(HttpMethod.Put, "/me/settings")
        {
            Content = JsonContent.Create(Settings(at, theme), options: ApiFactory.Json)
        };
        request.Headers.IfNoneMatch.Add(System.Net.Http.Headers.EntityTagHeaderValue.Any);
        return await client.SendAsync(request);
    }

    [Fact]
    public async Task A_first_put_returns_the_record_it_created()
    {
        var client = api.ClientFor(ApiFactory.NewClerkUserId());
        using var response = await CreateAsync(client, Monday, "Dark");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("Dark", (await response.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("theme").GetString());
        Assert.Equal("Dark", await GetTheme(client));
    }

    [Fact]
    public async Task A_first_put_leaves_existing_settings_unchanged_even_when_newer()
    {
        var client = api.ClientFor(ApiFactory.NewClerkUserId());
        await PutTheme(client, Monday, "Dark");
        var before = await client.GetStringAsync("/me/settings");

        using var response = await CreateAsync(client, Monday.AddHours(1), "Light");

        Assert.Equal(HttpStatusCode.PreconditionFailed, response.StatusCode);
        Assert.Equal(before, await client.GetStringAsync("/me/settings"));
        Assert.Equal("Light", await PutTheme(client, Monday.AddHours(1), "Light"));
    }

    [Fact]
    public async Task Only_one_of_two_simultaneous_first_puts_creates_settings()
    {
        var user = ApiFactory.NewClerkUserId();
        var pause = new PauseSettingsRead();
        await using var application = api.WithWebHostBuilder(builder => builder.ConfigureTestServices(services =>
            services.ConfigureDbContext<StiklingDbContext>(options => options.AddInterceptors(pause))));
        using var client = application.CreateClient();
        client.DefaultRequestHeaders.Authorization = new("Bearer", api.TokenFor(user));
        using var me = await client.GetAsync("/me");
        me.EnsureSuccessStatusCode();

        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var first = CreateAsync(client, Monday, "Dark");
        Task<HttpResponseMessage> second;
        try
        {
            var owner = await pause.FirstRead.Task.WaitAsync(timeout.Token);
            second = CreateAsync(client, Monday.AddHours(1), "Light");
            var waiter = await pause.SecondStarted.Task.WaitAsync(timeout.Token);
            // Wait for SQL Server to confirm the second SELECT is blocked by the first transaction.
            // Without the key-range lock the second SELECT completes and both see an empty table.
            await api.WithDbAsync(async db =>
            {
                while (!await db.Database.SqlQuery<int>($"""
                    SELECT session_id AS [Value] FROM sys.dm_exec_requests
                    WHERE session_id = {waiter} AND blocking_session_id = {owner}
                    """).AnyAsync(timeout.Token))
                {
                    Assert.False(second.IsCompleted, "The second PUT passed the first settings read.");
                    await Task.Delay(20, timeout.Token);
                }
            });
        }
        finally
        {
            pause.Resume.TrySetResult();
        }

        using var created = await first;
        using var refused = await second;
        Assert.Equal(HttpStatusCode.OK, created.StatusCode);
        Assert.Equal(HttpStatusCode.PreconditionFailed, refused.StatusCode);
        Assert.Equal(await created.Content.ReadAsStringAsync(), await client.GetStringAsync("/me/settings"));
    }

    private sealed class PauseSettingsRead : DbCommandInterceptor
    {
        public TaskCompletionSource<int> FirstRead { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public TaskCompletionSource<int> SecondStarted { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public TaskCompletionSource Resume { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);

        public override ValueTask<InterceptionResult<DbDataReader>> ReaderExecutingAsync(
            DbCommand command, CommandEventData eventData, InterceptionResult<DbDataReader> result, CancellationToken cancellationToken = default)
        {
            if (FirstRead.Task.IsCompleted && command.CommandText.Contains("PersonSettings"))
                SecondStarted.TrySetResult(((SqlConnection)command.Connection!).ServerProcessId);
            return ValueTask.FromResult(result);
        }

        public override async ValueTask<DbDataReader> ReaderExecutedAsync(
            DbCommand command, CommandExecutedEventData eventData, DbDataReader result, CancellationToken cancellationToken = default)
        {
            if (command.CommandText.Contains("PersonSettings") &&
                FirstRead.TrySetResult(((SqlConnection)command.Connection!).ServerProcessId))
                await Resume.Task.WaitAsync(TimeSpan.FromSeconds(25), cancellationToken);
            return result;
        }
    }

    [Fact]
    public async Task Everyone_has_their_own()
    {
        var mine = api.ClientFor(ApiFactory.NewClerkUserId());
        var theirs = api.ClientFor(ApiFactory.NewClerkUserId());

        await PutTheme(mine, Monday, "Dark");
        await PutTheme(theirs, Monday, "Light");

        Assert.Equal("Dark", await GetTheme(mine));
        Assert.Equal("Light", await GetTheme(theirs));
    }

    [Fact]
    public async Task Settings_need_a_token()
    {
        var anonymous = api.CreateClient();

        var get = await anonymous.GetAsync("/me/settings");
        var put = await anonymous.PutAsJsonAsync("/me/settings", Settings(Monday, "Dark"), ApiFactory.Json);

        Assert.Equal(HttpStatusCode.Unauthorized, get.StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, put.StatusCode);
    }

    [Fact]
    public async Task Settings_need_an_id_and_an_updatedAt()
    {
        var client = api.ClientFor(ApiFactory.NewClerkUserId());

        var put = await client.PutAsJsonAsync("/me/settings", new { theme = "Dark" }, ApiFactory.Json);

        Assert.Equal(HttpStatusCode.BadRequest, put.StatusCode);
    }

    [Fact]
    public async Task Settings_changed_in_the_future_are_refused()
    {
        var client = api.ClientFor(ApiFactory.NewClerkUserId());

        var put = await client.PutAsJsonAsync("/me/settings", Settings(DateTimeOffset.UtcNow.AddDays(2), "Dark"), ApiFactory.Json);

        Assert.Equal(HttpStatusCode.BadRequest, put.StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await client.GetAsync("/me/settings")).StatusCode);
    }

    [Fact]
    public async Task Settings_larger_than_any_record_can_be_are_turned_away_before_they_are_read()
    {
        var client = api.ClientFor(ApiFactory.NewClerkUserId());
        var huge = new StringContent(
            $$"""{"id":"{{SettingsId}}","updatedAt":"{{Monday:O}}","theme":"{{new string('a', 2 * 1024 * 1024)}}"}""",
            System.Text.Encoding.UTF8, "application/json");

        var response = await client.PutAsync("/me/settings", huge);

        Assert.Equal(HttpStatusCode.RequestEntityTooLarge, response.StatusCode);
    }
}
