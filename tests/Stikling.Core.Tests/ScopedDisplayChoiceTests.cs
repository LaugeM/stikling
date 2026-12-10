using Stikling.Core.Models;
using Stikling.Core.Text;

namespace Stikling.Core.Tests;

/// <summary>
/// The AsyncLocal scopes for the display choices, in the same collection as the plain setter tests so they don't run beside them.
/// </summary>
[Collection("Display choices")]
public sealed class ScopedDisplayChoiceTests : IDisposable
{
    public ScopedDisplayChoiceTests() => Reset();

    public void Dispose() => Reset();

    private static void Reset()
    {
        Lengths.Unit = LengthUnit.Centimetres;
        Climate.TemperatureUnit = TemperatureUnit.Celsius;
        TextCulture.Style = DateStyle.DayFirst;
        TextCulture.Clock = ClockStyle.TwentyFourHour;
    }

    [Fact]
    public async Task A_scope_changes_the_value_in_its_own_async_flow_and_the_flows_started_from_it()
    {
        Assert.Equal(LengthUnit.Centimetres, Lengths.Unit);

        using (Lengths.Scope(LengthUnit.Inches))
        {
            Assert.Equal(LengthUnit.Inches, Lengths.Unit);
            Assert.True(Lengths.IsInches);
            Assert.Equal(LengthUnit.Inches, await Task.Run(() => Lengths.Unit));
        }

        Assert.Equal(LengthUnit.Centimetres, Lengths.Unit);
        Assert.False(Lengths.IsInches);
    }

    [Fact]
    public async Task Parallel_flows_with_their_own_scopes_do_not_clobber_each_other_or_the_default()
    {
        var inside = new TaskCompletionSource();
        var inches = Task.Run(async () =>
        {
            using var _ = Lengths.Scope(LengthUnit.Inches);
            inside.TrySetResult();
            await Task.Delay(100);
            return Lengths.Unit;
        });
        await inside.Task;

        var other = await Task.Run(async () =>
        {
            using var _ = Climate.Scope(TemperatureUnit.Fahrenheit);
            using var __ = TextCulture.ScopeStyle(DateStyle.MonthFirst);
            using var ___ = TextCulture.ScopeClock(ClockStyle.TwelveHour);
            await Task.Delay(20);
            return (Lengths.Unit, Climate.TemperatureUnit, TextCulture.Style, TextCulture.Clock);
        });

        Assert.Equal((LengthUnit.Centimetres, TemperatureUnit.Fahrenheit, DateStyle.MonthFirst, ClockStyle.TwelveHour), other);
        Assert.Equal(LengthUnit.Inches, await inches);
        Assert.Equal(LengthUnit.Centimetres, Lengths.Unit);
        Assert.Equal(TemperatureUnit.Celsius, Climate.TemperatureUnit);
        Assert.Equal(DateStyle.DayFirst, TextCulture.Style);
        Assert.Equal(ClockStyle.TwentyFourHour, TextCulture.Clock);
    }

    [Fact]
    public void The_setter_changes_the_default_for_everyone_while_a_scope_overrides_only_its_own_flow()
    {
        using (TextCulture.ScopeClock(ClockStyle.TwelveHour))
        {
            Assert.Equal(ClockStyle.TwelveHour, TextCulture.Clock);
            TextCulture.Clock = ClockStyle.TwentyFourHour;
            Assert.Equal(ClockStyle.TwelveHour, TextCulture.Clock);
        }

        Assert.Equal(ClockStyle.TwentyFourHour, TextCulture.Clock);
    }
}
