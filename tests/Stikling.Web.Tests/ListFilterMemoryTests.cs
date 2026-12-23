using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>When a list gets its last filters back, and when it starts over from its address.</summary>
public class ListFilterMemoryTests : BunitContext
{
    private readonly NavigationManager navigation;
    private readonly ListFilterMemory memory;

    public ListFilterMemoryTests()
    {
        navigation = Services.GetRequiredService<NavigationManager>();
        memory = new ListFilterMemory(navigation);
    }

    private string At => navigation.ToBaseRelativePath(navigation.Uri);

    [Fact]
    public void Coming_back_to_the_list_brings_its_filters_back()
    {
        navigation.NavigateTo("plants");
        Assert.Null(memory.Recall<string>("plants"));

        memory.Keep("plants", "hoya");
        navigation.NavigateTo("plants/1");
        navigation.NavigateTo("plants");

        Assert.Equal("hoya", memory.Recall<string>("plants"));
        Assert.Null(memory.Recall<string>("propagations"));
    }

    [Fact]
    public void A_link_to_a_filter_starts_over_from_the_address()
    {
        navigation.NavigateTo("plants");
        memory.Keep("plants", "hoya");
        navigation.NavigateTo("plants?tag=rare");

        Assert.Null(memory.Recall<string>("plants"));
    }

    [Theory]
    [InlineData("plants?tag=rare", "plants")]
    [InlineData("plants?tag=rare&open=5", "plants?open=5")]
    [InlineData("plants?open=5", "plants?open=5")]
    public void Keeping_takes_the_filter_out_of_the_address_and_leaves_the_open_plant(string from, string to)
    {
        navigation.NavigateTo(from);
        memory.Keep("plants", "rare");

        Assert.Equal(to, At);
        Assert.Equal("rare", memory.Recall<string>("plants"));
    }

    [Fact]
    public void A_list_that_finishes_loading_after_it_was_left_keeps_nothing()
    {
        navigation.NavigateTo("plants");
        memory.Keep("plants", "hoya");
        navigation.NavigateTo("plants/1?from=today");
        memory.Keep("plants", "late");

        Assert.Equal("plants/1?from=today", At);
        navigation.NavigateTo("plants");
        Assert.Equal("hoya", memory.Recall<string>("plants"));
    }

    [Fact]
    public void Forgetting_starts_the_lists_whole_again()
    {
        navigation.NavigateTo("plants");
        memory.Keep("plants", "hoya");
        memory.Forget();

        Assert.Null(memory.Recall<string>("plants"));
        Assert.False(memory.Has("plants"));
    }
}
