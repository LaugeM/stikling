using System.Text.Json.Nodes;
using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Care;
using Stikling.Core.Crosses;
using Stikling.Core.Fields;
using Stikling.Core.Files;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Problems;
using Stikling.Core.Sync;
using Stikling.Web.Components;
using Stikling.Web.Services;
using CrossPage = Stikling.Web.Pages.CrossDetail;
using KindsOfCarePage = Stikling.Web.Pages.KindsOfCare;
using MeasurementKindsPage = Stikling.Web.Pages.MeasurementKinds;
using OwnFieldsPage = Stikling.Web.Pages.OwnFields;
using ProblemPage = Stikling.Web.Pages.ProblemDetail;
using SeedLotPage = Stikling.Web.Pages.SeedLotDetail;
using TreatmentChecklistPage = Stikling.Web.Pages.TreatmentChecklistPage;

namespace Stikling.Web.Tests;

// The sheets for something short, by the same rule as the forms

public class KeepNewerOwnCareKindTests : KeepNewerFormTests<OwnCareKind>
{
    protected override RecordKind<OwnCareKind> Kind => RecordKinds.OwnCareKinds;
    protected override string Mine => "name";
    protected override string Other => "onHistory";
    protected override string OtherBefore => "false";
    protected override string OtherChanged => "true";
    protected override JsonNode OtherChangedStored => true;

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var kind = await SeedAsync(Get<IOwnCareKindRepository>(), new OwnCareKind { Name = "Before" });
        var page = Open<KindsOfCarePage>();
        page.WaitForAssertion(() => page.Find(".kind-row"));
        page.Find(".kind-row").Click();
        page.WaitForAssertion(() => page.Find("#kind-edit-name"));
        return (kind.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#kind-edit-name").Input(text);

    protected override void Save(IRenderedComponent<IComponent> page) => Button(page, "Save").Click();

    [Fact]
    public async Task Saving_again_changes_the_entries_when_that_failed_the_first_time()
    {
        var kind = await SeedAsync(Get<IOwnCareKindRepository>(), new OwnCareKind { Name = "Before" });
        var plant = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Fig" });
        var entry = await SeedAsync(Get<ICareLogRepository>(),
            new CareLog { PlantId = plant.Id, OccurredOn = Today, OwnKindId = kind.Id, OwnKindName = "Before", Kind = kind.LogKind });
        var page = Open<KindsOfCarePage>();
        page.WaitForAssertion(() => page.Find(".kind-row"));
        page.Find(".kind-row").Click();
        page.WaitForAssertion(() => page.Find("#kind-edit-name"));
        page.FindAll(".sheet .chip")[1].Click();
        page.WaitForAssertion(() => page.Find("#kind-edit-entries"));
        page.Find("#kind-edit-entries").Change(true);
        Stored.FailNextWriteOf(RecordKinds.CareLogs);

        Save(page);
        page.WaitForAssertion(() => page.Find("[role=alert]"));
        Assert.NotEqual("Watered", Stored.Text(RecordKinds.CareLogs, entry.Id, "kind"));
        Save(page);

        page.WaitForAssertion(() => Assert.Equal("Watered", Stored.Text(RecordKinds.CareLogs, entry.Id, "kind")));
    }
}

public class KeepNewerMeasureKindTests : KeepNewerFormTests<OwnMeasureKind>
{
    public KeepNewerMeasureKindTests() => Services.AddSingleton<IOwnMeasureKindRepository, IndexedDbOwnMeasureKindRepository>();

    protected override RecordKind<OwnMeasureKind> Kind => RecordKinds.OwnMeasureKinds;
    protected override string Mine => "name";
    protected override string Other => "isLength";
    protected override string OtherBefore => "false";
    protected override string OtherChanged => "true";
    protected override JsonNode OtherChangedStored => true;

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var kind = await SeedAsync(Get<IOwnMeasureKindRepository>(), new OwnMeasureKind { Name = "Before" });
        var page = Open<MeasurementKindsPage>();
        page.WaitForAssertion(() => page.Find(".kind-row"));
        page.Find(".kind-row").Click();
        page.WaitForAssertion(() => page.Find("#measure-kind-name"));
        return (kind.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#measure-kind-name").Input(text);

    protected override void Save(IRenderedComponent<IComponent> page) => Button(page, "Save").Click();
}

public class KeepNewerOwnFieldTests : KeepNewerFormTests<OwnField>
{
    public KeepNewerOwnFieldTests()
    {
        Services.AddSingleton<IOwnFieldRepository, IndexedDbOwnFieldRepository>();
        Services.AddSingleton<OwnFieldService>();
    }

    protected override RecordKind<OwnField> Kind => RecordKinds.OwnFields;
    protected override string Mine => "name";
    protected override string Other => "isLink";
    protected override string OtherBefore => "false";
    protected override string OtherChanged => "true";
    protected override JsonNode OtherChangedStored => true;

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var field = await SeedAsync(Get<IOwnFieldRepository>(), new OwnField { Name = "Before" });
        var page = Open<OwnFieldsPage>();
        page.WaitForAssertion(() => page.Find(".field-row"));
        page.Find(".field-row").Click();
        page.WaitForAssertion(() => page.Find("#field-edit-name"));
        return (field.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#field-edit-name").Input(text);

    protected override void Save(IRenderedComponent<IComponent> page) =>
        page.Find("#field-edit-name").ParentElement!.QuerySelector(".btn-primary")!.Click();
}

public class KeepNewerFileNameTests : KeepNewerFormTests<AttachedFile>
{
    public KeepNewerFileNameTests()
    {
        Services.AddSingleton<IFileRepository, IndexedDbFileRepository>();
        Services.AddSingleton<FileService>();
        Services.AddSingleton<AttachmentService>();
        Services.AddSingleton<AttachmentActions>();
    }

    protected override RecordKind<AttachedFile> Kind => RecordKinds.Files;
    protected override string Mine => "name";
    protected override string Other => "contentType";
    protected override string OtherBefore => "application/pdf";
    protected override string OtherChanged => "image/jpeg";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var subject = Guid.NewGuid();
        var file = await SeedAsync(Get<IFileRepository>(),
            new AttachedFile { Name = "Before", SubjectType = FileSubject.Plant, SubjectId = subject, ContentType = AttachedFile.Pdf, Size = 10 });
        var card = Render<FilesCard>(p => p
            .Add(c => c.SubjectType, FileSubject.Plant).Add(c => c.SubjectId, subject).Add(c => c.CanEdit, true).Add(c => c.InputId, "files"));
        card.WaitForAssertion(() => card.Find(".file-more"));
        card.Find(".file-more").Click();
        card.WaitForAssertion(() => card.Find(".sheet-action"));
        card.Find(".sheet-action").Click();
        card.WaitForAssertion(() => card.Find("input[id^=file-name]"));
        return (file.Id, card);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("input[id^=file-name]").Input(text);

    protected override void Save(IRenderedComponent<IComponent> page) => Button(page, "Save").Click();

    // The contents of a deleted file are gone, so it isn't offered back
    [Fact]
    public override async Task A_record_deleted_elsewhere_stays_deleted_until_it_is_brought_back()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        Stored.DeleteElsewhere(Kind, id);

        Save(page);

        page.WaitForAssertion(() => Assert.Contains("This file was deleted somewhere else", page.Find("[role=alert]").TextContent));
        Assert.Empty(page.FindAll(".newer-version"));

        Save(page);
        Assert.NotNull(Stored.Record(Kind, id)["deletedAt"]);
    }

    [Fact]
    public override async Task A_record_deleted_elsewhere_can_be_left_deleted()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        Stored.DeleteElsewhere(Kind, id);
        Save(page);
        page.WaitForAssertion(() => page.Find("[role=alert]"));

        Button(page, "Cancel").Click();

        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".file-more")));
        Assert.NotNull(Stored.Record(Kind, id)["deletedAt"]);
    }
}

public class KeepNewerNameNoteTests : KeepNewerFormTests<NameNote>
{
    public KeepNewerNameNoteTests()
    {
        Services.AddSingleton<INameNoteRepository, IndexedDbNameNoteRepository>();
        Services.AddSingleton<NameNoteService>();
    }

    protected override RecordKind<NameNote> Kind => RecordKinds.NameNotes;
    protected override string Mine => "text";

    // A note has nothing but its text, so the other field is one a newer version of the app added
    protected override string Other => "anotherField";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var key = NameNoteService.KeyOf(NameLevel.Genus, "Hoya", null, null)!;
        var note = await SeedAsync(Get<INameNoteRepository>(),
            new NameNote { Id = NameNote.IdFor(NameLevel.Genus, key), Level = NameLevel.Genus, Key = key, Text = "Before" });
        Stored.ChangeElsewhere(Kind, note.Id, Other, "Before");
        var yours = new Yours([], [], [], [], new GetAgainCounts(0, 0, 0), [], [], await Get<INameNoteRepository>().GetAsync(note.Id));
        var part = Render<YourNamePart>(p => p
            .Add(c => c.Yours, yours).Add(c => c.Name, "Hoya").Add(c => c.Genus, "Hoya").AddCascadingValue(Editor));
        part.Find(".your-edit").Click();
        part.WaitForAssertion(() => part.Find("textarea"));
        return (note.Id, part);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("textarea").Input(text);

    protected override void Save(IRenderedComponent<IComponent> page) => page.Find(".your-actions .btn-primary").Click();

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_first_note_asks_only_when_one_was_removed_after_the_writing_began(bool meanwhile)
    {
        var key = NameNoteService.KeyOf(NameLevel.Genus, "Hoya", null, null)!;
        var id = NameNote.IdFor(NameLevel.Genus, key);
        if (!meanwhile)
            await WriteAndRemoveAsync();
        var page = Render<YourNamePart>(p => p
            .Add(c => c.Yours, new Yours([], [], [], [], new GetAgainCounts(0, 0, 0), [], [], null))
            .Add(c => c.Name, "Hoya").Add(c => c.Genus, "Hoya").AddCascadingValue(Editor));
        page.Find("button.btn-outline-primary").Click();
        page.WaitForElement("textarea").Input("Typed");
        if (meanwhile)
            await WriteAndRemoveAsync();

        Save(page);

        if (meanwhile)
        {
            page.WaitForElement(".newer-version");
            Assert.NotNull(Stored.Record(Kind, id)["deletedAt"]);
            Assert.Equal("Typed", page.Find("textarea").GetAttribute("value"));
        }
        else
        {
            page.WaitForAssertion(() => Assert.Null(Stored.Record(Kind, id)["deletedAt"]));
            Assert.Equal("Typed", Stored.Text(Kind, id, "text"));
        }

        async Task WriteAndRemoveAsync()
        {
            await SeedAsync(Get<INameNoteRepository>(), new NameNote { Id = id, Level = NameLevel.Genus, Key = key, Text = "Before" });
            Stored.DeleteElsewhere(Kind, id);
        }
    }
}

/// <summary>The checklist saves what is typed as the field is left, so typing and saving are one step.</summary>
public class KeepNewerTreatmentChecklistTests : KeepNewerFormTests<PestTreatment>
{
    private string typing = "";

    protected override RecordKind<PestTreatment> Kind => RecordKinds.PestTreatments;
    protected override string Mine => "notes";
    protected override string Other => "what";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var plant = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Fig" });
        var pestCase = await SeedAsync(Get<IPestCaseRepository>(),
            new PestCase { StartedOn = Today.AddDays(-5), Scope = PestScope.PickedPlants, PlantIds = [plant.Id] });
        var treatment = await SeedAsync(Get<IPestTreatmentRepository>(),
            new PestTreatment { CaseId = pestCase.Id, OccurredOn = Today, What = "Before", Notes = "Before" });
        var page = Render<TreatmentChecklistPage>(p => p
            .Add(x => x.CaseId, pestCase.Id).Add(x => x.TreatmentId, treatment.Id).AddCascadingValue(Editor));
        page.WaitForAssertion(() => page.Find("#round-notes"));
        return (treatment.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => typing = text;

    protected override void Save(IRenderedComponent<IComponent> page)
    {
        if (page.FindAll(".newer-version").Count > 0)
            Button(page, "Save").Click();
        else
            page.Find("#round-notes").Change(typing);
    }

    [Fact]
    public async Task A_tick_keeps_what_was_ticked_and_written_elsewhere()
    {
        var (id, page) = await OpenFormAsync();
        var other = Guid.NewGuid().ToString();
        Stored.ChangeElsewhere(Kind, id, "treatedPlantIds", new JsonArray(other));
        Stored.ChangeElsewhere(Kind, id, "notes", "From the other device");

        page.Find(".tick-row").Click();

        page.WaitForAssertion(() => Assert.Equal(2, Stored.Record(Kind, id)["treatedPlantIds"]!.AsArray().Count));
        Assert.Contains(other, Stored.Text(Kind, id, "treatedPlantIds"));
        Assert.Equal("From the other device", Stored.Text(Kind, id, "notes"));
    }

    [Fact]
    public async Task Nothing_is_written_on_a_case_that_was_deleted_with_its_treatments()
    {
        var (id, page) = await OpenFormAsync();
        var caseId = Guid.Parse(Stored.Text(Kind, id, "caseId")!);
        Stored.DeleteElsewhere(RecordKinds.PestCases, caseId);
        Stored.DeleteElsewhere(Kind, id);
        const string gone = "That case doesn't exist or was deleted.";

        page.Find("#round-notes").Change("Typed");
        page.WaitForAssertion(() => Assert.Contains(gone, page.Find("[role=alert]").TextContent));
        page.Find(".tick-row").Click();
        page.WaitForAssertion(() => Assert.Contains(gone, page.Find("[role=alert]").TextContent));

        Assert.Empty(page.FindAll(".newer-version"));
        Assert.NotNull(Stored.Record(Kind, id)["deletedAt"]);
        Assert.Equal("Before", Stored.Text(Kind, id, "notes"));
    }

    [Fact]
    public async Task A_new_round_is_not_started_on_a_case_that_was_deleted()
    {
        var plant = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Fig" });
        var pestCase = await SeedAsync(Get<IPestCaseRepository>(),
            new PestCase { StartedOn = Today.AddDays(-5), Scope = PestScope.PickedPlants, PlantIds = [plant.Id] });
        var page = Render<TreatmentChecklistPage>(p => p.Add(x => x.CaseId, pestCase.Id).AddCascadingValue(Editor));
        page.WaitForAssertion(() => page.Find(".tick-row"));
        Stored.DeleteElsewhere(RecordKinds.PestCases, pestCase.Id);

        page.Find(".tick-row").Click();

        page.WaitForAssertion(() => page.Find("[role=alert]"));
        Assert.Empty(await Get<IPestTreatmentRepository>().GetAllAsync());
    }

    [Fact]
    public async Task What_was_typed_first_is_saved_with_the_next_when_the_first_save_failed()
    {
        var (id, page) = await OpenFormAsync();
        Stored.FailNextWriteOf(Kind);
        page.Find("#round-notes").Change("Typed");
        page.WaitForAssertion(() => page.Find("[role=alert]"));

        page.Find("#round-what").Change("Typed too");

        page.WaitForAssertion(() => Assert.Equal("Typed too", Stored.Text(Kind, id, "what")));
        Assert.Equal("Typed", Stored.Text(Kind, id, "notes"));
    }

    [Fact]
    public async Task A_tick_does_not_bring_a_deleted_treatment_back()
    {
        var (id, page) = await OpenFormAsync();
        Stored.DeleteElsewhere(Kind, id);

        page.Find(".tick-row").Click();

        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".tick-row")));
        Assert.NotNull(Stored.Record(Kind, id)["deletedAt"]);
    }
}

public class KeepNewerBreedingButtonTests : KeepNewerTestSupport
{
    private static readonly RecordKind<Cross> Crosses = RecordKinds.Crosses;
    private static readonly RecordKind<SeedLot> Lots = RecordKinds.SeedLots;

    private async Task<(Guid, IRenderedComponent<CrossPage>)> OpenCrossAsync()
    {
        var cross = await SeedAsync(Get<ICrossRepository>(),
            new Cross { Name = "Before", PodParentName = "One", PollenParentName = "Two", PollinatedOn = Today });
        var page = Render<CrossPage>(p => p.Add(x => x.Id, cross.Id).AddCascadingValue(Editor));
        page.WaitForAssertion(() => page.Find(".cross-actions"));
        return (cross.Id, page);
    }

    private async Task<(Guid, IRenderedComponent<SeedLotPage>)> OpenLotAsync()
    {
        var lot = await SeedAsync(Get<ISeedLotRepository>(), new SeedLot { Genus = "Monstera", CollectedOn = Today });
        var page = Render<SeedLotPage>(p => p.Add(x => x.Id, lot.Id).AddCascadingValue(Editor));
        page.WaitForAssertion(() => Button(page, "Mark as used up"));
        return (lot.Id, page);
    }

    [Fact]
    public async Task How_a_cross_went_keeps_a_note_written_elsewhere()
    {
        var (id, page) = await OpenCrossAsync();
        Stored.ChangeElsewhere(Crosses, id, "note", "From the other device");

        page.Find(".cross-actions .btn-primary").Click();

        page.WaitForAssertion(() => Assert.Equal("Took", Stored.Text(Crosses, id, "outcome")));
        Assert.Equal("From the other device", Stored.Text(Crosses, id, "note"));
    }

    [Fact]
    public async Task How_a_cross_went_does_not_bring_a_deleted_one_back()
    {
        var (id, page) = await OpenCrossAsync();
        Stored.DeleteElsewhere(Crosses, id);

        page.Find(".cross-actions .btn-primary").Click();

        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".cross-actions")));
        Assert.NotNull(Stored.Record(Crosses, id)["deletedAt"]);
    }

    [Fact]
    public async Task Used_up_keeps_a_note_written_elsewhere()
    {
        var (id, page) = await OpenLotAsync();
        Stored.ChangeElsewhere(Lots, id, "note", "From the other device");

        Button(page, "Mark as used up").Click();

        page.WaitForAssertion(() => Assert.NotNull(Stored.Text(Lots, id, "usedUpOn")));
        Assert.Equal("From the other device", Stored.Text(Lots, id, "note"));
    }

    [Fact]
    public async Task Used_up_does_not_bring_a_deleted_lot_back()
    {
        var (id, page) = await OpenLotAsync();
        Stored.DeleteElsewhere(Lots, id);

        Button(page, "Mark as used up").Click();

        page.WaitForAssertion(() => Assert.DoesNotContain("Mark as used up", page.Markup));
        Assert.NotNull(Stored.Record(Lots, id)["deletedAt"]);
    }
}

public class KeepNewerProblemDiedTests : KeepNewerTestSupport
{
    private static readonly RecordKind<Plant> Kind = RecordKinds.Plants;

    private async Task<(Guid, IRenderedComponent<ProblemPage>)> OpenAsync()
    {
        var plant = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Fig", Notes = "Before" });
        var problem = await SeedAsync(Get<IProblemRepository>(),
            new Problem { SubjectType = SubjectType.Plant, SubjectId = plant.Id, StartedOn = Today.AddDays(-3), Signs = [nameof(ProblemSign.YellowLeaves)] });
        var page = Render<ProblemPage>(p => p.Add(x => x.Id, problem.Id).AddCascadingValue(Editor));
        page.WaitForAssertion(() => Button(page, "It's over"));
        Button(page, "It's over").Click();
        page.WaitForAssertion(() => page.Find(".sheet-action.danger"));
        page.Find(".sheet-action.danger").Click();
        page.WaitForAssertion(() => page.Find("#problem-cause"));
        page.Find("#problem-cause").Change("Typed");
        return (plant.Id, page);
    }

    [Fact]
    public async Task It_died_keeps_what_was_written_elsewhere()
    {
        var (id, page) = await OpenAsync();
        Stored.ChangeElsewhere(Kind, id, "notes", "From the other device");

        page.Find(".sheet .btn-danger").Click();

        page.WaitForAssertion(() => Assert.Equal("Typed", Stored.Text(Kind, id, "causeOfDeath")));
        Assert.Equal("Died", Stored.Text(Kind, id, "status"));
        Assert.Equal("From the other device", Stored.Text(Kind, id, "notes"));
    }

    [Fact]
    public async Task What_it_died_of_is_still_there_when_the_plant_is_deleted_elsewhere_and_the_page_loads_again()
    {
        var (id, page) = await OpenAsync();
        Stored.DeleteElsewhere(Kind, id);
        await page.InvokeAsync(Get<SyncRunner>().NotifyChanged);

        page.Find(".sheet .btn-danger").Click();
        page.WaitForAssertion(() => page.Find(".newer-version"));
        page.Find(".newer-version .btn-outline-primary").Click();

        page.WaitForAssertion(() => Assert.Null(Stored.Record(Kind, id)["deletedAt"]));
        Assert.Equal("Typed", Stored.Text(Kind, id, "causeOfDeath"));
    }

    [Fact]
    public async Task It_died_leaves_a_plant_deleted_elsewhere_deleted_until_it_is_brought_back()
    {
        var (id, page) = await OpenAsync();
        Stored.DeleteElsewhere(Kind, id);

        page.Find(".sheet .btn-danger").Click();

        page.WaitForAssertion(() => page.Find(".newer-version"));
        Assert.NotNull(Stored.Record(Kind, id)["deletedAt"]);

        page.Find(".newer-version .btn-outline-primary").Click();

        page.WaitForAssertion(() => Assert.Null(Stored.Record(Kind, id)["deletedAt"]));
        Assert.Equal("Typed", Stored.Text(Kind, id, "causeOfDeath"));
    }
}
