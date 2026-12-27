using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Care;
using Stikling.Core.Edits;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Propagations;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests;

/// <summary>
/// A form whose record was deleted on another device. What a pull leaves of it has its id, its dates and who added it,
/// and nothing of what it held.
/// </summary>
public class SignedDeletionTests
{
    private static readonly DateTimeOffset Now = new(2026, 9, 20, 18, 0, 0, TimeSpan.Zero);
    private static readonly DateOnly Today = new(2026, 9, 20);

    private readonly Guid plant = Guid.NewGuid();
    private readonly Guid author = Guid.NewGuid();

    private static T Pulled<T>(RecordKind<T> kind, T record) where T : Entity
    {
        var json = JsonSerializer.SerializeToNode(record, JsonSerializerOptions.Web)!.AsObject();
        (json["updatedAt"], json["deletedAt"]) = (Now.AddMinutes(1), Now.AddMinutes(1));
        var stored = JsonNode.Parse(SyncRules.AsStored(kind.Name, JsonSerializer.SerializeToElement(json)))!.AsObject();
        stored["createdBy"] = Guid.NewGuid().ToString();
        return stored.Deserialize<T>(JsonSerializerOptions.Web)!;
    }

    [Fact]
    public async Task A_note_comes_back_with_what_it_held_and_what_was_typed()
    {
        var (timeline, measurements, time) = (new FakeTimelineRepository(), new FakeMeasurementRepository(), new FixedTime(Now));
        var edits = new EntryEdits(timeline, new TimelineService(timeline, new FakePhotoRepository(), measurements, time),
            new MeasurementService(measurements, new FakeOwnMeasureKindRepository(), timeline, time), time);
        var note = new TimelineEntry
        {
            SubjectType = SubjectType.Plant, SubjectId = plant, Kind = TimelineKind.Note, Text = "New leaf",
            OccurredAt = Now.AddDays(-3), CreatedBy = author, CreatedAt = Now, UpdatedAt = Now
        };
        timeline.Entries.Add(note);
        var edit = edits.Open(note, []);
        var draft = edit.NewDraft();
        draft.Text = "Two leaves";
        timeline.Entries[0] = Pulled(RecordKinds.Timeline, note);

        Assert.False((await edit.SaveAsync(draft, asNotes: false)).Saved);
        Assert.True(edit.Question.IsGone);
        edit.Question.BringBack();
        Assert.True((await edit.SaveAsync(draft, asNotes: false)).Saved);

        var stored = Assert.Single(timeline.Entries);
        Assert.Equal(("Two leaves", plant, TimelineKind.Note, Now.AddDays(-3), author, false),
            (stored.Text, stored.SubjectId, stored.Kind, stored.OccurredAt, stored.CreatedBy, stored.IsDeleted));
    }

    [Fact]
    public async Task Deleting_and_bringing_back_a_note_never_moves_the_propagations_dates()
    {
        var time = new FixedTime(Now);
        var timeline = new FakeTimelineRepository { Clock = time };
        var batches = new FakePropagationRepository();
        var photos = new FakePhotoRepository();
        var measurements = new FakeMeasurementRepository();
        var service = new PropagationService(batches, new FakePlantRepository(), timeline, new FakePropagationCareLogRepository(),
            new FakeCareLogRepository(), photos, time);
        var edits = new EntryEdits(timeline, new TimelineService(timeline, photos, measurements, time),
            new MeasurementService(measurements, new FakeOwnMeasureKindRepository(), timeline, time), time);
        var batch = new Propagation { Nickname = "Basil", StartedOn = Today.AddDays(-6), FirstRootOn = Today.AddDays(-3) };
        await batches.SaveAsync(batch);
        var note = new TimelineEntry
        {
            SubjectType = SubjectType.Propagation, SubjectId = batch.Id, Kind = TimelineKind.Note, Text = "Roots",
            OccurredAt = Now.AddDays(-3), CreatedBy = author, CreatedAt = Now, UpdatedAt = Now,
            Lines = [HistoryText.Line("FirstRootOnDay", HistoryArg.Of(3))]
        };
        timeline.Entries.Add(note);
        var edit = edits.Open(note, []);
        var draft = edit.NewDraft();
        draft.Day = Today.AddDays(-1);

        Assert.Empty(await service.UndoneByDeleteAsync(note));
        Assert.Empty(await service.DeleteEntryAsync(note));
        Assert.Equal(Today.AddDays(-3), batch.FirstRootOn);
        timeline.Entries[0] = Pulled(RecordKinds.Timeline, note);
        Assert.Null(timeline.Entries[0].Lines);
        Assert.False((await edit.SaveAsync(draft, asNotes: false)).Saved);
        batch.FirstRootOn = Today.AddDays(-2);
        batch.Nickname = "Green basil";
        await batches.SaveAsync(batch);
        edit.Question.BringBack();
        Assert.True((await edit.SaveAsync(draft, asNotes: false)).Saved);

        var restored = Assert.Single(timeline.Entries);
        Assert.False(restored.IsDeleted);
        Assert.Equal(draft.Day, time.LocalDay(restored.OccurredAt));
        Assert.Equal(Today.AddDays(-2), batch.FirstRootOn);
        Assert.Equal("Green basil", batch.Nickname);
        Assert.Equal(2, batches.Saves);
    }

    [Fact]
    public async Task Care_comes_back_with_what_it_held_and_what_was_typed()
    {
        var logs = new FakeCareLogRepository();
        var service = new CareService(logs, new FakeTimelineRepository(), new FakePlantRepository(), new FakeFeedRepository(),
            new FakeProductRepository(), new FakeOwnCareKindRepository(), new FixedTime(Now));
        var draft = new CareLog
        {
            PlantId = plant, Kind = CareKind.MoistureReading, OccurredOn = Today.AddDays(-2), Moisture = 3,
            CreatedBy = author, CreatedAt = Now, UpdatedAt = Now
        };
        var edit = new RecordEdit<CareLog>(draft);
        logs.Logs.Add(Pulled(RecordKinds.CareLogs, draft));
        draft.Notes = "Typed";

        Assert.False((await service.UpdateAsync(draft, edit, Today)).Saved);
        Assert.True(edit.IsGone);
        edit.BringBack();
        Assert.True((await service.UpdateAsync(draft, edit, Today)).Saved);

        var stored = Assert.Single(logs.Logs);
        Assert.Equal(("Typed", plant, CareKind.MoistureReading, Today.AddDays(-2), 3, author, false),
            (stored.Notes, stored.PlantId, stored.Kind, stored.OccurredOn, stored.Moisture, stored.CreatedBy, stored.IsDeleted));
    }
}
