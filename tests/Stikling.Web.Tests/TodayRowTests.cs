using Bunit;
using Microsoft.AspNetCore.Components;
using Stikling.Web.Components;

namespace Stikling.Web.Tests;

public class TodayRowTests : BunitContext
{
    [Fact]
    public void A_worded_row_shows_the_worded_buttons_and_a_dots_button()
    {
        var cut = Render<TodayRow>(p => p
            .Add(c => c.Worded, true)
            .Add(c => c.DoneLabel, "Watered")
            .Add(c => c.AnswerLabel, "Still wet")
            .Add(c => c.MoreLabel, "More for Monstera")
            .Add(c => c.OnDone, EventCallback.Factory.Create(this, () => { }))
            .Add(c => c.OnAnswer, EventCallback.Factory.Create<int?>(this, _ => { }))
            .Add(c => c.OnPutOff, EventCallback.Factory.Create<int>(this, _ => { }))
            .Add(c => c.ChildContent, "<span class=\"item-name\">Monstera</span>"));

        Assert.Contains("worded", cut.Find("li.today-row").ClassList);
        var words = cut.FindAll("button.word-btn");
        Assert.Equal(2, words.Count);
        Assert.Equal("Watered", words[0].TextContent.Trim());
        Assert.Equal("Still wet", words[1].TextContent.Trim());
        var dots = cut.Find("button.row-btn");
        Assert.Equal("More for Monstera", dots.GetAttribute("aria-label"));

        // The dots open the put-off choices under the row, labelled "Later"
        dots.Click();
        Assert.Equal("Later", cut.Find(".put-off-label").TextContent.Trim());
    }

    [Fact]
    public void A_plain_row_keeps_the_icon_buttons()
    {
        var cut = Render<TodayRow>(p => p
            .Add(c => c.DoneLabel, "Done")
            .Add(c => c.OnDone, EventCallback.Factory.Create(this, () => { }))
            .Add(c => c.OnPutOff, EventCallback.Factory.Create<int>(this, _ => { }))
            .Add(c => c.ChildContent, "<span class=\"item-name\">Monstera</span>"));

        Assert.DoesNotContain("worded", cut.Find("li.today-row").ClassList);
        Assert.Empty(cut.FindAll("button.word-btn"));
        var icons = cut.FindAll("button.row-btn");
        Assert.Equal(2, icons.Count);

        icons[1].Click();
        Assert.Equal("Put off", cut.Find(".put-off-label").TextContent.Trim());
    }
}
