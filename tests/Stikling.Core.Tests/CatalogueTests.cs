using Stikling.Core.Examples;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

public class CatalogueTests
{
    private static readonly IReadOnlySet<Guid> NoReferences = new HashSet<Guid>();

    private static CatalogueView Build(
        IEnumerable<Plant> plants, Places? places = null, CatalogueChoices? choices = null,
        IEnumerable<Photo>? photos = null, IReadOnlySet<Guid>? references = null)
    {
        var byId = (photos ?? []).ToDictionary(p => p.Id);
        return CatalogueBuilder.Build(
            plants, places ?? Places.None, id => byId.GetValueOrDefault(id), references ?? NoReferences, choices ?? new CatalogueChoices());
    }

    private static Plant Plant(string name, Action<Plant>? set = null)
    {
        var plant = new Plant { Nickname = name };
        set?.Invoke(plant);
        return plant;
    }

    private static string[] Names(CatalogueGroup group) => [.. group.Rows.Select(r => r.Name)];

    [Fact]
    public void Only_plants_that_are_here_are_listed()
    {
        var plants = new[]
        {
            Plant("Here"),
            Plant("Deleted", p => p.DeletedAt = DateTimeOffset.UtcNow),
            Plant("Died", p => p.Status = PlantStatus.Died),
            Plant("Given", p => p.Status = PlantStatus.GivenAway),
            Plant("Potted with", p => p.PottedWithPlantId = Guid.NewGuid()),
            Plant("Elsewhere", p => p.LivesElsewhere = true),
            Plant("Example", p => p.Id = ExampleFamily.MotherId)
        };

        var view = Build(plants);

        Assert.Equal(1, view.Count);
        Assert.Equal(["Here"], Names(Assert.Single(view.Groups)));
    }

    [Fact]
    public void A_room_includes_its_spots_and_nothing_else()
    {
        var living = new Place { Name = "Living room" };
        var sill = new Place { Name = "Windowsill", RoomId = living.Id };
        var kitchen = new Place { Name = "Kitchen" };
        var places = new Places([living, sill, kitchen]);
        var plants = new[]
        {
            Plant("In room", p => p.PlaceId = living.Id),
            Plant("On sill", p => p.PlaceId = sill.Id),
            Plant("Cooking", p => p.PlaceId = kitchen.Id),
            Plant("Nowhere")
        };

        var view = Build(plants, places, new CatalogueChoices { RoomId = living.Id });

        Assert.Equal("Living room", view.Title);
        Assert.Equal(2, view.Count);
        Assert.Equal(["In room", "On sill"], Names(Assert.Single(view.Groups)));
        Assert.Equal("Living room · Windowsill", view.Groups[0].Rows[1].Place);
    }

    [Fact]
    public void The_whole_collection_has_the_catalogue_title()
    {
        Assert.Equal("Plant catalogue", Build([Plant("A")]).Title);
    }

    [Fact]
    public void Rooms_come_in_order_with_plants_without_a_room_last()
    {
        var zed = new Place { Name = "Zed room" };
        var bath = new Place { Name = "bathroom" };
        var attic = new Place { Name = "Attic" };
        var places = new Places([zed, bath, attic]);
        var plants = new[]
        {
            Plant("A", p => p.PlaceId = zed.Id),
            Plant("B"),
            Plant("C", p => p.PlaceId = bath.Id),
            Plant("D", p => p.PlaceId = attic.Id)
        };

        var view = Build(plants, places);

        Assert.Equal(["Attic", "bathroom", "Zed room", "No room"], view.Groups.Select(g => g.Heading));
    }

    [Fact]
    public void Genera_come_in_order_with_plants_without_a_genus_last()
    {
        var plants = new[]
        {
            Plant("A", p => p.Genus = "monstera"),
            Plant("B"),
            Plant("C", p => p.Genus = "Hoya"),
            Plant("D", p => p.Genus = "Hoya")
        };

        var view = Build(plants, choices: new CatalogueChoices { Grouping = CatalogueGrouping.Genus });

        Assert.Equal(["Hoya", "Monstera", "No genus"], view.Groups.Select(g => g.Heading));
        Assert.Equal(["C", "D"], Names(view.Groups[0]));
    }

    [Fact]
    public void Plants_are_sorted_by_number_then_name_with_unnumbered_last()
    {
        var plants = new[]
        {
            Plant("Zed", p => p.CollectionNumber = "20"),
            Plant("No number b"),
            Plant("Ten", p => p.CollectionNumber = "10"),
            Plant("Ten b", p => p.CollectionNumber = "10b"),
            Plant("Nine", p => p.CollectionNumber = "9"),
            Plant("No number a")
        };

        var group = Assert.Single(Build(plants).Groups);

        Assert.Equal(["Nine", "Ten", "Ten b", "Zed", "No number a", "No number b"], Names(group));
    }

    [Fact]
    public void Totals_add_up_the_plants_that_have_a_price()
    {
        var living = new Place { Name = "Living room" };
        var places = new Places([living]);
        var plants = new[]
        {
            Plant("A", p => { p.PlaceId = living.Id; p.PricePaid = 10.5m; }),
            Plant("B", p => { p.PlaceId = living.Id; p.PricePaid = 4m; }),
            Plant("C", p => p.PlaceId = living.Id),
            Plant("D", p => p.PricePaid = 20m)
        };

        var view = Build(plants, places);

        Assert.Equal(34.5m, view.PriceTotal);
        Assert.Equal(3, view.PricedCount);
        var room = view.Groups[0];
        Assert.Equal("Living room", room.Heading);
        Assert.Equal(14.5m, room.PriceTotal);
        Assert.Equal(2, room.PricedCount);
    }

    [Fact]
    public void Nothing_is_totalled_when_no_plant_has_a_price()
    {
        var view = Build([Plant("A")]);

        Assert.Null(view.PriceTotal);
        Assert.Equal(0, view.PricedCount);
        Assert.Null(view.Groups[0].PriceTotal);
    }

    [Fact]
    public void The_photo_description_is_the_alt_text_and_the_name_is_the_fallback()
    {
        var described = new Photo { Description = "  Leaves in the morning sun " };
        var plain = new Photo();
        var plants = new[]
        {
            Plant("Described", p => p.CoverPhotoId = described.Id),
            Plant("Plain", p => p.CoverPhotoId = plain.Id),
            Plant("None")
        };

        var rows = Build(plants, photos: [described, plain]).Groups[0].Rows.ToDictionary(r => r.Name);

        Assert.Equal(described.Id, rows["Described"].PhotoId);
        Assert.Equal("Leaves in the morning sun", rows["Described"].PhotoAlt);
        Assert.Equal("Plain", rows["Plain"].PhotoAlt);
        Assert.Null(rows["None"].PhotoId);
        Assert.Equal("None", rows["None"].PhotoAlt);
    }

    [Fact]
    public void A_reference_photo_is_not_used_as_the_cover()
    {
        var reference = new Photo { IsReference = true, Description = "A label" };
        var plant = Plant("Hoya", p => p.CoverPhotoId = reference.Id);

        var row = Assert.Single(Assert.Single(Build([plant], photos: [reference], references: new HashSet<Guid> { reference.Id }).Groups).Rows);

        Assert.Null(row.PhotoId);
        Assert.Equal("Hoya", row.PhotoAlt);
    }

    [Fact]
    public void The_botanical_name_is_only_given_when_the_plant_has_a_nickname()
    {
        var plants = new[]
        {
            Plant("Big one", p => { p.Genus = "Hoya"; p.Species = "carnosa"; p.Cultivar = "Krimson Queen"; }),
            new Plant { Genus = "Monstera", Species = "deliciosa" }
        };

        var rows = Build(plants).Groups[0].Rows.ToDictionary(r => r.Name);

        Assert.Equal("Hoya carnosa 'Krimson Queen'", rows["Big one"].Botanical);
        Assert.Null(rows["Monstera deliciosa"].Botanical);
    }

    [Fact]
    public void Number_and_day_received_are_written_out()
    {
        var plant = Plant("A", p => { p.CollectionNumber = "#117"; p.AcquiredOn = LooseDate.Of(2024); });

        var row = Assert.Single(Build([plant]).Groups[0].Rows);

        Assert.Equal("117", row.Number);
        Assert.Equal("2024", row.Received);
    }
}
