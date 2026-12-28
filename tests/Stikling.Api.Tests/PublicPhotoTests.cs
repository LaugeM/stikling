using System.Collections.Concurrent;
using System.Data.Common;
using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Api.Data;
using Stikling.Core.Models;
using Stikling.Core.Sharing;
using Stikling.Core.Sync;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Tests;

/// <summary>
/// Which photos of a public page are served, right after each change that should take one away, and how many
/// queries it takes. The other rules of the page are in <see cref="PublicPageTests"/>.
/// </summary>
[Collection(ApiCollection.Name)]
public class PublicPhotoTests(ApiFactory api)
{
    private static readonly DateTimeOffset Monday = new(2026, 9, 28, 12, 0, 0, TimeSpan.Zero);

    private record Owner(HttpClient Client, Guid CollectionId);

    private async Task<Owner> SignIn()
    {
        var client = api.ClientFor(ApiFactory.NewClerkUserId());
        var me = await client.GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json);
        return new Owner(client, me!.Collections.Single().Id);
    }

    private static async Task Push(Owner me, string kind, object record)
    {
        var sent = await me.Client.PostAsJsonAsync($"/collections/{me.CollectionId}/records",
            new PushRequest([new SyncRecord(kind, JsonSerializer.SerializeToElement(record, ApiFactory.Json))]), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, sent.StatusCode);
        Assert.Empty((await sent.Content.ReadFromJsonAsync<PushResponse>(ApiFactory.Json))!.Refused);
    }

    // Each change is a minute after the one before, or the server would keep the older version
    private static Task Plant(Owner me, Guid id, Guid? cover = null, Guid? from = null, bool hidden = false, bool deleted = false, int change = 0) =>
        Push(me, "plants", new
        {
            id, createdAt = Monday, updatedAt = Monday.AddMinutes(change), deletedAt = deleted ? Monday.AddMinutes(change) : (DateTimeOffset?)null,
            nickname = "Mona", coverPhotoId = cover, fromPropagationId = from, hiddenFromPublicPage = hidden,
        });

    private static Task Cutting(Owner me, Guid id, Guid? cover = null, string stage = "Started") =>
        Push(me, "propagations", new
        {
            id, createdAt = Monday, updatedAt = Monday, nickname = "Cutting", stage, type = "Cutting", startedOn = "2026-09-01", coverPhotoId = cover, initialCount = 1,
        });

    private static Task Photo(Owner me, Guid id, Guid subjectId, int daysAgo = 5, SubjectType type = SubjectType.Plant, bool hidden = false, bool deleted = false, int change = 0) =>
        Push(me, "photos", new
        {
            id, createdAt = Monday, updatedAt = Monday.AddMinutes(change), deletedAt = deleted ? Monday.AddMinutes(change) : (DateTimeOffset?)null,
            subjectType = type, subjectId, takenAt = Monday.AddDays(-daysAgo), width = 1600, height = 1200, hiddenFromPublicPage = hidden,
        });

    private static async Task<Guid> Uploaded(Owner me, Guid subjectId, int daysAgo = 5, SubjectType type = SubjectType.Plant, string[]? sizes = null, Guid? id = null)
    {
        var photo = id ?? Guid.NewGuid();
        await Photo(me, photo, subjectId, daysAgo, type);
        foreach (var size in sizes ?? ["full", "thumb"])
        {
            var bytes = new byte[200];
            new byte[] { 0xFF, 0xD8, 0xFF }.CopyTo(bytes, 0);
            var response = await me.Client.PutAsync($"/collections/{me.CollectionId}/photos/{photo}/{size}", new ByteArrayContent(bytes));
            Assert.Equal(HttpStatusCode.NoContent, response.StatusCode);
        }
        return photo;
    }

    private static async Task<string> TurnOn(Owner me, bool stories = false, bool cuttings = true)
    {
        var response = await me.Client.PostAsJsonAsync($"/collections/{me.CollectionId}/public-page", new TurnOnPublicPageRequest("Europe/Copenhagen", "en"), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.Created, response.StatusCode);
        var page = await response.Content.ReadFromJsonAsync<PublicPageInfo>(ApiFactory.Json);
        var changed = await me.Client.PutAsJsonAsync($"/collections/{me.CollectionId}/public-page", new UpdatePublicPageRequest(
            null, null, PublicPageLayout.Shelves, PublicPageOrder.Newest, cuttings, false, false, stories, false, null, "Europe/Copenhagen"), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, changed.StatusCode);
        return page!.Url[(page.Url.LastIndexOf('/') + 1)..];
    }

    private async Task<HttpStatusCode> Ask(string token, Guid photo, string size = "thumb", HttpClient? client = null) =>
        (await (client ?? api.CreateClient()).GetAsync($"/s/{token}/photos/{photo}/{size}")).StatusCode;

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task A_page_turned_off_answers_410_on_the_next_request(bool stories)
    {
        var me = await SignIn();
        var plant = Guid.NewGuid();
        await Plant(me, plant);
        var photo = await Uploaded(me, plant);
        var token = await TurnOn(me, stories);
        Assert.Equal(HttpStatusCode.OK, await Ask(token, photo));

        Assert.Equal(HttpStatusCode.NoContent, (await me.Client.DeleteAsync($"/collections/{me.CollectionId}/public-page")).StatusCode);

        Assert.Equal(HttpStatusCode.Gone, await Ask(token, photo));
        Assert.Equal(HttpStatusCode.Gone, await Ask(token, photo, "full"));
    }

    [Theory]
    [InlineData("photo hidden", false)]
    [InlineData("photo hidden", true)]
    [InlineData("photo deleted", false)]
    [InlineData("photo deleted", true)]
    [InlineData("plant hidden", false)]
    [InlineData("plant hidden", true)]
    [InlineData("plant deleted", false)]
    [InlineData("plant deleted", true)]
    public async Task What_is_hidden_or_deleted_answers_404_on_the_next_request(string change, bool stories)
    {
        var me = await SignIn();
        var plant = Guid.NewGuid();
        var photo = Guid.NewGuid();
        await Plant(me, plant, cover: photo);
        await Uploaded(me, plant, id: photo);
        var token = await TurnOn(me, stories);
        Assert.Equal(HttpStatusCode.OK, await Ask(token, photo));

        await (change switch
        {
            "photo hidden" => Photo(me, photo, plant, hidden: true, change: 1),
            "photo deleted" => Photo(me, photo, plant, deleted: true, change: 1),
            "plant hidden" => Plant(me, plant, cover: photo, hidden: true, change: 1),
            _ => Plant(me, plant, cover: photo, deleted: true, change: 1),
        });

        Assert.Equal(HttpStatusCode.NotFound, await Ask(token, photo));
        Assert.Equal(HttpStatusCode.NotFound, await Ask(token, photo, "full"));
    }

    [Fact]
    public async Task Without_a_chosen_cover_only_the_newest_photo_is_served()
    {
        var me = await SignIn();
        var plant = Guid.NewGuid();
        await Plant(me, plant);
        var older = await Uploaded(me, plant, daysAgo: 9);
        var newest = await Uploaded(me, plant, daysAgo: 2);
        var token = await TurnOn(me);

        Assert.Equal(HttpStatusCode.OK, await Ask(token, newest));
        Assert.Equal(HttpStatusCode.NotFound, await Ask(token, older));

        // The next newest takes over when it goes
        await Photo(me, newest, plant, daysAgo: 2, deleted: true, change: 1);
        Assert.Equal(HttpStatusCode.NotFound, await Ask(token, newest));
        Assert.Equal(HttpStatusCode.OK, await Ask(token, older));
    }

    [Fact]
    public async Task A_photo_whose_full_image_has_not_arrived_is_never_a_cover()
    {
        var me = await SignIn();
        var plant = Guid.NewGuid();
        var chosen = Guid.NewGuid();
        await Plant(me, plant, cover: chosen);
        await Uploaded(me, plant, daysAgo: 1, sizes: ["thumb"], id: chosen);
        var other = await Uploaded(me, plant, daysAgo: 9);
        var token = await TurnOn(me);

        Assert.Equal(HttpStatusCode.NotFound, await Ask(token, chosen));
        Assert.Equal(HttpStatusCode.OK, await Ask(token, other));
    }

    [Fact]
    public async Task A_cutting_shows_its_cover_only_while_the_cuttings_are_on()
    {
        var me = await SignIn();
        var cutting = Guid.NewGuid();
        await Cutting(me, cutting);
        var older = await Uploaded(me, cutting, daysAgo: 9, type: SubjectType.Propagation);
        var newest = await Uploaded(me, cutting, daysAgo: 2, type: SubjectType.Propagation);
        var token = await TurnOn(me);

        Assert.Equal(HttpStatusCode.OK, await Ask(token, newest));
        Assert.Equal(HttpStatusCode.NotFound, await Ask(token, older));

        var off = await me.Client.PutAsJsonAsync($"/collections/{me.CollectionId}/public-page", new UpdatePublicPageRequest(
            null, null, PublicPageLayout.Shelves, PublicPageOrder.Newest, false, false, false, true, false, null, "Europe/Copenhagen"), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, off.StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, await Ask(token, newest));
    }

    // The queries

    private sealed class Queries : DbCommandInterceptor
    {
        public ConcurrentQueue<string> Sql { get; } = new();

        public override ValueTask<InterceptionResult<DbDataReader>> ReaderExecutingAsync(
            DbCommand command, CommandEventData eventData, InterceptionResult<DbDataReader> result, CancellationToken cancellationToken = default)
        {
            Sql.Enqueue(command.CommandText);
            return base.ReaderExecutingAsync(command, eventData, result, cancellationToken);
        }
    }

    [Fact]
    public async Task Share_links_and_public_pages_find_cuttings_and_potted_plants_by_the_indexed_columns()
    {
        var me = await SignIn();
        var rooting = Guid.NewGuid();
        var plant = Guid.NewGuid();
        await Cutting(me, rooting, stage: "Done");
        await Plant(me, plant, from: rooting);
        var photo = await Uploaded(me, rooting, daysAgo: 20, type: SubjectType.Propagation);
        var token = await TurnOn(me, stories: true);
        var response = await me.Client.PostAsJsonAsync($"/collections/{me.CollectionId}/shares",
            new CreateShareLinkRequest(SubjectType.Plant, plant, "Europe/Copenhagen"), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.Created, response.StatusCode);
        var share = await response.Content.ReadFromJsonAsync<ShareLinkInfo>(ApiFactory.Json);

        var queries = new Queries();
        await using var watched = api.WithWebHostBuilder(builder => builder.ConfigureTestServices(services =>
            services.ConfigureDbContext<StiklingDbContext>(options => options.AddInterceptors(queries))));
        using var client = watched.CreateClient();

        async Task ReadsBy(string path, string kind, string column)
        {
            queries.Sql.Clear();
            Assert.Equal(HttpStatusCode.OK, (await client.GetAsync(path)).StatusCode);
            Assert.DoesNotContain(queries.Sql, sql => sql.Contains("JSON_VALUE"));
            Assert.Contains(queries.Sql, sql => sql.Contains($"[Kind] = N'{kind}'")
                && sql.Contains("[DeletedAt] IS NULL") && sql.Contains($"[{column}] ="));
        }

        await ReadsBy("/s" + new Uri(share!.Url).AbsolutePath, "propagations", "ParentPlantId");
        await ReadsBy($"/s/{token}/plants/{plant}", "propagations", "ParentPlantId");
        await ReadsBy($"/s/{token}/photos/{photo}/thumb", "plants", "FromPropagationId");
    }

    [Fact]
    public async Task A_photo_takes_as_few_queries_as_its_page_needs()
    {
        var me = await SignIn();
        var plant = Guid.NewGuid();
        var chosen = Guid.NewGuid();
        await Plant(me, plant, cover: chosen);
        await Uploaded(me, plant, id: chosen);
        var unchosen = Guid.NewGuid();
        await Plant(me, unchosen);
        var newest = await Uploaded(me, unchosen);
        var rooting = Guid.NewGuid();
        await Cutting(me, rooting, stage: "Done");
        await Plant(me, Guid.NewGuid(), from: rooting);
        var rooted = await Uploaded(me, rooting, daysAgo: 20, type: SubjectType.Propagation);
        var token = await TurnOn(me);

        var counter = new Queries();
        await using var counting = api.WithWebHostBuilder(builder => builder.ConfigureTestServices(services =>
            services.ConfigureDbContext<StiklingDbContext>(options => options.AddInterceptors(counter))));
        var client = counting.CreateClient();

        async Task Takes(int queries, HttpStatusCode answer, Guid photo)
        {
            counter.Sql.Clear();
            Assert.Equal(answer, await Ask(token, photo, client: client));
            Assert.Equal(queries, counter.Sql.Count);
        }

        // Two find the page, by the share links and then the public pages, and one finds the photo and all it is decided by
        await Takes(3, HttpStatusCode.OK, chosen);
        // One more for the plant's other photos, to know this is the newest
        await Takes(4, HttpStatusCode.OK, newest);
        await Takes(3, HttpStatusCode.NotFound, rooted);

        var stories = await me.Client.PutAsJsonAsync($"/collections/{me.CollectionId}/public-page", new UpdatePublicPageRequest(
            null, null, PublicPageLayout.Shelves, PublicPageOrder.Newest, true, false, false, true, false, null, "Europe/Copenhagen"), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, stories.StatusCode);
        await Takes(3, HttpStatusCode.OK, newest);
        // One more for the plants potted up from it
        await Takes(4, HttpStatusCode.OK, rooted);
    }
}
