using System.Text.Json;
using Stikling.Core.Edits;
using Stikling.Core.Models;

namespace Stikling.Core.Tests;

/// <summary>What a button with nothing typed does when the page shows an older version of the record.</summary>
public class RecordChangesTests
{
    private readonly FakePlantRepository plants = new();

    /// <summary>A stored plant, and the copy a page shows of it.</summary>
    private async Task<(Plant Stored, Plant Shown)> OpenAsync()
    {
        var plant = new Plant { Nickname = "Before", UpdatedAt = new(2026, 1, 1, 12, 0, 0, TimeSpan.Zero) };
        await plants.SaveAsync(plant);
        return (plant, Copy(plant));
    }

    private static Plant Copy(Plant plant) => JsonSerializer.Deserialize<Plant>(JsonSerializer.Serialize(plant))!;

    private static bool MakeFavourite(Plant plant)
    {
        if (plant.Favourite)
            return false;
        plant.Favourite = true;
        return true;
    }

    [Fact]
    public async Task The_change_is_made_to_the_newest_version_and_the_page_gets_it()
    {
        var (stored, shown) = await OpenAsync();
        stored.Nickname = "Newer";
        stored.UpdatedAt = stored.UpdatedAt.AddMinutes(1);

        Assert.True(await plants.ChangeAsync(shown, MakeFavourite));

        var saved = (await plants.GetAsync(shown.Id))!;
        Assert.Equal(("Newer", true), (saved.Nickname, saved.Favourite));
        Assert.Equal(("Newer", true), (shown.Nickname, shown.Favourite));
        Assert.Null(shown.WritesOver);
    }

    [Fact]
    public async Task A_deleted_record_is_left_deleted()
    {
        var (stored, shown) = await OpenAsync();
        stored.DeletedAt = stored.UpdatedAt;

        Assert.False(await plants.ChangeAsync(shown, MakeFavourite));

        Assert.True((await plants.GetWithDeletedAsync(shown.Id))!.IsDeleted);
        Assert.False(stored.Favourite);
    }

    [Fact]
    public async Task Nothing_is_written_when_it_was_already_done_elsewhere()
    {
        var (stored, shown) = await OpenAsync();
        stored.Favourite = true;
        var writes = 0;

        Assert.False(await RecordChanges.ChangeAsync(shown, plants.GetWithDeletedAsync, (_, _) => { writes++; return Task.CompletedTask; }, MakeFavourite));

        Assert.Equal(0, writes);
        Assert.True(shown.Favourite);
    }

    [Fact]
    public async Task A_change_that_lands_before_the_write_is_read_and_kept()
    {
        var (stored, shown) = await OpenAsync();
        var writes = 0;

        await RecordChanges.ChangeAsync(shown, plants.GetWithDeletedAsync, (_, record) =>
        {
            if (++writes == 1)
            {
                stored.Nickname = "Newer";
                stored.UpdatedAt = stored.UpdatedAt.AddMinutes(1);
            }
            return plants.SaveAsync(record);
        }, MakeFavourite);

        Assert.Equal(2, writes);
        Assert.Equal(("Newer", true), (shown.Nickname, shown.Favourite));
    }

    [Fact]
    public async Task A_change_that_never_gets_in_says_so()
    {
        var (_, shown) = await OpenAsync();

        await Assert.ThrowsAsync<RecordChangedException>(() =>
            RecordChanges.ChangeAsync(shown, plants.GetWithDeletedAsync, (_, _) => throw new RecordChangedException(), MakeFavourite));

        Assert.False(shown.Favourite);
    }
}
