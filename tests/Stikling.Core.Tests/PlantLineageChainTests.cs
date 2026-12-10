using Stikling.Core.Models;
using Stikling.Core.Plants;

namespace Stikling.Core.Tests;

/// <summary>A chain four deep, root -> a -> a1 -> a1a, plus an unrelated plant, to exercise the tree walks on more than one level.</summary>
public class PlantLineageChainTests
{
    private readonly Plant root = new() { Nickname = "Root" };
    private readonly Plant a = new() { Nickname = "A" };
    private readonly Plant a1 = new() { Nickname = "A1" };
    private readonly Plant a1a = new() { Nickname = "A1a" };
    private readonly Plant stranger = new() { Nickname = "Stranger" };
    private readonly List<Plant> all;

    public PlantLineageChainTests()
    {
        a.ParentPlantId = root.Id;
        a1.ParentPlantId = a.Id;
        a1a.ParentPlantId = a1.Id;
        all = [root, a, a1, a1a, stranger];
    }

    [Fact]
    public void Ancestors_of_a_deep_chain_are_nearest_first_all_the_way_up()
    {
        Assert.Equal([a1, a, root], PlantLineage.Ancestors(a1a, all));
        Assert.Equal([root], PlantLineage.Ancestors(a, all));
        Assert.Empty(PlantLineage.Ancestors(root, all));
    }

    [Fact]
    public void Offspring_are_still_direct_children_only_on_a_deep_chain()
    {
        Assert.Equal([a], PlantLineage.Offspring(root, all));
        Assert.Equal([a1], PlantLineage.Offspring(a, all));
        Assert.Equal([a1a], PlantLineage.Offspring(a1, all));
        Assert.Empty(PlantLineage.Offspring(a1a, all));
    }

    [Fact]
    public void The_generation_counts_the_whole_chain()
    {
        var generation = PlantLineage.GenerationOf(a1a, all);

        Assert.Equal(3, generation!.Number);
        Assert.Equal(root, generation.Oldest);
        Assert.Null(PlantLineage.GenerationOf(root, all));
    }

    [Fact]
    public void Possible_parents_of_a_mid_chain_plant_exclude_the_whole_branch_below_it()
    {
        Assert.Equal([root, stranger], PlantLineage.PossibleParents(a, all));
    }

    [Fact]
    public void Possible_parents_of_a_leaf_include_everything_but_itself()
    {
        Assert.Equal([a, a1, root, stranger], PlantLineage.PossibleParents(a1a, all));
    }

    [Fact]
    public void Given_counts_the_whole_branch_below_the_offspring()
    {
        Assert.Equal(2, PlantLineage.Given(root, all, []).FromThoseInTurn);
        Assert.Equal(1, PlantLineage.Given(a, all, []).FromThoseInTurn);
        Assert.Equal(0, PlantLineage.Given(a1a, all, []).FromThoseInTurn);
        Assert.True(PlantLineage.Given(a1a, all, []).IsEmpty);
    }
}
