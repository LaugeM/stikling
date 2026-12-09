using Stikling.Core.Models;
using Stikling.Core.Readings;

namespace Stikling.Core.Tests;

public class LightGuessTests
{
    [Fact]
    public void The_lux_ranges_follow_the_foot_candle_cutoffs()
    {
        Assert.Equal((0, 2153), LightGuess.LuxRange(LightLevel.Low));
        Assert.Equal((2153, 5382), LightGuess.LuxRange(LightLevel.Medium));
        Assert.Equal((5382, 10764), LightGuess.LuxRange(LightLevel.BrightIndirect));
        Assert.Equal((10764, null), LightGuess.LuxRange(LightLevel.DirectSun));
    }

    [Fact]
    public void Each_range_starts_where_a_reading_is_guessed_as_its_level()
    {
        foreach (var level in Enum.GetValues<LightLevel>())
        {
            var low = LightGuess.LuxRange(level).Low;
            Assert.Equal(level, LightGuess.For(low));
        }
    }

    [Fact]
    public void Each_range_ends_where_a_reading_is_guessed_as_the_next_level()
    {
        Assert.Equal(LightLevel.Medium, LightGuess.For(LightGuess.LuxRange(LightLevel.Low).High!.Value));
        Assert.Equal(LightLevel.BrightIndirect, LightGuess.For(LightGuess.LuxRange(LightLevel.Medium).High!.Value));
        Assert.Equal(LightLevel.DirectSun, LightGuess.For(LightGuess.LuxRange(LightLevel.BrightIndirect).High!.Value));
        Assert.Null(LightGuess.LuxRange(LightLevel.DirectSun).High);
    }
}
