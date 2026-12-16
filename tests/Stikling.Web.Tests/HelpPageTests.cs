using System.Globalization;
using System.Resources;

using Bunit;

using Microsoft.AspNetCore.Components;

using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;

using Stikling.Core.Help;
using Stikling.Core.People;
using Stikling.Core.Search;
using Stikling.Core.Text;
using Stikling.Web.Components.Help;
using Stikling.Web.Services;

using HelpPage = Stikling.Web.Pages.Help;

namespace Stikling.Web.Tests;

/// <summary>The Help page: the hub at /help, one topic at /help/{topic}, a search from ?q=, the addresses from
/// before the topics had pages, and the plain HTML copy the deploy renders with Complete set. The account is
/// complete but nobody signed in, so every answer shows.</summary>
public class HelpPageTests : BunitContext, IAsyncLifetime
{
    private static readonly MemberAccess Viewer = new(Guid.NewGuid(), CollectionRole.Viewer, ManagesPeople: false, IsOwner: false);

    // The resource files of the app, read the way the page reads them, since the generated classes are internal
    private static readonly ResourceManager HelpStrings = new("Stikling.Web.Resources.Help", typeof(HelpPage).Assembly);
    private static readonly ResourceManager SharedStrings = new("Stikling.Web.Resources.Shared", typeof(HelpPage).Assembly);

    public HelpPageTests()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;

        // bUnit raises LocationChanged in the middle of a move, and with no router here to update the topic
        // parameter, that sends the page's own redirect of an old address into a loop. A browser raises it
        // after the move, so the address is moved without the event
        Services.RemoveAll<NavigationManager>();
        Services.AddSingleton<NavigationManager>(new QuietNavigationManager());

        // A complete account setup, so Account.IsAvailable is true, but nothing on the device says anyone signed in
        var settings = new AccountSettings("pk_test_example", "https://clerk.example.com", new Uri("https://api.example.com"));
        Services.AddSingleton(settings);
        Services.AddSingleton(new DeviceFiles(JSInterop.JSRuntime));
        Services.AddSingleton(new PageScripts(JSInterop.JSRuntime));
        Services.AddSingleton(sp => new AccountService(JSInterop.JSRuntime,
            sp.GetRequiredService<NavigationManager>(), sp.GetRequiredService<DeviceFiles>(), settings));
    }

    public Task InitializeAsync() => Task.CompletedTask;

    Task IAsyncLifetime.DisposeAsync() => DisposeAsync().AsTask();

    // Moves the address without raising LocationChanged, since nothing in these tests needs the event
    private sealed class QuietNavigationManager : NavigationManager
    {
        public QuietNavigationManager() => Initialize("http://localhost/", "http://localhost/");

        protected override void NavigateToCore(string uri, NavigationOptions options) =>
            Uri = ToAbsoluteUri(uri).ToString();
    }

    private static string HelpText(string key) => HelpStrings.GetString(key, CultureInfo.CurrentUICulture) ?? key;

    private static string SharedText(string key) => SharedStrings.GetString(key, CultureInfo.CurrentUICulture) ?? key;

    private NavigationManager Nav => Services.GetRequiredService<NavigationManager>();

    // There is no router here, so the address is set first and the topic is passed to match it
    private IRenderedComponent<HelpPage> RenderHelp(string address, string? topic = null, MemberAccess? access = null)
    {
        Nav.NavigateTo(address);
        return Render<HelpPage>(parameters =>
        {
            if (topic is not null)
                parameters.Add(page => page.Topic, topic);
            if (access is not null)
                parameters.AddCascadingValue(access);
        });
    }

    [Fact]
    public void The_hub_lists_the_answers_to_read_first_and_every_topic()
    {
        var page = RenderHelp("help");

        Assert.Equal(6, page.FindAll(".help-start details.help-item").Count);
        Assert.Equal(13, page.FindAll(".help-topics a.settings-row").Count);
        Assert.Equal(4, page.FindAll("section.help-band").Count);
        Assert.Empty(page.FindAll(".help-pane"));
        Assert.NotNull(page.Find(".help-search input[type=search]"));
    }

    [Fact]
    public void A_topic_shows_its_groups_with_a_back_link_and_the_nav_link_marked()
    {
        var topic = HelpTexts.Topic("rooms", true)!;
        var page = RenderHelp("help/rooms", "rooms");

        Assert.Equal(topic.Title, page.Find("h1").TextContent);
        Assert.Equal(topic.Groups.Select(group => group.Title),
            page.FindAll("section.help-group h2.section-label").Select(heading => heading.TextContent));

        var back = page.Find("a.back-link");
        Assert.Equal(HelpText("AllTopics"), back.TextContent.Trim());
        Assert.Equal("help", back.GetAttribute("href"));

        var current = page.Find(".help-nav a[aria-current='page']");
        Assert.Equal("help/rooms", current.GetAttribute("href"));
        Assert.Equal(topic.Title, current.TextContent);

        Assert.NotNull(page.Find("#rooms-spots-work details.help-item"));
    }

    [Fact]
    public void Clicking_a_question_opens_it_and_puts_it_in_the_pane()
    {
        var entry = HelpTexts.Entry("rooms-spots-work", true)!;
        var page = RenderHelp("help/rooms", "rooms");

        // Phone disclosures carry no aria-current; the wide picker carries selection semantics separately
        Assert.Null(page.Find("#rooms-spots-work summary").GetAttribute("aria-current"));
        Assert.Equal("true", page.Find("#rooms-spots-work button.help-pick").GetAttribute("aria-current"));

        page.Find("#rooms-spots-work summary").Click();

        var details = page.Find("#rooms-spots-work details.help-item");
        Assert.NotNull(details.GetAttribute("open"));

        var open = details.QuerySelector("a.help-open[href='rooms']");
        Assert.NotNull(open);
        Assert.Equal(HelpText("OpenRooms"), open.TextContent.Trim());

        Assert.Equal(entry.Question, page.Find(".help-pane h2").TextContent);

        // Clicking the wide picker again keeps the answer selected in the pane
        page.Find("#rooms-spots-work button.help-pick").Click();
        Assert.Equal(entry.Question, page.Find(".help-pane h2").TextContent);

        // Closing the disclosure on phone/medium clears the fragment
        page.Find("#rooms-spots-work summary").Click();
        Assert.Null(page.Find("#rooms-spots-work details.help-item").GetAttribute("open"));
    }

    [Fact]
    public void A_page_the_reader_cannot_use_is_not_offered_in_an_answer()
    {
        var viewerPage = RenderHelp("help/supplies", "supplies", Viewer);
        viewerPage.Find("#nursery-pots-outer-pots summary").Click();

        // Pots needs an editor, and a viewer is not one
        Assert.Empty(viewerPage.FindAll("#nursery-pots-outer-pots a.help-open[href='pots']"));

        var fullPage = RenderHelp("help/supplies", "supplies");
        fullPage.Find("#nursery-pots-outer-pots summary").Click();

        Assert.NotNull(fullPage.Find("#nursery-pots-outer-pots a.help-open[href='pots']"));
    }

    [Fact]
    public void A_search_in_the_address_shows_the_topic_cards_and_the_best_answers()
    {
        var page = RenderHelp("help?q=room");
        var results = HelpSearch.Search("room", HelpTexts.SearchTopics(true));

        Assert.NotNull(page.Find(".help-topic-hits a.settings-row[href='help/rooms']"));
        Assert.Equal(Math.Min(HelpSearchResults.FirstShown, results.Strong.Count),
            page.FindAll(".help-results details.help-item").Count);
        Assert.NotEmpty(page.FindAll(".help-results mark"));

        if (results.Weak.Count > 0)
        {
            var summary = page.Find("details.help-weak > summary");
            Assert.Equal(Plural.Of(results.Weak.Count, HelpText("AlsoMentioned_One"), HelpText("AlsoMentioned_Other")),
                summary.TextContent.Trim());
        }
        else
        {
            Assert.Empty(page.FindAll("details.help-weak"));
        }
    }

    [Fact]
    public void Show_more_answers_shows_the_rest_of_a_long_search()
    {
        var topics = HelpTexts.SearchTopics(true);
        var query = new[] { "plant", "water", "photo", "the" }
            .FirstOrDefault(word => HelpSearch.Search(word, topics).Strong.Count > HelpSearchResults.FirstShown);
        Assert.NotNull(query);

        var results = HelpSearch.Search(query, topics);
        var page = RenderHelp($"help?q={query}");

        Assert.Equal(HelpSearchResults.FirstShown, page.FindAll(".help-results details.help-item").Count);
        var more = page.Find("button.help-more");
        Assert.Equal(HelpText("ShowMore"), more.TextContent.Trim());

        more.Click();

        Assert.Equal(results.Strong.Count, page.FindAll(".help-results details.help-item").Count);
    }

    [Fact]
    public void A_search_that_finds_nothing_offers_a_way_on()
    {
        var page = RenderHelp("help?q=zzqqxx");

        Assert.NotNull(page.Find(".help-empty"));
        Assert.Contains(page.FindAll(".help-empty button"), button => button.TextContent.Trim() == HelpText("SearchClear"));

        var browse = page.Find(".help-empty a[href='help']");
        Assert.Equal(HelpText("BrowseTopics"), browse.TextContent.Trim());
    }

    [Fact]
    public void Typing_in_the_box_searches_at_once_and_writes_the_address_after_a_pause()
    {
        var page = RenderHelp("help");
        var results = HelpSearch.Search("room", HelpTexts.SearchTopics(true));

        page.Find("input[type=search]").Input("room");

        Assert.Single(page.FindAll(".help-results"));

        page.WaitForAssertion(() =>
        {
            Assert.Contains("q=room", Nav.Uri);
            Assert.Equal(Plural.Of(results.Count, SharedText("SearchAnswer_One"), SharedText("SearchAnswer_Other")),
                page.Find(".help-count").TextContent.Trim());
        }, TimeSpan.FromSeconds(5));
    }

    [Theory]
    [InlineData("help#flowering")]
    [InlineData("help#name-check")]
    [InlineData("help#rooms")]
    [InlineData("help?from=wishlist#wishlist")]
    public void An_old_address_moves_to_the_topic_that_holds_what_it_names(string address)
    {
        var page = RenderHelp(address);

        var target = HelpBook.Resolve(address[(address.IndexOf('#') + 1)..])!;
        var from = address.Contains("from=wishlist") ? "?from=wishlist" : "";
        var expected = $"help/{target.Topic.Id}{from}{(target.Entry is null ? "" : "#" + target.Entry.Id)}";
        Assert.EndsWith(expected, Nav.Uri);

        if (target.Entry is { } entry)
            Assert.NotNull(page.Find($"#{entry.Id} details.help-item").GetAttribute("open"));
    }

    [Fact]
    public void Searching_resets_the_reading_pane_to_the_best_visible_match()
    {
        var page = RenderHelp("help/rooms", "rooms");
        page.Find("#home-map button.help-pick").Click();
        Assert.Equal(HelpTexts.Entry("home-map", true)!.Question, page.Find(".help-pane h2").TextContent);

        page.Find("input[type=search]").Input("backup");
        var top = HelpSearch.Search("backup", HelpTexts.SearchTopics(true)).Strong[0];
        Assert.Equal(top.Question, page.Find(".help-pane h2").TextContent);
    }

    [Fact]
    public void An_unknown_topic_shows_the_hub()
    {
        var page = RenderHelp("help/nonsense", "nonsense");

        Assert.Equal(6, page.FindAll(".help-start details.help-item").Count);
    }

    [Fact]
    public void The_complete_render_shows_every_answer_once_and_touches_no_javascript()
    {
        JSInterop.Mode = JSRuntimeMode.Strict;

        var page = Render<HelpPage>(parameters => parameters.Add(page => page.Complete, true));

        Assert.Equal(HelpBook.AllEntries.Count, page.FindAll("details.help-item").Count);
        Assert.Equal(13, page.FindAll("section.help-section").Count);
        Assert.Equal(45, page.FindAll("h3").Count);
        Assert.Empty(page.FindAll("input"));
        Assert.Empty(page.FindAll(".help-opens"));
        Assert.Empty(page.FindAll(".help-write"));
        Assert.Empty(page.FindAll(".help-pane"));

        var ids = page.FindAll("[id]").Select(element => element.GetAttribute("id")).ToList();
        Assert.Equal(ids.Count, ids.Distinct().Count());

        Assert.Empty(JSInterop.Invocations);
    }
}
