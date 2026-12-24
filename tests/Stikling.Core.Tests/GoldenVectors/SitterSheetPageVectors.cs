using Stikling.Core.Care;
using Stikling.Core.Away;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task The_sitter_sheet_service_reads_one_record_and_preserves_a_future_field_when_saved()
    {
        var repo = new FakeSitterSheetRepository();
        var service = new SitterSheetService(repo);
        var defaults = await service.GetAsync();
        Assert.Empty(repo.Sheets);
        var incoming = Read<SitterSheet>(Json(new
        {
            id = SitterSheet.SheetId, layout = 101, hidePhotos = true, futureLabel = "Example",
            leftOff = new[] { Id(101), Id(102), Id(101) }
        }));
        await service.SaveAsync(incoming);
        var loaded = await service.GetAsync();
        var before = Json(loaded);
        loaded.HasMeter = true;
        loaded.LeftOff.Remove(Id(101));
        loaded.LeftOff.Add(Id(101));
        await service.SaveAsync(loaded);
        Check("sitter-sheet-save.json", "The default is unsaved. A later choice updates the same collection sheet.",
            [new Case("Defaults, a future field, an unknown layout and a repeated unchecked id.",
                new { before, plantId = Id(101) }, new { defaults = Json(defaults), after = Json(await service.GetAsync()), count = repo.Sheets.Count })]);
    }

    [Fact]
    public void The_sitter_sheet_maps_checks_to_visits_and_keeps_left_off_subjects_in_the_picker()
    {
        var world = new RoundWorld(RoundPerson, [], Json(new { }));
        var examples = new List<Case>();
        var from = RoundDay;
        var until = from.AddDays(18);
        foreach (var pattern in Enum.GetValues<VisitPattern>())
        {
            var visits = SitterVisits.Dates(pattern, from, until);
            foreach (var meter in new[] { false, true })
            foreach (var days in new[] { 0, 4 })
            {
                var due = from.AddDays(5);
                examples.Add(new Case($"{pattern}, meter {meter}, usual days {days}.",
                    new { from, until, pattern, meter, days, due },
                    new { visits, chosen = SitterSheetBuilder.Map(visits, due, days, meter) }));
            }
        }
        Check("sitter-sheet-visits.json", "Visits are checks, not watering dates.", examples);
        var plant = new Plant { Id = Id(101), Nickname = "Oak" };
        var cutting = new Propagation { Id = Id(102), Nickname = "Twig" };
        var shapes = new List<Case>();
        foreach (var hide in new[] { false, true })
        {
            var sheet = new SitterSheet { HasMeter = true, MeterWhere = " Shelf... ", LeftOff = [plant.Id],
                HidePlaces = hide, HideHowWatered = hide, HidePace = hide, HidePhotos = hide, HideNotes = hide };
            var view = SitterSheetBuilder.Build(sheet, [], [plant], [cutting], [], [], null, [], Places.None,
                Hemisphere.Northern, world.Time);
            shapes.Add(new Case($"Picker keeps the left-off plant, hidden fields {hide}.",
                new { plant = Json(plant), cutting = Json(cutting), sheet = Json(sheet) },
                new { picks = view.Candidates.Select(c => new { c.Id, c.OnSheet, c.IsPlant }),
                    subjects = view.Subjects.Select(s => s.Id), view.HasDates, view.ShowPhotos,
                    checks = view.Box.Check.Count, steps = view.Box.Steps.Count, sheetId = SitterSheet.SheetId }));
        }
        Check("sitter-sheet-page.json", "The page keeps candidates, cards and safety steps separate.", shapes);
    }
}
