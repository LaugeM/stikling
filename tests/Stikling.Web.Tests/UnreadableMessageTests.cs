using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.AspNetCore.Components.Rendering;
using Microsoft.AspNetCore.Components.Web;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core;
using Stikling.Web.Components;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>What a tap does when it needs a record this version can't read.</summary>
public class UnreadableMessageTests : BunitContext
{
    private readonly UnreadableRecords unreadable = new();

    public UnreadableMessageTests()
    {
        Services.AddSingleton(unreadable);
        JSInterop.Mode = JSRuntimeMode.Loose;
    }

    [Fact]
    public async Task It_is_said_and_the_page_stays_with_what_was_typed()
    {
        var page = Render<Page>();
        page.Find("input").Change("Monstera");

        await page.Find(".save").ClickAsync(new MouseEventArgs());

        Assert.Equal(new UnreadableRecordException("plants").Message, unreadable.Message);
        Assert.Equal("Monstera", page.Find("input").GetAttribute("value"));
        Assert.False(Renderer.UnhandledException.IsCompleted);
    }

    [Fact]
    public async Task It_is_said_again_the_next_time()
    {
        var page = Render<Page>();
        await page.Find(".save").ClickAsync(new MouseEventArgs());
        unreadable.CloseMessage();

        await page.Find(".save").ClickAsync(new MouseEventArgs());

        Assert.NotNull(unreadable.Message);
        Assert.Equal(2, page.Instance.Tries);
    }

    [Fact]
    public async Task Any_other_error_goes_on_as_before()
    {
        var page = Render<Page>();

        await page.Find(".other").ClickAsync(new MouseEventArgs());

        Assert.IsType<InvalidOperationException>(await Renderer.UnhandledException.WaitAsync(TimeSpan.FromSeconds(5)));
        Assert.Null(unreadable.Message);
    }

    [Fact]
    public async Task A_part_of_the_page_does_not_go_on_as_if_the_page_had_saved()
    {
        var page = Render<Page>();

        await page.Find(".part").ClickAsync(new MouseEventArgs());

        Assert.NotNull(unreadable.Message);
        Assert.False(page.FindComponent<Part>().Instance.WentOn);
    }

    [Fact]
    public async Task The_message_is_shown_and_closed()
    {
        var message = Render<UnreadableMessage>();
        Assert.DoesNotContain("role=\"alert\"", message.Markup);

        await message.InvokeAsync(() => unreadable.Refuse(new UnreadableRecordException("plants")));

        Assert.Equal(unreadable.Message, message.Find("[role=alert]").TextContent);

        await message.Find("button.btn-primary").ClickAsync(new MouseEventArgs());

        Assert.Null(unreadable.Message);
    }

    private sealed class Page : AppComponent
    {
        private string typed = "";

        public int Tries { get; private set; }

        protected override void BuildRenderTree(RenderTreeBuilder builder)
        {
            builder.OpenElement(0, "input");
            builder.AddAttribute(1, "value", typed);
            builder.AddAttribute(2, "onchange", EventCallback.Factory.Create<ChangeEventArgs>(this, e => typed = (string)e.Value!));
            builder.CloseElement();
            builder.OpenElement(3, "button");
            builder.AddAttribute(4, "class", "save");
            builder.AddAttribute(5, "onclick", EventCallback.Factory.Create(this, Save));
            builder.CloseElement();
            builder.OpenElement(6, "button");
            builder.AddAttribute(7, "class", "other");
            builder.AddAttribute(8, "onclick", EventCallback.Factory.Create(this, Break));
            builder.CloseElement();
            builder.OpenComponent<Part>(9);
            builder.AddAttribute(10, nameof(Part.OnSave), EventCallback.Factory.Create(this, Save));
            builder.CloseComponent();
        }

        private async Task Save()
        {
            Tries++;
            await Task.Yield();
            throw new UnreadableRecordException("plants");
        }

        private static async Task Break()
        {
            await Task.Yield();
            throw new InvalidOperationException("Something else");
        }
    }

    private sealed class Part : AppComponent
    {
        [Parameter]
        public EventCallback OnSave { get; set; }

        public bool WentOn { get; private set; }

        protected override void BuildRenderTree(RenderTreeBuilder builder)
        {
            builder.OpenElement(0, "button");
            builder.AddAttribute(1, "class", "part");
            builder.AddAttribute(2, "onclick", EventCallback.Factory.Create(this, SaveAsync));
            builder.CloseElement();
        }

        private async Task SaveAsync()
        {
            await OnSave.InvokeAsync();
            WentOn = true;
        }
    }
}
