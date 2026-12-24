using System.Globalization;
using System.Text.Json;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Problems;
using Stikling.Core.Propagations;
using Stikling.Core.Text;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Growth_curves_follow_live_entries_and_the_local_day() => GrowthCurvePageExamples.Run();

    private static class GrowthCurvePageExamples
    {
        private static readonly DateTimeOffset Start = new(2026, 2, 1, 21, 0, 0, TimeSpan.Zero);

        public static async Task Run()
        {
            var cases = new List<Case>();
            var clock = new FixedTime(Start, TimeSpan.FromHours(2));
            var plant = Id(101);
            var batch = Id(102);
            var other = Id(103);
            var kinds = new FakeOwnMeasureKindRepository();
            var measures = new FakeMeasurementRepository();
            var history = new FakeTimelineRepository();
            var raw = new List<JsonElement>();
            var logs = new List<CareLog>();
            var treatments = new List<PestTreatment>();

            void Entry(int n, Guid subject, int hours, string kind = "Note", string? text = null,
                bool deleted = false, int? pest = null, bool creation = false)
            {
                history.Entries.Add(new() { Id = Id(n), SubjectId = subject,
                    SubjectType = subject == batch ? SubjectType.Propagation : SubjectType.Plant,
                    OccurredAt = Start.AddHours(hours), CreatedAt = Start.AddHours(hours),
                    Kind = Enum.Parse<TimelineKind>(kind), Text = text, PestTreatmentId = pest is { } p ? Id(p) : null,
                    RelatedType = creation ? SubjectType.Propagation : null,
                    DeletedAt = deleted ? Start : null });
            }

            void Measure(int n, Guid subject, int entry, int hours, object? kind, object number,
                int? own = null, string? name = null, bool length = false, int updated = 0, int created = 0,
                bool deleted = false, bool mixed = false)
            {
                var body = new Dictionary<string, object?> { ["id"] = Id(n), ["subjectId"] = subject, ["entryId"] = Id(entry),
                    ["measuredAt"] = Start.AddHours(hours), ["kind"] = kind, ["value"] = number,
                    ["ownKindId"] = own is { } k ? Id(k) : null, ["ownKindName"] = name, ["ownKindIsLength"] = length,
                    ["updatedAt"] = Start.AddHours(updated), ["createdAt"] = Start.AddHours(created),
                    ["deletedAt"] = deleted ? Start : null };
                if (mixed) { body["value"] = 99; body["VALUE"] = number; body["SUBJECTID"] = subject.ToString().ToUpperInvariant(); }
                var row = Json(body);
                raw.Add(row);
                measures.Measurements.Add(Id(n), Read<Measurement>(row));
            }

            Entry(201,batch,-1); Entry(202,batch,1); Entry(203,batch,26); Entry(204,plant,24);
            Entry(205,plant,25); Entry(206,plant,50); Entry(207,plant,50); Entry(208,plant,30,deleted:true);
            Entry(209,other,50); Entry(210,plant,25,"Created",creation:true);
            Entry(211,plant,24,"Created",creation:true); // The earlier creation supplies the inclusive cut-off.
            Entry(212,plant,25,"Change","First line\n  Repotted into a larger pot");
            Entry(213,plant,26,"Change","Repotted in a pot"); Entry(214,plant,26,"Note","Repotted");
            Entry(215,plant,27,"Change"," Note\nMoved from Side to Window "); Entry(216,plant,27,"Change","moved to Patio");
            Entry(217,plant,50,"Change",pest:601); Entry(218,plant,51,"Note",pest:601);
            Entry(219,other,26,"Change","Moved to Hall"); Entry(220,plant,48,"Change","Moved to Patio",deleted:true);

            Measure(301,batch,201,-1,"Height",2); Measure(302,batch,202,1,"Height","+.50");
            Measure(303,batch,203,26,"Height",4); Measure(304,plant,204,24,"Height",8);
            Measure(305,plant,204,24,"Height",10,updated:1); Measure(306,plant,204,24,"Height",66,updated:1);
            Measure(307,plant,205,25,"Height",12,created:4); Measure(308,plant,206,25,"Height",11,created:3);
            Measure(309,plant,207,50,"Height","025.40",mixed:true);
            Measure(310,plant,208,15,"Height",88); Measure(311,plant,209,50,"Height",90);
            Measure(312,other,204,50,"Height",91); Measure(313,plant,299,50,"Height",92);
            Measure(314,plant,207,50,"Height",93,updated:2,deleted:true);
            foreach (var i in Enumerable.Range(0,3))
            {
                Measure(320+i,plant,204+i,24+i,"0, Width",4+i); // An enum list with a number is not a name.
                Measure(330+i,plant,204+i,24+i,"2",3);
                Measure(340+i,plant,204+i,24+i,null,5+i,401,"Old",true);
                Measure(350+i,plant,204+i,24+i,null,7+i,402,i == 2 ? "Åle" : "Old",i == 2);
                Measure(360+i,plant,204+i,24+i,null,10+i,403,"Old",true);
                Measure(410+i,plant,204+i,24+i,null,12+i,404,"Kept name",true); // Its removed kind has no name left
                Measure(370+i,plant,204+i,24+i,1,1);
                Measure(380+i,plant,204+i,24+i,"RootLength",2.5m);
            }
            Measure(393,plant,204,24,"Width",100); Measure(394,plant,205,25,"Width",100);
            foreach (var (n,name,deleted) in new[] { (401,"Zulu",false), (402,"No longer shown",true), (403,"Aal",false), (404," ",true) })
                kinds.Kinds[Id(n)] = new() { Id=Id(n), Name=name, IsLength=false, DeletedAt=deleted?Start:null };

            foreach (var (n,s,day,k,dead) in new[] {
                (501,plant,2,CareKind.Repotted,false), (502,plant,3,CareKind.Repotted,false), (503,plant,3,CareKind.Fertilised,false),
                (504,plant,1,CareKind.Fertilised,false), (505,plant,4,CareKind.Fertilised,false), (506,other,2,CareKind.Repotted,false),
                (507,plant,2,CareKind.Fertilised,true), (508,plant,2,CareKind.Watered,false), (509,plant,9,CareKind.Fertilised,false) })
                logs.Add(new() { Id=Id(n), PlantId=s, OccurredOn=new DateOnly(2026,2,day), Kind=k, DeletedAt=dead?Start:null });
            foreach (var (n,s,k,dead) in new[] { (601,plant,PestTreatmentKind.Treated,false), (602,plant,PestTreatmentKind.Checked,false),
                (603,other,PestTreatmentKind.Treated,false), (604,plant,PestTreatmentKind.Treated,true), (605,plant,PestTreatmentKind.Treated,false) })
                treatments.Add(new() { Id=Id(n), PlantId=s, OccurredOn=new DateOnly(2026,2,3), Kind=k, DeletedAt=dead?Start:null });

            var service = new MeasurementService(measures,kinds,history,clock);
            var results = new List<object>();
            var pot = new Plant {Id=plant, FromPropagationId=batch, CreatedAt=Start};
            var pEntries=await history.GetForAsync(plant);
            var until=CarriedPhotos.PotUpDay(pot,pEntries,clock);
            foreach (var language in new[]{"en-GB","da-DK"})
            {
                CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                foreach(var (subject,previous,cut) in new (Guid,Guid?,DateOnly?)[]{(plant,batch,until),(plant,null,null),(batch,null,null),(other,null,null)})
                {
                    var curves=await service.CurvesForAsync(subject,previous,cut);
                    var events=subject==batch ? [] : CurveEvents.Of(subject,logs,await history.GetForAsync(subject),treatments,clock.LocalDay);
                    results.Add(new {subject,previous,cut,language, curves=curves.Select(c=>new {kind=c.Kind?.ToString(),
                        c.OwnKindId,c.Name,c.IsLength,points=c.Points.Select(p=>new{p.Day,p.Value,p.EntryId})}).ToList(), events});
                }
            }
            cases.Add(new("Load subjects with an inclusive carry-over, merged measurements and linked plant events.",
                new{plant,batch,other,measurements=raw,ownMeasureKinds=kinds.Kinds.Values,timeline=history.Entries,careLogs=logs,pestTreatments=treatments},results));

            foreach (var language in new[]{"en-GB","da-DK"})
            {
                CultureInfo.CurrentCulture=CultureInfo.CurrentUICulture=CultureInfo.GetCultureInfo(language);
                foreach(var inches in new[]{false,true})
                {
                    using var unit=Lengths.Scope(inches?LengthUnit.Inches:LengthUnit.Centimetres);
                    foreach(var (length,value) in new (bool,decimal)[]{(true,2.54m),(true,0.3683m),(true,12.5m),
                            (true,0.1143m),(false,0m),(false,6m),(false,1.25m),(false,-1.25m),
                            (true,-2.54m),(true,123456789012345m),(true,0.114300000000000000001m)})
                    {
                        cases.Add(new($"Display {value.ToString(CultureInfo.InvariantCulture)} with length {length} in {language} and inches {inches}.",
                            new {length,value,language,inches}, MeasureText.Value(length,value)));
                    }
                }
            }
            Check("growth-curve-page.json","The measurements and history of a plant or propagation and the values as shown in each unit.",cases);
        }
    }
}
