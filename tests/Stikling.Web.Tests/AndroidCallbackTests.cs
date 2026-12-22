using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Web.Pages;

namespace Stikling.Web.Tests;

public class AndroidCallbackTests : BunitContext
{
    private const string Script = "./js/androidcallback.js";

    [Fact]
    public void Shows_the_app_notice_without_the_sign_in_values()
    {
        Services.GetRequiredService<NavigationManager>()
            .NavigateTo("/auth/android-callback?code=private-code&state=private-state&iss=private-issuer");
        JSInterop.SetupModule(Script).Setup<string?>("takeAppLink").SetResult(null);

        var page = Render<AndroidCallback>();

        Assert.Equal("Sign in to Stikling for Android", page.Find("h1").TextContent);
        Assert.Contains("have the app installed", page.Find("p").TextContent);
        Assert.Equal("", page.Find("a").GetAttribute("href"));
        Assert.DoesNotContain("private-", page.Markup);
    }

    [Fact]
    public void Offers_to_open_the_app_when_there_is_a_sign_in_to_finish()
    {
        JSInterop.SetupModule(Script).Setup<string?>("takeAppLink").SetResult("intent://the-app");

        var page = Render<AndroidCallback>();

        var open = page.Find("a.btn-primary");
        Assert.Equal("Open Stikling", open.TextContent);
        Assert.Equal("intent://the-app", open.GetAttribute("href"));
        Assert.Contains("finish your sign-in", page.Find("p").TextContent);
        Assert.DoesNotContain("have the app installed", page.Markup);
        Assert.Equal("", page.Find("a.btn-link").GetAttribute("href"));
    }

    [Fact]
    public void Says_nothing_about_the_app_until_it_has_looked()
    {
        var look = JSInterop.SetupModule(Script).Setup<string?>("takeAppLink");

        var page = Render<AndroidCallback>();
        Assert.DoesNotContain("have the app installed", page.Markup);

        look.SetResult(null);
        page.WaitForAssertion(() => Assert.Contains("have the app installed", page.Markup));
    }
}
