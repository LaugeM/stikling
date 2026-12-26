using System.Text.Json;
using Stikling.Core.Care;
using Stikling.Core.Crosses;
using Stikling.Core.Edits;
using Stikling.Core.Fields;
using Stikling.Core.Files;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Problems;
using Stikling.Core.Settings;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests;

/// <summary>
/// What the buttons and the small sheets of the pages do when the page shows an older version of the record. The
/// stored record is the one another device changed, and the copy is what the page has.
/// </summary>
public class NewestVersionTests
{
    private static readonly DateTimeOffset Now = new(2026, 11, 6, 12, 0, 0, TimeSpan.Zero);
    private static readonly DateOnly Today = new(2026, 11, 6);
    private const string Elsewhere = "From the other device";
    private readonly FixedTime time = new(Now);

    private static T Copy<T>(T record) => JsonSerializer.Deserialize<T>(JsonSerializer.Serialize(record))!;

    private static void Later(Entity stored) => stored.UpdatedAt = stored.UpdatedAt.AddMinutes(1);

    private static string Label(Enum value) => value.ToString();

    // A sheet

    private static SheetEdit<Plant> VerdictSheet(Plant shown) => new(shown);

    private static Task<EditOutcome> SaveReason(SheetEdit<Plant> sheet, FakePlantRepository plants, string reason) =>
        sheet.SaveAsync(p => p.VerdictReason = reason, plants.GetWithDeletedAsync, (_, p) => plants.SaveAsync(p));

    [Fact]
    public async Task A_sheet_saves_what_was_typed_onto_the_newest_version_and_gives_it_to_the_page()
    {
        var plants = new FakePlantRepository();
        var stored = new Plant { Nickname = "Before", UpdatedAt = Now };
        await plants.SaveAsync(stored);
        var shown = Copy(stored);
        var sheet = VerdictSheet(shown);
        stored.Nickname = Elsewhere;
        Later(stored);

        Assert.True((await SaveReason(sheet, plants, "Grows fast")).Saved);

        Assert.Equal((Elsewhere, "Grows fast"), (stored.Nickname, stored.VerdictReason));
        Assert.Equal((Elsewhere, "Grows fast"), (shown.Nickname, shown.VerdictReason));
    }

    [Fact]
    public async Task A_sheet_asks_when_the_same_was_written_elsewhere_and_writes_nothing()
    {
        var plants = new FakePlantRepository();
        var stored = new Plant { Nickname = "Fig", UpdatedAt = Now };
        await plants.SaveAsync(stored);
        var sheet = VerdictSheet(Copy(stored));
        stored.VerdictReason = Elsewhere;
        Later(stored);

        Assert.False((await SaveReason(sheet, plants, "Grows fast")).Saved);

        Assert.True(sheet.Edit.IsAsking);
        Assert.Equal(Elsewhere, stored.VerdictReason);
    }

    [Fact]
    public async Task A_sheet_asks_before_it_brings_a_deleted_record_back()
    {
        var plants = new FakePlantRepository();
        var stored = new Plant { Nickname = "Fig", UpdatedAt = Now };
        await plants.SaveAsync(stored);
        var sheet = VerdictSheet(Copy(stored));
        stored.DeletedAt = Now;

        Assert.False((await SaveReason(sheet, plants, "Grows fast")).Saved);

        Assert.True(sheet.Edit.IsAsking);
        Assert.True(stored.IsDeleted);
    }

    // The same status on both sides

    [Fact]
    public async Task The_same_status_set_on_both_sides_keeps_the_first_day_and_asks_nothing()
    {
        var plants = new FakePlantRepository();
        var stored = new Plant { Nickname = "Fig", UpdatedAt = Now };
        await plants.SaveAsync(stored);
        var shown = Copy(stored);
        var sheet = new SheetEdit<Plant>(shown);
        (stored.Status, stored.StatusSince) = (PlantStatus.Died, Today.AddDays(-3));
        Later(stored);

        var outcome = await new PlantService(plants, new FakeTimelineRepository(), time)
            .SetStatusAsync(sheet, p => (p.Status, p.StatusSince) = (PlantStatus.Died, Today), Label);

        Assert.True(outcome.Saved);
        Assert.False(sheet.Edit.IsAsking);
        Assert.Equal(Today.AddDays(-3), stored.StatusSince);
        Assert.Equal(Today.AddDays(-3), shown.StatusSince);
    }

    // Pest cases

    [Fact]
    public void A_case_resolved_elsewhere_keeps_its_day()
    {
        var item = new PestCase { Status = PestCaseStatus.Resolved, ResolvedOn = Today.AddDays(-2) };

        Assert.False(PestService.Resolve(item, Today));
        Assert.Equal(Today.AddDays(-2), item.ResolvedOn);
    }

    [Theory]
    [InlineData(PestCaseStatus.Active, true, false)]
    [InlineData(PestCaseStatus.Monitoring, false, true)]
    [InlineData(PestCaseStatus.Resolved, false, false)]
    public void Watching_and_treating_only_start_from_the_other_one(PestCaseStatus status, bool watches, bool treats)
    {
        var watched = new PestCase { Status = status, StartedOn = Today };
        var treated = new PestCase { Status = status, StartedOn = Today };

        Assert.Equal(watches, PestService.StartWatching(watched, Today));
        Assert.Equal(treats, PestService.TreatAgain(treated, Today));
        Assert.Equal(watches ? PestCaseStatus.Monitoring : status, watched.Status);
        Assert.Equal(treats ? PestCaseStatus.Active : status, treated.Status);
    }

    [Fact]
    public void Only_the_plan_the_page_showed_is_stopped_and_a_running_one_is_not_replaced()
    {
        var plan = new TreatmentPlan { Name = "Weekly", Steps = [new PlanStep { What = "Spray" }] };
        var item = new PestCase { StartedOn = Today };
        Assert.True(PestService.StartPlan(item, plan, Today));

        Assert.False(PestService.StartPlan(item, new TreatmentPlan { Name = "Other", Steps = [new PlanStep { What = "Wash" }] }, Today));
        Assert.Equal("Weekly", item.PlanName);
        Assert.False(PestService.StopPlan(item, Guid.NewGuid(), Today, Today));
        Assert.True(item.PlanRunning);
        Assert.True(PestService.StopPlan(item, plan.Id, Today, Today));
        Assert.False(item.PlanRunning);
        Assert.False(PestService.StopPlan(item, plan.Id, Today, Today));
    }

    [Fact]
    public async Task Seen_on_a_plant_keeps_what_the_case_got_elsewhere()
    {
        var cases = new FakePestCaseRepository();
        var plant = new Plant { Nickname = "Fig" };
        var stored = new PestCase { StartedOn = Today, PlantIds = [plant.Id], UpdatedAt = Now };
        await cases.SaveAsync(stored);
        var shown = Copy(stored);
        stored.Notes = Elsewhere;
        Later(stored);

        await new PestFoundService(cases, new FakeTimelineRepository(), time).MarkAsync(shown, plant, Today);

        Assert.Equal(Elsewhere, stored.Notes);
        Assert.Contains(plant.Id, stored.FoundOnPlantIds);
    }

    // Problems

    [Fact]
    public async Task A_problem_closed_elsewhere_keeps_how_it_ended_and_gets_no_second_line()
    {
        var problems = new FakeProblemRepository();
        var timeline = new FakeTimelineRepository();
        var service = new ProblemService(problems, new FakeProblemUpdateRepository(), timeline, time);
        var stored = await service.OpenAsync(new Plant { Nickname = "Fig" }, new Problem { StartedOn = Today, Signs = [nameof(ProblemSign.YellowLeaves)] }, []);
        var shown = Copy(stored);
        await service.CloseAsync(stored, ProblemOutcome.WentAway, Today);
        var lines = timeline.Entries.Count;

        await service.CloseAsync(shown, ProblemOutcome.Died, Today);

        Assert.Equal(ProblemOutcome.WentAway, (await problems.GetAsync(shown.Id))!.Outcome);
        Assert.Equal(ProblemOutcome.WentAway, shown.Outcome);
        Assert.Equal(lines, timeline.Entries.Count);
    }

    [Fact]
    public async Task Closing_and_reopening_a_problem_keep_what_was_written_elsewhere()
    {
        var problems = new FakeProblemRepository();
        var service = new ProblemService(problems, new FakeProblemUpdateRepository(), new FakeTimelineRepository(), time);
        var opened = await service.OpenAsync(new Plant { Nickname = "Fig" }, new Problem { StartedOn = Today, Signs = [nameof(ProblemSign.YellowLeaves)] }, []);
        var shown = Copy(opened);
        opened.Note = Elsewhere;
        await problems.SaveAsync(opened);

        await service.CloseAsync(shown, ProblemOutcome.WentAway, Today);
        var closed = (await problems.GetAsync(shown.Id))!;
        Assert.Equal((Elsewhere, ProblemOutcome.WentAway), (closed.Note, closed.Outcome!.Value));

        var older = Copy(closed);
        closed.Note = "Changed again";
        await problems.SaveAsync(closed);
        await service.ReopenAsync(older);

        var reopened = (await problems.GetAsync(shown.Id))!;
        Assert.Null(reopened.ClosedOn);
        Assert.Equal("Changed again", reopened.Note);
    }

    [Fact]
    public async Task Closing_a_deleted_problem_writes_nothing()
    {
        var problems = new FakeProblemRepository();
        var timeline = new FakeTimelineRepository();
        var service = new ProblemService(problems, new FakeProblemUpdateRepository(), timeline, time);
        var stored = await service.OpenAsync(new Plant { Nickname = "Fig" }, new Problem { StartedOn = Today, Signs = [nameof(ProblemSign.YellowLeaves)] }, []);
        var shown = Copy(stored);
        await problems.DeleteAsync(stored.Id);
        var lines = timeline.Entries.Count;

        await service.CloseAsync(shown, ProblemOutcome.WentAway, Today);

        Assert.True((await problems.GetWithDeletedAsync(stored.Id))!.IsDeleted);
        Assert.True(shown.IsDeleted);
        Assert.Equal(lines, timeline.Entries.Count);
    }

    // Crosses and seed lots

    [Fact]
    public async Task The_buttons_of_a_cross_and_a_seed_lot_keep_what_was_written_elsewhere()
    {
        var crosses = new FakeCrossRepository();
        var lots = new FakeSeedLotRepository();
        var service = new CrossService(crosses, lots, new FakeGerminationTestRepository(), new FakePlantRepository(), new FakePropagationRepository());
        var cross = new Cross { PodParentName = "A", PollenParentName = "B", PollinatedOn = Today };
        var lot = new SeedLot { Genus = "Hoya" };
        await crosses.SaveAsync(cross);
        await lots.SaveAsync(lot);
        var (shownCross, shownLot) = (Copy(cross), Copy(lot));
        cross.Note = lot.Note = Elsewhere;
        Later(cross);
        Later(lot);

        Assert.True(await service.SetOutcomeAsync(shownCross, CrossOutcome.DidNotTake));
        Assert.True(await service.SetUsedUpAsync(shownLot, Today));

        Assert.Equal((Elsewhere, CrossOutcome.DidNotTake), (cross.Note, cross.Outcome));
        Assert.Equal((Elsewhere, Today), (lot.Note, lot.UsedUpOn!.Value));

        // Used up already keeps the day it was used up on
        Assert.False(await service.SetUsedUpAsync(shownLot, Today.AddDays(1)));
        Assert.Equal(Today, lot.UsedUpOn);
    }

    // Numbers

    [Fact]
    public async Task Numbering_leaves_a_plant_that_got_a_number_or_was_deleted_meanwhile()
    {
        var plants = new FakePlantRepository();
        var propagations = new FakePropagationRepository();
        Plant[] stored = [new() { Nickname = "A" }, new() { Nickname = "B" }, new() { Nickname = "C" }];
        foreach (var plant in stored)
            await plants.SaveAsync(plant);
        var service = new CollectionNumberService(plants, propagations);
        var plan = CollectionNumbers.Plan(stored.Select(Copy), []);
        Assert.Equal(3, plan.Plants.Count);
        stored[0].CollectionNumber = "Mine 7";
        stored[1].DeletedAt = Now;
        stored[2].Notes = Elsewhere;

        await service.ApplyAsync(plan);

        Assert.Equal("Mine 7", stored[0].CollectionNumber);
        Assert.True(stored[1].IsDeleted);
        Assert.Null(stored[1].CollectionNumber);
        Assert.False(string.IsNullOrWhiteSpace(stored[2].CollectionNumber));
        Assert.Equal(Elsewhere, stored[2].Notes);
    }

    // The history

    [Fact]
    public async Task A_photo_that_moves_with_its_note_keeps_the_label_it_got_elsewhere()
    {
        var timeline = new FakeTimelineRepository();
        var photos = new FakePhotoRepository();
        var photo = new Photo { TakenAt = Now.AddDays(-3), UpdatedAt = Now };
        photos.Photos[photo.Id] = photo;
        var entry = new TimelineEntry { Kind = TimelineKind.Note, Text = "New leaf", OccurredAt = Now.AddDays(-3), PhotoIds = [photo.Id] };
        timeline.Entries.Add(entry);
        photos.BeforeNextUpdate = () =>
        {
            var changed = Copy(photo);
            changed.Description = Elsewhere;
            Later(changed);
            photos.Photos[photo.Id] = changed;
        };

        await new TimelineService(timeline, photos, new FakeMeasurementRepository(), time).CorrectAsync(entry, "New leaf", Today.AddDays(-5));

        var saved = photos.Photos[photo.Id];
        Assert.Equal(Elsewhere, saved.Description);
        Assert.Equal(entry.OccurredAt, saved.TakenAt);
    }

    // Own kinds, files and names

    [Fact]
    public async Task The_forms_of_ones_own_kinds_and_fields_ask_when_another_name_was_given_elsewhere()
    {
        var careKinds = new FakeOwnCareKindRepository();
        var care = new OwnCareKind { Name = "Rinsed", UpdatedAt = Now };
        await careKinds.SaveAsync(care);
        var careSheet = new SheetEdit<OwnCareKind>(Copy(care));
        care.Name = "Showered";
        Later(care);
        Assert.False((await new OwnCareKindService(careKinds, new FakeCareLogRepository()).SaveAsync(careSheet, "Washed", null, false)).Saved);
        Assert.Equal("Showered", care.Name);

        var fields = new FakeOwnFieldRepository();
        var field = new OwnField { Name = "Shelf code", UpdatedAt = Now };
        await fields.SaveAsync(field);
        var fieldSheet = new SheetEdit<OwnField>(Copy(field));
        field.Name = "Shelf";
        Later(field);
        Assert.False((await new OwnFieldService(fields, new FakePlantRepository()).RenameAsync(fieldSheet, "Row")).Saved);
        Assert.Equal("Shelf", field.Name);

        var measures = new FakeOwnMeasureKindRepository();
        var measure = new OwnMeasureKind { Name = "Pseudobulbs", UpdatedAt = Now };
        await measures.SaveAsync(measure);
        var measureSheet = new SheetEdit<OwnMeasureKind>(Copy(measure));
        measure.DeletedAt = Now;
        var service = new MeasurementService(new FakeMeasurementRepository(), measures, new FakeTimelineRepository(), time);
        Assert.False((await service.RenameOwnKindAsync(measureSheet, "Bulbs")).Saved);
        Assert.True(measureSheet.Edit.IsAsking);
        Assert.True(measure.IsDeleted);
    }

    [Fact]
    public async Task A_file_renamed_elsewhere_is_asked_about()
    {
        var files = new FakeFileRepository();
        var file = new AttachedFile { Name = "Label.pdf" };
        files.Files[file.Id] = file;
        var sheet = new SheetEdit<AttachedFile>(Copy(file));
        file.Name = "Passport.pdf";
        Later(file);

        await new FileService(files, time).RenameAsync(sheet, "Receipt.pdf");

        Assert.True(sheet.Edit.IsAsking);
        Assert.Equal("Passport.pdf", file.Name);
    }

    [Fact]
    public async Task A_first_note_on_a_name_asks_when_another_device_wrote_one_meanwhile()
    {
        var notes = new FakeNameNoteRepository();
        var names = new PlantNameService(new FakePlantNameSource(new PlantNameData { Genera = [new GenusNames { Name = "Hoya", Species = ["carnosa"] }] }),
            new FakePlantRepository(), new FakePropagationRepository(), new SettingsService(new FakeSettingsRepository()), new FakeDeviceLanguages("en-GB"));
        var service = new NameNoteService(notes, names);
        var sheet = await service.EditAsync(null, NameLevel.Genus, "Hoya", null, null);
        await service.SaveAsync(NameLevel.Genus, "Hoya", null, null, Elsewhere);

        Assert.False((await service.SaveAsync(sheet, "Mine like it tight")).Saved);

        Assert.True(sheet.Edit.IsAsking);
        Assert.Equal(Elsewhere, Assert.Single(await notes.GetAllAsync()).Text);
    }
}
