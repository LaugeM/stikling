using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Plants;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void NotesCarriedFromTheParents()
    {
        var cases = new List<Case>();
        void Add(string name, object[] plants, object[]? propagations = null, object[]? seedLots = null, object[]? crosses = null)
        {
            var input = new
            {
                plants = plants.Select(p => Json(p)).ToArray(),
                propagations = (propagations ?? []).Select(p => Json(p)).ToArray(),
                seedLots = (seedLots ?? []).Select(p => Json(p)).ToArray(),
                crosses = (crosses ?? []).Select(p => Json(p)).ToArray()
            };
            var all = input.plants.Select(Read<Plant>).ToList();
            var crossings = new LineageCrossings(input.propagations.Select(Read<Propagation>), input.seedLots.Select(Read<SeedLot>),
                input.crosses.Select(Read<Cross>));
            cases.Add(new(name, input, new { note = LineageOrigins.For(all.First(p => p.Id == Id(1)), all, crossings).CarriedNote }));
        }

        Add("no parent", [new { id = Id(1), nameNote = "own 1" }]);
        Add("the parent's note, with its spaces tidied",
            [new { id = Id(1), nameNote = "its own", parentPlantId = Id(2) }, new { id = Id(2), nameNote = "  Bako \t  12 " }]);
        Add("the nearest of two ancestors",
        [
            new { id = Id(1), parentPlantId = Id(2) }, new { id = Id(2), nameNote = "   ", parentPlantId = Id(3) },
            new { id = Id(3), nameNote = "Sarawak", parentPlantId = Id(4) }, new { id = Id(4), nameNote = "AB 100" }
        ]);
        Add("a guessed parent is not followed",
            [new { id = Id(1), parentPlantId = Id(2), parentIsGuess = true }, new { id = Id(2), nameNote = "AB 100" }]);
        Add("it stops at a guess further up",
        [
            new { id = Id(1), parentPlantId = Id(2) }, new { id = Id(2), parentPlantId = Id(3), parentIsGuess = true },
            new { id = Id(3), nameNote = "AB 100" }
        ]);
        Add("a deleted parent is not followed",
            [new { id = Id(1), parentPlantId = Id(2) }, new { id = Id(2), nameNote = "AB 100", deletedAt = Now }]);
        Add("a circle ends",
            [new { id = Id(1), nameNote = "mine", parentPlantId = Id(2) }, new { id = Id(2), parentPlantId = Id(1) }]);

        object[] Sown(string? seed, string? pollen, string? own = null) =>
        [
            new { id = Id(1), nameNote = own, parentPlantId = Id(2), fromPropagationId = Id(10) },
            new { id = Id(2), nameNote = seed }, new { id = Id(3), nameNote = pollen }
        ];
        object[] batch = [new { id = Id(10), seedLotId = Id(20) }];
        object[] lot = [new { id = Id(20), crossId = Id(30) }];
        Add("a cross of two plants with the same code", Sown("AB 100", "ab  100"), batch, lot,
            [new { id = Id(30), podParentPlantId = Id(2), pollenParentPlantId = Id(3) }]);
        Add("a cross of two plants with different codes", Sown("AB 100", "AB 200"), batch, lot,
            [new { id = Id(30), podParentPlantId = Id(2), pollenParentPlantId = Id(3) }]);
        Add("a place name with no digit isn't a shared code", Sown("Bako", "Bako"), batch, lot,
            [new { id = Id(30), podParentPlantId = Id(2), pollenParentPlantId = Id(3) }]);
        Add("a pollen parent that is only a name", Sown("AB 100", null), batch, lot,
            [new { id = Id(30), podParentPlantId = Id(2), pollenParentName = "Somebody's plant" }]);
        Add("a pollen parent that is gone", Sown("AB 100", null)[..2], batch, lot,
            [new { id = Id(30), podParentPlantId = Id(2), pollenParentPlantId = Id(3) }]);
        Add("a self follows the one parent", Sown("AB 100", null), batch, lot,
            [new { id = Id(30), podParentPlantId = Id(2), pollenParentPlantId = Id(2) }]);
        Add("the same name on both sides is a self", Sown("AB 100", null), batch, lot,
            [new { id = Id(30), podParentName = "Pale one", pollenParentName = " pale ONE " }]);
        Add("two names on a cross", Sown("AB 100", null), batch, lot,
            [new { id = Id(30), podParentName = "Pale one", pollenParentName = "Dark one" }]);
        Add("a cross with no pollen parent follows the one parent", Sown("AB 100", null), batch, lot,
            [new { id = Id(30), podParentPlantId = Id(2), pollenParentName = "  " }]);
        Add("a deleted cross follows the one parent", Sown("AB 100", null), batch, lot,
            [new { id = Id(30), podParentPlantId = Id(2), pollenParentPlantId = Id(3), deletedAt = Now }]);
        Add("a shared code that one side has from its own parent",
        [
            new { id = Id(1), parentPlantId = Id(2), fromPropagationId = Id(10) }, new { id = Id(2), nameNote = "AB 100" },
            new { id = Id(3), nameNote = "Bako", parentPlantId = Id(4) }, new { id = Id(4), nameNote = "AB 100" }
        ], batch, lot, [new { id = Id(30), podParentPlantId = Id(2), pollenParentPlantId = Id(3) }]);
        Add("a plant between it and the cross has a note",
        [
            new { id = Id(1), parentPlantId = Id(5) }, new { id = Id(5), nameNote = "Bako", parentPlantId = Id(2), fromPropagationId = Id(10) },
            new { id = Id(2), nameNote = "AB 100" }, new { id = Id(3), nameNote = "AB 100" }
        ], batch, lot, [new { id = Id(30), podParentPlantId = Id(2), pollenParentPlantId = Id(3) }]);

        Check("lineage-notes.json", "The nearest locality or code a plant has from its parents.", cases);
    }
}
