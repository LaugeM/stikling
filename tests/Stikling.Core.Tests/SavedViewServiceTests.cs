using Stikling.Core.Models;
using Stikling.Core.Plants;

namespace Stikling.Core.Tests;

public class SavedViewServiceTests
{
    private readonly FakeSavedViewRepository repository = new();
    private readonly SavedViewService service;

    public SavedViewServiceTests() => service = new SavedViewService(repository);

    private static PlantListFilters Filters(string search) => new() { Search = search };

    [Fact]
    public async Task Saving_adds_a_view()
    {
        var saved = await service.SaveAsync("Frost tender", Filters("frost"), "Room", "Grid", "Name,Watered", "Watered desc");

        var view = Assert.Single(await service.GetAllAsync());
        Assert.Equal(saved.Id, view.Id);
        Assert.Equal("Frost tender", view.Name);
        Assert.Equal(PlantListFilters.Write(Filters("frost")), view.Filters);
        Assert.Equal("Room", view.Sort);
        Assert.Equal("Grid", view.Layout);
        Assert.Equal("Name,Watered", view.Columns);
        Assert.Equal("Watered desc", view.TableSort);
    }

    [Fact]
    public async Task Saving_under_the_same_name_with_other_case_and_spaces_replaces_it()
    {
        var first = await service.SaveAsync("Frost tender", Filters("a"), null, null, null, null);

        var second = await service.SaveAsync("  frost TENDER ", Filters("b"), "Name", "Table", "Name", null);

        var view = Assert.Single(await service.GetAllAsync());
        Assert.Equal(first.Id, view.Id);
        Assert.Equal(second.Id, view.Id);
        Assert.Equal("frost TENDER", view.Name);
        Assert.Equal(PlantListFilters.Write(Filters("b")), view.Filters);
        Assert.Equal("Name", view.Sort);
        Assert.Equal("Table", view.Layout);
        Assert.Equal("Name", view.Columns);
        Assert.Null(view.TableSort);
    }

    [Fact]
    public async Task Deleted_views_are_left_out_and_their_name_makes_a_new_one()
    {
        var first = await service.SaveAsync("Old", Filters("a"), null, null, null, null);
        await service.DeleteAsync(first.Id);

        Assert.Empty(await service.GetAllAsync());
        Assert.Null(await service.FindByNameAsync("old"));

        var second = await service.SaveAsync("OLD", Filters("b"), null, null, null, null);

        var view = Assert.Single(await service.GetAllAsync());
        Assert.NotEqual(first.Id, view.Id);
        Assert.Equal(second.Id, view.Id);
        Assert.Equal(2, repository.Views.Count); // the deleted one stays in the store
    }

    [Fact]
    public async Task The_list_is_in_name_order()
    {
        await service.SaveAsync("banana", Filters("1"), null, null, null, null);
        await service.SaveAsync("Apple", Filters("2"), null, null, null, null);
        await service.SaveAsync("cherry", Filters("3"), null, null, null, null);

        Assert.Equal(["Apple", "banana", "cherry"], (await service.GetAllAsync()).Select(v => v.Name));
    }

    [Fact]
    public async Task FindByName_finds_the_view_whatever_the_case_and_spaces()
    {
        await service.SaveAsync("Frost tender", Filters("a"), null, null, null, null);

        Assert.Equal("Frost tender", (await service.FindByNameAsync("  FROST TENDER "))?.Name);
        Assert.Null(await service.FindByNameAsync("other"));
    }

    [Fact]
    public async Task An_empty_name_is_passed_on_and_throws_from_the_repository()
    {
        await Assert.ThrowsAsync<InvalidOperationException>(() => service.SaveAsync("", Filters("a"), null, null, null, null));
        await Assert.ThrowsAsync<InvalidOperationException>(() => service.SaveAsync("   ", Filters("a"), null, null, null, null));
        Assert.Empty(await service.GetAllAsync());
    }
}
