using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.Settings;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>What happens to the copies of the theme, the look and the language when the person's settings say nothing about them.</summary>
public class SavedLookTests : BunitContext
{
    public SavedLookTests()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;
        JSInterop.Setup<string>("stiklingTheme.getMode").SetResult("dark");
        JSInterop.Setup<string?>("stiklingLanguage.get").SetResult("da");
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task Another_persons_look_goes_back_to_how_the_app_is_from_new(bool hasSettings)
    {
        await ApplyAsync(hasSettings ? new UserSettings() : null, orDefault: true);

        Assert.Equal("system", Assert.Single(JSInterop.Invocations["stiklingTheme.setMode"]).Arguments[0]);
        var look = Assert.Single(JSInterop.Invocations["stiklingTheme.setLook"]).Arguments[0]!;
        Assert.Equal("{ text = normal, contrast = False, motion = False, large = False }", look.ToString());
        Assert.Null(Assert.Single(JSInterop.Invocations["stiklingLanguage.set"]).Arguments[0]);
    }

    [Fact]
    public async Task The_persons_own_look_stays_when_nothing_is_saved()
    {
        await ApplyAsync(null, orDefault: false);

        Assert.DoesNotContain(JSInterop.Invocations, i => i.Identifier.Contains(".set"));
    }

    [Fact]
    public async Task A_language_chosen_on_this_device_stays_when_the_settings_have_none()
    {
        await ApplyAsync(new UserSettings { Theme = ThemeMode.Light }, orDefault: false);

        Assert.Equal("light", Assert.Single(JSInterop.Invocations["stiklingTheme.setMode"]).Arguments[0]);
        Assert.Empty(JSInterop.Invocations["stiklingLanguage.set"]);
    }

    [Fact]
    public async Task Saved_choices_win_over_going_back()
    {
        await ApplyAsync(new UserSettings { Theme = ThemeMode.Light, Language = "en", TextSize = TextSize.Largest }, orDefault: true);

        Assert.Equal("light", Assert.Single(JSInterop.Invocations["stiklingTheme.setMode"]).Arguments[0]);
        Assert.Contains("text = largest", Assert.Single(JSInterop.Invocations["stiklingTheme.setLook"]).Arguments[0]!.ToString());
        Assert.Equal("en", Assert.Single(JSInterop.Invocations["stiklingLanguage.set"]).Arguments[0]);
    }

    private async Task ApplyAsync(UserSettings? saved, bool orDefault)
    {
        var settings = new SettingsService(new SavedSettings(saved));
        await new ThemeService(JSInterop.JSRuntime, settings).ApplySavedAsync(orDefault);
        await new LookService(JSInterop.JSRuntime, settings).ApplySavedAsync(orDefault);
        await new LanguageService(JSInterop.JSRuntime, settings, Services.GetRequiredService<NavigationManager>(),
            new SettingsPageTests.TestHostEnvironment()).ApplySavedAsync(orDefault);
    }

    private sealed class SavedSettings(UserSettings? saved) : ISettingsRepository
    {
        public Task<UserSettings?> GetAsync(Guid id) => Task.FromResult(saved);

        public Task SaveAsync(UserSettings settings) => throw new NotSupportedException();
    }
}
