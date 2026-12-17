using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Web.Pages;

namespace Stikling.Web.Tests;

public class AndroidCallbackTests : BunitContext
{
    [Fact]
    public void Shows_the_app_notice_without_the_sign_in_values()
    {
        Services.GetRequiredService<NavigationManager>()
            .NavigateTo("/auth/android-callback?code=private-code&state=private-state&iss=private-issuer");

        var page = Render<AndroidCallback>();

        Assert.Equal("Sign in to Stikling for Android", page.Find("h1").TextContent);
        Assert.Contains("have the app installed", page.Find("p").TextContent);
        Assert.Equal("", page.Find("a").GetAttribute("href"));
        Assert.DoesNotContain("private-", page.Markup);
    }
}
