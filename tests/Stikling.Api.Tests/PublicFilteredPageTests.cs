using System.IO.Compression;
using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Data;
using Stikling.Core.Models;
using Stikling.Core.Sharing;

namespace Stikling.Api.Tests;

// Pages for part of a collection: one genus, one tag or what is up for swap
public partial class PublicPageTests
{
    private static string PartsPath(SignedIn me) => $"/collections/{me.CollectionId}/public-page/filtered";

    private static Task<HttpResponseMessage> TurnOnPart(SignedIn me, PublicPageFilterKind kind, string? value = null) =>
        me.Client.PostAsJsonAsync(PartsPath(me), new TurnOnFilteredPageRequest(kind, value, "Europe/Copenhagen", "en"), ApiFactory.Json);

    private static async Task<PublicPageInfo> PartOn(SignedIn me, PublicPageFilterKind kind, string? value = null)
    {
        var response = await TurnOnPart(me, kind, value);
        Assert.Equal(HttpStatusCode.Created, response.StatusCode);
        return (await response.Content.ReadFromJsonAsync<PublicPageInfo>(ApiFactory.Json))!;
    }

    private static async Task<List<PublicPageInfo>> Parts(SignedIn me) =>
        (await me.Client.GetFromJsonAsync<List<PublicPageInfo>>(PartsPath(me), ApiFactory.Json))!;

    private static Task<HttpResponseMessage> ChangePart(SignedIn me, PublicPageInfo page, UpdatePublicPageRequest settings) =>
        me.Client.PutAsJsonAsync($"{PartsPath(me)}/{page.Id}", settings, ApiFactory.Json);

    private static async Task<Guid> AddNamedPlant(SignedIn me, string nickname, string? genus = null, string[]? tags = null, string? spare = null)
    {
        var id = Guid.NewGuid();
        await Push(me, "plants", new
        {
            id, createdAt = Monday, updatedAt = Monday, nickname, genus, status = "Active", tags = tags ?? [], spare,
        });
        return id;
    }

    [Fact]
    public async Task A_page_for_one_genus_can_be_on_while_the_whole_page_is_off_and_shows_only_that_genus()
    {
        var me = await SignIn();
        await AddNamedPlant(me, "Carnosa", "Hoya");
        await AddNamedPlant(me, "Kerrii", "hoya");
        await AddNamedPlant(me, "Big leaf", "Monstera");

        var page = await PartOn(me, PublicPageFilterKind.Genus, " hoya ");

        Assert.Equal(new PublicPageFilter(PublicPageFilterKind.Genus, "Hoya"), page.Filter);
        Assert.Null(page.Name);
        Assert.Equal(22, TokenOf(page).Length);
        Assert.Equal(HttpStatusCode.NotFound, (await me.Client.GetAsync(Path(me))).StatusCode);
        Assert.Equal([page.Id], (await Parts(me)).Select(p => p.Id));

        var (status, html, _) = await Front(page);
        Assert.Equal(HttpStatusCode.OK, status);
        Assert.Contains("Carnosa", html);
        Assert.Contains("Kerrii", html);
        Assert.DoesNotContain("Big leaf", html);
        Assert.Contains("<h1>Hoya</h1>", html);
    }

    [Fact]
    public async Task The_same_part_asked_for_twice_is_the_same_page_and_the_whole_page_can_be_on_beside_it()
    {
        var me = await SignIn();
        var first = await PartOn(me, PublicPageFilterKind.Tag, "Rare");

        var again = await TurnOnPart(me, PublicPageFilterKind.Tag, "rare");
        var whole = await On(me);
        var swap = await PartOn(me, PublicPageFilterKind.Swap);

        Assert.Equal(HttpStatusCode.OK, again.StatusCode);
        Assert.Equal(first.Id, (await again.Content.ReadFromJsonAsync<PublicPageInfo>(ApiFactory.Json))!.Id);
        Assert.Null(whole.Filter);
        Assert.Equal(whole.Id, (await Get(me)).Id);
        Assert.Equal([first.Id, swap.Id], (await Parts(me)).Select(p => p.Id));
    }

    [Fact]
    public async Task A_genus_or_tag_without_a_name_is_turned_away()
    {
        var me = await SignIn();

        Assert.Equal(HttpStatusCode.BadRequest, (await TurnOnPart(me, PublicPageFilterKind.Genus, "  ")).StatusCode);
        Assert.Equal(HttpStatusCode.BadRequest, (await TurnOnPart(me, PublicPageFilterKind.Tag, new string('a', 101))).StatusCode);
        Assert.Empty(await Parts(me));
    }

    [Fact]
    public async Task A_page_of_what_is_up_for_swap_shows_only_what_is_offered_and_has_no_swap_or_wishlist_part()
    {
        var me = await SignIn();
        await AddNamedPlant(me, "Offered pothos", spare: "UpForSwap");
        await AddNamedPlant(me, "Kept monstera");
        await AddCutting(me, "Spare cutting", stage: "Rooted", spareCount: 2, initialCount: 3);
        await AddCutting(me, "My cutting");
        var page = await PartOn(me, PublicPageFilterKind.Swap);

        var (_, html, _) = await Front(page);

        Assert.Contains("Offered pothos", html);
        Assert.Contains("Spare cutting", html);
        Assert.DoesNotContain("Kept monstera", html);
        Assert.DoesNotContain("My cutting", html);
        Assert.Equal(HttpStatusCode.NotFound, (await Fetch($"/s/{TokenOf(page)}/swap")).Status);
        Assert.Equal(HttpStatusCode.NotFound, (await Fetch($"/s/{TokenOf(page)}/wishlist")).Status);
    }

    [Fact]
    public async Task Its_settings_change_but_it_never_gets_the_swap_or_wishlist_part_and_a_tag_page_never_gets_cuttings()
    {
        var me = await SignIn();
        var tag = await PartOn(me, PublicPageFilterKind.Tag, "Rare");
        var genus = await PartOn(me, PublicPageFilterKind.Genus, "Hoya");
        Assert.False(tag.ShowPropagations);
        Assert.True(genus.ShowPropagations);

        var response = await ChangePart(me, tag, Settings(title: " Rare ones ", layout: PublicPageLayout.PhotoWall, order: PublicPageOrder.Name,
            cuttings: true, swap: true, wishlist: true, stories: true, searchable: true));

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var saved = (await response.Content.ReadFromJsonAsync<PublicPageInfo>(ApiFactory.Json))!;
        Assert.Equal(("Rare ones", PublicPageLayout.PhotoWall, PublicPageOrder.Name), (saved.Title, saved.Layout, saved.Order));
        Assert.Equal((false, false, false, true, true), (saved.ShowPropagations, saved.ShowSwap, saved.ShowWishlist, saved.ShowStories, saved.Searchable));
        Assert.Equal(genus, (await Parts(me)).Single(p => p.Id == genus.Id));
    }

    [Fact]
    public async Task Turning_one_off_leaves_the_others_and_its_address_answers_turned_off()
    {
        var me = await SignIn();
        var hoya = await PartOn(me, PublicPageFilterKind.Genus, "Hoya");
        var swap = await PartOn(me, PublicPageFilterKind.Swap);

        var off = await me.Client.DeleteAsync($"{PartsPath(me)}/{hoya.Id}");

        Assert.Equal(HttpStatusCode.NoContent, off.StatusCode);
        Assert.Equal([swap.Id], (await Parts(me)).Select(p => p.Id));
        Assert.Equal(HttpStatusCode.Gone, (await Front(hoya)).Status);
        Assert.Equal(HttpStatusCode.OK, (await Front(swap)).Status);
        Assert.Equal(HttpStatusCode.NotFound, (await ChangePart(me, hoya, Settings())).StatusCode);
    }

    [Fact]
    public async Task Turning_off_the_whole_page_leaves_the_pages_for_part_of_it()
    {
        var me = await SignIn();
        await On(me);
        var hoya = await PartOn(me, PublicPageFilterKind.Genus, "Hoya");

        Assert.Equal(HttpStatusCode.NoContent, (await me.Client.DeleteAsync(Path(me))).StatusCode);

        Assert.Equal([hoya.Id], (await Parts(me)).Select(p => p.Id));
        Assert.Equal(HttpStatusCode.OK, (await Front(hoya)).Status);
    }

    [Fact]
    public async Task A_renamed_tag_moves_its_pages_to_the_new_name()
    {
        var me = await SignIn();
        await AddNamedPlant(me, "Treasure", tags: ["Very rare"]);
        var page = await PartOn(me, PublicPageFilterKind.Tag, "Rare");
        var other = await PartOn(me, PublicPageFilterKind.Tag, "Variegated");

        var response = await me.Client.PostAsJsonAsync($"{PartsPath(me)}/rename-tag", new RenamePageTagRequest("rare", "Very rare"), ApiFactory.Json);

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal(1, await response.Content.ReadFromJsonAsync<int>(ApiFactory.Json));
        var parts = await Parts(me);
        Assert.Equal("Very rare", parts.Single(p => p.Id == page.Id).Filter!.Value);
        Assert.Equal("Variegated", parts.Single(p => p.Id == other.Id).Filter!.Value);
        Assert.Contains("Treasure", (await Front(page)).Html);
    }

    [Fact]
    public async Task A_viewer_can_list_the_pages_but_not_change_them()
    {
        var owner = await SignIn();
        var page = await PartOn(owner, PublicPageFilterKind.Swap);
        var viewer = await SignIn();
        await AddMember(owner.CollectionId, viewer.PersonId, MemberRole.Viewer);
        var asViewer = viewer with { CollectionId = owner.CollectionId };

        Assert.Single(await Parts(asViewer));
        Assert.Equal(HttpStatusCode.Forbidden, (await TurnOnPart(asViewer, PublicPageFilterKind.Genus, "Hoya")).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await ChangePart(asViewer, page, Settings())).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await asViewer.Client.PostAsJsonAsync($"{PartsPath(asViewer)}/rename-tag", new RenamePageTagRequest("a", "b"), ApiFactory.Json)).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await asViewer.Client.DeleteAsync($"{PartsPath(asViewer)}/{page.Id}")).StatusCode);
    }

    [Fact]
    public async Task Pages_for_part_of_the_collection_count_toward_the_limit_of_shared_links()
    {
        var me = await SignIn();
        var plant = await AddNamedPlant(me, "Hoya", "Hoya");
        await api.WithDbAsync(async db =>
        {
            for (var i = 0; i < ShareLinkRules.MaxActivePerCollection - 1; i++)
            {
                db.ShareLinks.Add(new ShareLink
                {
                    Token = Guid.NewGuid().ToString("N"), CollectionId = me.CollectionId, SubjectType = SubjectType.Plant, SubjectId = Guid.NewGuid(),
                    CreatedAt = DateTimeOffset.UtcNow.AddHours(-1), UpdatedAt = DateTimeOffset.UtcNow.AddHours(-1),
                });
            }
            await db.SaveChangesAsync();
        });

        await PartOn(me, PublicPageFilterKind.Genus, "Hoya");
        var onePageTooMany = await TurnOnPart(me, PublicPageFilterKind.Swap);
        var oneLinkTooMany = await me.Client.PostAsJsonAsync($"/collections/{me.CollectionId}/shares",
            new CreateShareLinkRequest(SubjectType.Plant, plant, null), ApiFactory.Json);

        Assert.Equal(HttpStatusCode.Conflict, onePageTooMany.StatusCode);
        Assert.Equal(HttpStatusCode.Conflict, oneLinkTooMany.StatusCode);
        // The page of the whole collection isn't a shared link, so it can still be turned on
        Assert.Equal(HttpStatusCode.Created, (await TurnOn(me)).StatusCode);
    }

    [Fact]
    public async Task The_photo_of_a_plant_outside_the_part_is_not_served()
    {
        var me = await SignIn();
        var hoya = await AddNamedPlant(me, "Hoya", "Hoya");
        var monstera = await AddNamedPlant(me, "Monstera", "Monstera");
        var hoyaPhoto = await AddPhoto(me, hoya);
        var monsteraPhoto = await AddPhoto(me, monstera);
        var page = await PartOn(me, PublicPageFilterKind.Genus, "Hoya");

        Assert.Equal(HttpStatusCode.OK, (await Fetch($"/s/{TokenOf(page)}/photos/{hoyaPhoto}/thumb")).Status);
        Assert.Equal(HttpStatusCode.NotFound, (await Fetch($"/s/{TokenOf(page)}/photos/{monsteraPhoto}/thumb")).Status);
    }

    [Fact]
    public async Task The_filter_is_kept_in_its_own_table_leaving_PublicPages_untouched()
    {
        var me = await SignIn();
        await PartOn(me, PublicPageFilterKind.Genus, "Hoya");

        await api.WithDbAsync(async db =>
        {
            Assert.Empty(await db.PublicPages.Where(p => p.CollectionId == me.CollectionId).ToListAsync());
            var row = await db.FilteredPublicPages.SingleAsync(p => p.CollectionId == me.CollectionId);
            Assert.Equal((PublicPageFilterKind.Genus, "Hoya"), (row.FilterKind, row.FilterValue));
        });
    }

    [Fact]
    public async Task Share_links_and_filtered_pages_share_the_daily_creation_limit()
    {
        var me = await SignIn();
        var plant = await AddNamedPlant(me, "Hoya", "Hoya");
        await api.WithDbAsync(async db =>
        {
            for (var i = 0; i < ShareLinkRules.MaxCreatedPerPersonPerDay - 1; i++)
            {
                db.ShareLinks.Add(new ShareLink
                {
                    Token = Guid.NewGuid().ToString("N"), CollectionId = me.CollectionId, SubjectType = SubjectType.Plant, SubjectId = Guid.NewGuid(),
                    CreatedBy = me.PersonId, CreatedAt = DateTimeOffset.UtcNow.AddHours(-1), UpdatedAt = DateTimeOffset.UtcNow.AddHours(-1),
                });
            }
            await db.SaveChangesAsync();
        });

        var hoya = await PartOn(me, PublicPageFilterKind.Genus, "Hoya");

        // Asking for the same existing filter still returns 200 OK even at the daily limit
        var sameAgain = await TurnOnPart(me, PublicPageFilterKind.Genus, "hoya");
        Assert.Equal(HttpStatusCode.OK, sameAgain.StatusCode);
        Assert.Equal(hoya.Id, (await sameAgain.Content.ReadFromJsonAsync<PublicPageInfo>(ApiFactory.Json))!.Id);

        // A new filtered page and a new share link both hit 429
        var tooManyPages = await TurnOnPart(me, PublicPageFilterKind.Swap);
        var tooManyLinks = await me.Client.PostAsJsonAsync($"/collections/{me.CollectionId}/shares",
            new CreateShareLinkRequest(SubjectType.Plant, plant, null), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.TooManyRequests, tooManyPages.StatusCode);
        Assert.Equal(HttpStatusCode.TooManyRequests, tooManyLinks.StatusCode);

        // The whole-collection page has its own daily limit, so it can still be turned on
        Assert.Equal(HttpStatusCode.Created, (await TurnOn(me)).StatusCode);
    }

    [Fact]
    public async Task A_stale_offline_tag_rename_does_not_overwrite_a_newer_tag_page()
    {
        var me = await SignIn();
        var older = await PartOn(me, PublicPageFilterKind.Tag, "Rare");
        var renameAt = older.CreatedAt.AddMinutes(5);

        // Backdate the older page to before renameAt, and add a newer page created after renameAt
        var newer = new FilteredPublicPage
        {
            Token = Guid.NewGuid().ToString("N")[..22],
            CollectionId = me.CollectionId,
            CreatedBy = me.PersonId,
            CreatedAt = renameAt.AddMinutes(5),
            UpdatedAt = renameAt.AddMinutes(5),
            FilterKind = PublicPageFilterKind.Tag,
            FilterValue = "Rare",
            ShowPropagations = false,
            Language = "en",
        };
        await api.WithDbAsync(async db =>
        {
            db.FilteredPublicPages.Add(newer);
            await db.SaveChangesAsync();
        });

        var response = await me.Client.PostAsJsonAsync(
            $"{PartsPath(me)}/rename-tag",
            new RenamePageTagRequest("Rare", "Very rare", renameAt),
            ApiFactory.Json);

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal(1, await response.Content.ReadFromJsonAsync<int>(ApiFactory.Json));
        var parts = await Parts(me);
        Assert.Equal("Very rare", parts.Single(p => p.Id == older.Id).Filter!.Value);
        Assert.Equal("Rare", parts.Single(p => p.Id == newer.Id).Filter!.Value);
    }

    [Fact]
    public async Task Searchable_filtered_pages_appear_in_the_sitemap()
    {
        var me = await SignIn();
        await AddNamedPlant(me, "Carnosa", "Hoya");
        var listed = await PartOn(me, PublicPageFilterKind.Genus, "Hoya");
        var unlisted = await PartOn(me, PublicPageFilterKind.Swap);
        Assert.Equal(HttpStatusCode.OK, (await ChangePart(me, listed, Settings(searchable: true))).StatusCode);

        var (status, xml, _) = await Fetch("/s/sitemap.xml");

        Assert.Equal(HttpStatusCode.OK, status);
        Assert.Contains(listed.Url, xml);
        Assert.DoesNotContain(unlisted.Url, xml);
    }

    [Fact]
    public async Task Several_pages_of_one_collection_each_list_their_own_stories_in_the_sitemap()
    {
        var me = await SignIn();
        var carnosa = await AddNamedPlant(me, "Carnosa", "Hoya");
        var kerrii = await AddNamedPlant(me, "Kerrii", " hoya ");
        var monstera = await AddNamedPlant(me, "Big leaf", "Monstera");
        var cutting = await AddCutting(me);
        var whole = await On(me);
        await Change(me, Settings(stories: true, searchable: true));
        var hoyas = await PartOn(me, PublicPageFilterKind.Genus, "Hoya");
        var monsteras = await PartOn(me, PublicPageFilterKind.Genus, "Monstera");
        foreach (var part in new[] { hoyas, monsteras })
            Assert.Equal(HttpStatusCode.OK, (await ChangePart(me, part, Settings(stories: true, searchable: true))).StatusCode);

        var (_, xml, _) = await Fetch("/s/sitemap.xml");

        string[] Stories(PublicPageInfo page) =>
            [.. new[] { carnosa, kerrii, monstera }.Select(id => $"plants/{id}").Append($"cuttings/{cutting}")
                .Where(path => xml.Contains($"<loc>{page.Url}/{path}</loc>"))];
        Assert.Equal([$"plants/{carnosa}", $"plants/{kerrii}", $"plants/{monstera}", $"cuttings/{cutting}"], Stories(whole));
        Assert.Equal([$"plants/{carnosa}", $"plants/{kerrii}"], Stories(hoyas));
        Assert.Equal([$"plants/{monstera}"], Stories(monsteras));
    }

    [Fact]
    public async Task Data_export_includes_filteredPublicPages_with_the_same_privacy_rule()
    {
        var owner = await SignIn();
        var other = await SignIn();
        await AddMember(owner.CollectionId, other.PersonId, MemberRole.Editor);
        var asOther = other with { CollectionId = owner.CollectionId };

        var whole = await On(owner);
        var live = await PartOn(owner, PublicPageFilterKind.Genus, "Hoya");
        var ownersOff = await PartOn(owner, PublicPageFilterKind.Swap);
        await owner.Client.DeleteAsync($"{PartsPath(owner)}/{ownersOff.Id}");
        var othersOff = await PartOn(asOther, PublicPageFilterKind.Tag, "Rare");
        await asOther.Client.DeleteAsync($"{PartsPath(asOther)}/{othersOff.Id}");

        var response = await owner.Client.PostAsync("/me/export", null);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        using var zip = new ZipArchive(new MemoryStream(await response.Content.ReadAsByteArrayAsync()), ZipArchiveMode.Read);

        // publicPages.json has only the whole-collection page
        var publicEntry = zip.GetEntry($"collections/{owner.CollectionId}/publicPages.json");
        Assert.NotNull(publicEntry);
        using (var stream = publicEntry.Open())
        {
            var pages = JsonSerializer.Deserialize<JsonElement>(stream);
            Assert.Equal([whole.Id], pages.EnumerateArray().Select(e => e.GetProperty("id").GetGuid()).ToArray());
        }

        // filteredPublicPages.json has the live page and owner's turned-off page, not the other person's turned-off page
        var filteredEntry = zip.GetEntry($"collections/{owner.CollectionId}/filteredPublicPages.json");
        Assert.NotNull(filteredEntry);
        using (var stream = filteredEntry.Open())
        {
            var pages = JsonSerializer.Deserialize<JsonElement>(stream);
            var ids = pages.EnumerateArray().Select(e => e.GetProperty("id").GetGuid()).ToArray();
            Assert.Equal([live.Id, ownersOff.Id], ids);
        }

        var readmeEntry = zip.GetEntry("README.txt");
        Assert.NotNull(readmeEntry);
        using var reader = new StreamReader(readmeEntry.Open());
        Assert.Contains("filteredPublicPages.json", await reader.ReadToEndAsync());
    }
}
