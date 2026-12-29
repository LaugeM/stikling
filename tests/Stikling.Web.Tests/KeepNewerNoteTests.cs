using Bunit;
using Microsoft.AspNetCore.Components;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;

namespace Stikling.Web.Tests;

/// <summary>Correcting a note on the history, whose earlier versions and measurements are kept with it.</summary>
public class KeepNewerNoteTests : KeepNewerFormTests<TimelineEntry>
{
    private readonly Guid plantId = Guid.NewGuid();

    protected override RecordKind<TimelineEntry> Kind => RecordKinds.Timeline;
    protected override string Mine => "text";
    protected override string Other => "comesBackOn";
    protected override string OtherBefore => Today.AddDays(10).ToString("yyyy-MM-dd");
    protected override string OtherChanged => Today.AddDays(20).ToString("yyyy-MM-dd");

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var entry = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plantId,
            Kind = TimelineKind.Note,
            OccurredAt = Clock.GetUtcNow().AddDays(-3),
            Text = "Before",
            ComesBackOn = Today.AddDays(10)
        };
        await Get<ITimelineRepository>().AddAsync(entry);
        await Get<MeasurementService>().SetForEntryAsync(entry, [MeasureValue.Of(MeasureKind.Height, 12)]);
        var page = Render<Components.Timeline>(p => p
            .AddCascadingValue(Editor)
            .Add(t => t.SubjectType, SubjectType.Plant)
            .Add(t => t.SubjectId, plantId));
        page.WaitForAssertion(() => page.Find(".entry-action"));
        page.Find(".entry-action").Click();
        Button(page, "Edit").Click();
        page.WaitForAssertion(() => page.Find(".entry-editor textarea"));
        return (entry.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find(".entry-editor textarea").Input(text);

    protected override void Save(IRenderedComponent<IComponent> page) => page.Find(".entry-editor .btn-primary").Click();

    [Fact]
    public async Task What_the_other_device_wrote_stays_as_an_earlier_version_when_mine_is_kept()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, "Typed");
        Stored.ChangeElsewhere(Kind, id, Mine, "From the other device");
        Save(page);
        page.WaitForAssertion(() => page.Find(".newer-version input[value=mine]").Change("mine"));

        Save(page);

        page.WaitForAssertion(() => Assert.Equal("Typed", Stored.Text(Kind, id, Mine)));
        Assert.Equal("From the other device", Stored.Record(Kind, id)["edits"]![0]!["text"]!.ToString());
    }

    [Theory]
    [InlineData("7,5", 7.5)]
    [InlineData("7.5", 7.5)]
    [InlineData("7,5,,", 12)]
    [InlineData("-", 12)]
    public async Task Editing_a_height_accepts_comma_and_keeps_bad_typing_in_the_sheet(string text, double expected)
    {
        var (id, page) = await OpenFormAsync();
        Type(page, "Updated");
        page.Find("input[id$='-Height']").Input(text);
        Save(page);
        var stored = Assert.Single(Stored.All(RecordKinds.Measurements));
        Assert.Equal((decimal)expected, stored["value"]!.GetValue<decimal>());
        Assert.Equal(expected == 12 ? "Before" : "Updated", Stored.Text(Kind, id, Mine));
    }

    [Fact]
    public async Task A_measurement_corrected_elsewhere_is_kept_beside_the_note()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, "Typed");
        var height = Guid.Parse(Stored.All(RecordKinds.Measurements).Single()["id"]!.ToString());
        Stored.ChangeElsewhere(RecordKinds.Measurements, height, "value", 15);

        Save(page);

        page.WaitForAssertion(() => Assert.Equal("Typed", Stored.Text(Kind, id, Mine)));
        Assert.Equal("15", Stored.Text(RecordKinds.Measurements, height, "value"));
        Assert.Null(Stored.Record(RecordKinds.Measurements, height)["deletedAt"]);
    }

    [Fact]
    public async Task A_note_the_server_deleted_comes_back_whole()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, "Typed");
        var height = Guid.Parse(Stored.All(RecordKinds.Measurements).Single()["id"]!.ToString());
        Stored.DeleteElsewhereStripped(Kind, id);
        Stored.DeleteElsewhereStripped(RecordKinds.Measurements, height);
        Save(page);

        page.WaitForAssertion(() => page.Find(".newer-version .btn-outline-primary").Click());

        page.WaitForAssertion(() => Assert.Null(Stored.Record(Kind, id)["deletedAt"]));
        Assert.Equal("Typed", Stored.Text(Kind, id, Mine));
        Assert.Equal(plantId.ToString(), Stored.Text(Kind, id, "subjectId"));
        Assert.Equal(OtherBefore, Stored.Text(Kind, id, Other));
        page.WaitForAssertion(() => Assert.Contains(Stored.All(RecordKinds.Measurements),
            m => m["deletedAt"] is null && m["value"]!.ToString() == "12"));
    }

    // Clearing the text of a note with a measurement leaves an entry of the measurement
    private void ClearTextElsewhere(Guid id)
    {
        Stored.ChangeElsewhere(Kind, id, "text", "Measured: 12 cm tall");
        Stored.ChangeElsewhere(Kind, id, "event", nameof(TimelineEvent.Measured));
        Stored.ChangeElsewhere(Kind, id, "kind", nameof(TimelineKind.Change));
        Stored.ChangeElsewhere(Kind, id, "comesBackOn", null);
    }

    [Fact]
    public async Task Text_typed_here_is_kept_when_the_text_was_cleared_elsewhere()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, "Typed");
        ClearTextElsewhere(id);
        Save(page);
        page.WaitForAssertion(() => page.Find(".newer-version input[value=mine]").Change("mine"));

        Save(page);

        page.WaitForAssertion(() => Assert.Equal("Typed", Stored.Text(Kind, id, Mine)));
        Assert.Equal(nameof(TimelineKind.Note), Stored.Text(Kind, id, "kind"));
        Assert.Null(Stored.Record(Kind, id)["event"]);
        Assert.Single(Stored.All(RecordKinds.Measurements), m => m["deletedAt"] is null);
    }

    [Fact]
    public async Task A_day_to_come_back_on_is_not_dropped_when_the_text_was_cleared_elsewhere()
    {
        var (id, page) = await OpenFormAsync();
        var day = page.Find(".entry-editor .bring-back input[type=date]");
        day.Change(Today.AddDays(30).ToString("yyyy-MM-dd"));
        ClearTextElsewhere(id);
        Save(page);
        page.WaitForAssertion(() => page.Find(".newer-version input[value=mine]").Change("mine"));

        Save(page);

        page.WaitForAssertion(() => Assert.Contains("needs some text to come back", page.Markup));
        Assert.Equal("Measured: 12 cm tall", Stored.Text(Kind, id, "text"));
    }

    [Fact]
    public async Task A_note_that_is_gone_from_the_store_can_be_brought_back()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, "Typed");
        Stored.Forget(Kind, id);
        Save(page);

        page.WaitForAssertion(() => page.Find(".newer-version .btn-outline-primary").Click());

        page.WaitForAssertion(() => Assert.Equal("Typed", Stored.Text(Kind, id, Mine)));
        Assert.Equal(plantId.ToString(), Stored.Text(Kind, id, "subjectId"));
    }

    [Fact]
    public async Task Cancelling_a_note_that_was_deleted_takes_it_off_the_page()
    {
        var (id, page) = await OpenFormAsync();
        Stored.DeleteElsewhere(Kind, id);
        await page.InvokeAsync(page.FindComponents<Components.ReloadOnSync>()[0].Instance.Reload.InvokeAsync);

        Button(page, "Cancel").Click();

        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".timeline-entry")));
    }

    [Fact]
    public async Task A_note_being_corrected_does_not_follow_to_another_plant()
    {
        var (_, page) = await OpenFormAsync();

        ((IRenderedComponent<Components.Timeline>)page).Render(p => p.Add(t => t.SubjectId, Guid.NewGuid()));

        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".timeline-entry")));
        Assert.Empty(page.FindAll(".entry-editor"));
    }

    [Fact]
    public async Task What_is_typed_stays_when_a_sync_takes_the_note_away()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, "Typed");
        Stored.DeleteElsewhere(Kind, id);

        await page.InvokeAsync(page.FindComponents<Components.ReloadOnSync>()[0].Instance.Reload.InvokeAsync);

        Assert.Equal("Typed", page.Find(".entry-editor textarea").GetAttribute("value"));
    }
}
