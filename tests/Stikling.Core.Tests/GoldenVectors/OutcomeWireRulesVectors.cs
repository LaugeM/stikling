using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Propagations;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    // Do not call Whole: the original spelling is the point of these service inputs.
    [Fact]
    public async Task Propagation_outcomes_respect_the_raw_web_values()
    {
        var cases = new List<Case>();
        var world = new RoundWorld(RoundPerson, [Id(151)], Json(new{}));
        var repo = new FakePropagationRepository();
        var service = new PropagationService(repo,world.Plants,world.Timeline,new FakePropagationCareLogRepository(),
            world.CareLogs,new FakePhotoRepository(),world.Time);
        var raw = JsonNode.Parse(Json(new {id=Id(101),nickname="Cut",initialCount=3,startedOn=RoundDay.AddDays(-12)}).GetRawText())!.AsObject();
        raw["INITIALCOUNT"]="8"; raw["pottedUpCOUNT"]="2"; raw["spareCount"]=4; raw["SPARECOUNT"]="5";
        foreach (var requested in new[]{5,12})
        {
            var p=Read<Propagation>(Json(raw)); repo.Propagations[p.Id]=p;
            await service.SetSpareAsync(p,requested);
            cases.Add(new Case($"A request for {requested} spares reads the last spelling.", new {record=raw,requested},new {spares=p.SpareCount}));
        }
        foreach (var creator in new[]{RoundPerson,Id(700)})
        {
            var note = new TimelineEntry{Id=Id(129),SubjectType=SubjectType.Propagation,SubjectId=Id(101),CreatedBy=creator,Kind=TimelineKind.Note,Text="water"};
            var allowed=HelperSync.MaySend("timeline",Json(note),new(RoundPerson,CollectionRole.Helper,false,false));
            if (allowed)
            {
                world.Timeline.Stored[note.Id]=note;
                await service.DeleteEntryAsync(note);
            }
            cases.Add(new Case(creator==RoundPerson ? "The helper owns this note." : "Another helper owns this note.",
                new {creator,person=RoundPerson},new {allowed,removed=note.IsDeleted}));
        }
        var body = Read<Propagation>(Json(raw)); body.FirstRootOn=body.StartedOn.AddDays(2);
        foreach (var value in new[]{"First root on day 2.0","First root on day 2e0","First root on day +2"})
        {
            var note=new TimelineEntry{Id=Id(129),SubjectType=SubjectType.Propagation,SubjectId=body.Id,Kind=TimelineKind.Change,Text=value};
            cases.Add(new Case("Legacy text: "+value,new {text=value},new {count=PropagationService.Undone(note,body).Count}));
        }
        foreach (var mm in new[]{"200.00000000000000000000000001","200.00000000000000000000000000"})
        {
            var copy=raw.DeepClone().AsObject();copy["cormSizeMm"]=mm;
            var p=Read<Propagation>(Json(copy));
            cases.Add(new Case("Validate corm size "+mm,new {size=mm},new {valid=p.Validate(RoundDay).Count==0}));
        }
        Check("propagation-outcome-wire.json","Wire spelling, allowed helper deletes, legacy milestones and decimal boundaries.",cases);
    }
}
