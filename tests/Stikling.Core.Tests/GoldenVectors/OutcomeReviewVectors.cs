using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.Propagations;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Propagation_review_checks_orphans_names_and_reminders()
    {
        var cases = new List<Case>();
        var world = new RoundWorld(RoundPerson, Enumerable.Range(151,50).Select(Id), Json(new {}));
        var repo = new FakePropagationRepository();
        var service = new PropagationService(repo,world.Plants,world.Timeline,new FakePropagationCareLogRepository(),
            world.CareLogs,new FakePhotoRepository(),world.Time);
        var key = Id(101);
        var entry = JsonNode.Parse(Json(new {id=Id(129),subjectType="Propagation",subjectId=key,kind="Change",occurredAt=RoundNow}).GetRawText())!.AsObject();
        foreach (var (field,value) in new (string,JsonNode?)[]{
            ("occurredAt",JsonValue.Create(RoundNow)),("occurredAt","not-a-date"),("occurredAt",null),
            ("updatedAt","bad"),("subjectId","not-an-id"),("kind","Impossible"),
            ("photoIds",JsonNode.Parse("""["bad"]""")),("edits",JsonNode.Parse("""[{"occurredAt":"bad"}]""")),
            ("lines",JsonNode.Parse("""[{"args":[{"number":"bad"}]}]"""))})
        {
            var raw=entry.DeepClone().AsObject();raw[field]=value;
            bool readable; bool deleted=false;
            try
            {
                var e=Read<TimelineEntry>(Json(raw));
                world.Timeline.Stored[e.Id]=e;
                await service.DeleteEntryAsync(e);
                readable=true; deleted=e.IsDeleted;
            }
            catch(JsonException) { readable=false; }
            cases.Add(new Case($"Orphan row {field} = {value?.ToJsonString() ?? "null"}",
                new{action="delete",record=raw},new{readable,deleted}));
        }
        foreach(var (language,genus,species,qualifier) in new (string,string?,string?,string?)[]{
            ("da-DK",null,null,"Unknown"),("en-US",null,null,"Unknown"),("en-US","İzmir",null,null),
            ("da-DK","ıBİ","SİGMA",null),("da-DK","HOYA","CARNOSA","Cf")})
        {
            var previous=CultureInfo.CurrentUICulture;
            try
            {
                CultureInfo.CurrentUICulture=CultureInfo.GetCultureInfo(language);
                var raw=Json(new{id=key,initialCount=3,startedOn=RoundDay.AddDays(-12),genus,species,nameQualifier=qualifier});
                var p=Read<Propagation>(raw);repo.Propagations[key]=p;
                await service.SplitOffAsync(p,1,PropagationStage.Started,newId:Id(150));
                var line=world.Timeline.Written.Last();
                cases.Add(new Case($"Split name {language} {genus ?? "unknown"}",new {action="split",record=raw,language},
                    new{text=line.GetProperty("text"),argument=line.GetProperty("lines")[0].GetProperty("args")[0].GetProperty("text")}));
            }
            finally { CultureInfo.CurrentUICulture=previous; }
        }
        foreach(var next in new string?[]{"2027-01","2027-02",null})
        {
            var later=JsonNode.Parse("""{"FLAGSINCE":"2026-12-01","FROM":"2027-01","future":{"keep":[1,2]}}""")!;
            var raw=Json(new {id=key,nickname="Cut",initialCount=3,startedOn=RoundDay.AddDays(-12),
                attention=new{reason="Old",since="2026-12-01"},attentionLater=later});
            var p=Read<Propagation>(raw);repo.Propagations[key]=p;
            LooseDate.TryParse(next,out var from);
            await service.SetAttentionAsync(p,"Fresh",from);
            cases.Add(new Case($"Reminder {(next ?? "cleared")}",new {action="reminder",record=raw,next},
                new {flagSince=p.AttentionLater?.FlagSince,from=p.AttentionLater?.From?.ToString(),reason=p.Attention!.Reason,
                    preserveRaw=p.AttentionLater?.FlagSince.ToString("yyyy-MM-dd")=="2026-12-01" && p.AttentionLater.From!.ToString()=="2027-01"}));
        }
        Check("propagation-outcome-review.json","Service results for reviewed orphan deletions, localized names and deferred reminders.",cases);
    }
}
