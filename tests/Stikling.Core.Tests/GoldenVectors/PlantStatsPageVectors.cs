using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Year;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Plant_stats_pages_follow_the_counts_from_core() =>
        Check("plant-stats-page.json", "Read the two pages in UTC using only the listed synthetic records.", StatsPageExamples.Cases());

    private static class StatsPageExamples
    {
        private static Guid Id(int n) => Guid.Parse($"00000000-0000-0000-0000-{n:d12}");
        private sealed class UtcClock : TimeProvider { public override TimeZoneInfo LocalTimeZone => TimeZoneInfo.Utc; }
        private static object Figures<T>(PropagationResult<T> r) =>
            new { r.Batches, r.Succeeded, r.Failed, r.Growing, days = r.DaysToRoot };

        public static List<Case> Cases()
        {
            var day = new DateOnly(2024, 1, 1);
            var results = new List<Case>();
            foreach (var n in new[]{0,1,2,3,4,5,6,9,16})
            {
                var props = Enumerable.Range(1,n).Select(i => Json(new {
                    id=Id(i),type=i%3 == 0 ? "sEEd" : "Cutting",medium=i%2==0 ? "Soil":"Water",
                    stage=i%3==0 ? "Rooted":"Rooting",InitialCount=(i+2).ToString(System.Globalization.CultureInfo.InvariantCulture),
                    failedCount=i%3,pottedUpCount=i%2,genus=i%3==0?"Aloe":"Hoya",rootingAids=i%4==0?new[]{"Cinnamon"}:Array.Empty<string>(),
                    driedForHours=i%3==0?24:i%3,startedOn=day.AddDays(i),rootedOn=i%3==0?(DateOnly?)day.AddDays(14+i):null,
                    deletedAt=i==10?"2024-01-10T00:00:00Z":null
                })).ToList();
                var plants = Enumerable.Range(1,n).Select(i=>Json(new { id=Id(100+i),nickname=$"Plant {i}",
                    acquiredOn="2024",origin=i%2==0?"Gift":"Purchased",status=i==4?"Died":"Active",
                    statusSince=i==4?"2024-04-04":null,livesElsewhere=i==7 })).ToList();
                if (n == 1)
                    plants.Add(Json(new { id=Id(200), nickname="Fern", acquiredOn="2023", status="Died", updatedAt="2025-01-01T00:01:00Z" }));
                var photos = Enumerable.Range(1,n).SelectMany(i=>Enumerable.Range(0,i%5+1).Select(j=>Json(new {
                    id=Id(500+10*i+j),subjectId=Id(100+i),subjectType="Plant",
                    takenAt=new DateTimeOffset(2024,1,1,0,0,0,TimeSpan.Zero).AddDays(40*j+i),isReference=i==5
                }))).ToList();
                var logs=Enumerable.Range(1,n).Select(i=>Json(new {id=Id(1000+i),propagationId=Id(i),kind="ChangedWater",
                    occurredOn=day.AddDays(i+i%9+1)})).ToList();
                var entries=Enumerable.Range(1,n).Select(i=>Json(new {id=Id(2000+i),subjectId=Id(i),subjectType="Propagation",
                    kind="Change",text="2 failed: rotted",failReason="Rotted",occurredAt="2024-01-11T00:00:00Z"})).ToList();
                var p = props.Select(Read<Propagation>).ToList();
                var plant = plants.Select(Read<Plant>).ToList();var photo=photos.Select(Read<Photo>).ToList();
                var care=logs.Select(Read<PropagationCareLog>).ToList();var events=entries.Select(Read<TimelineEntry>).ToList();
                var grouped=events.GroupBy(x=>x.SubjectId).ToDictionary(g=>g.Key,g=>(IReadOnlyList<TimelineEntry>)g.ToList());
                var loss=FailureResults.Overall(p,grouped,new UtcClock());
                var overall=PropagationResults.Overall(p);
                var y=PlantYear.For(2024,plant,p,photo,[],day,m=>DateOnly.FromDateTime(m.UtcDateTime),"Died");
                var cards=YearCards.For(y,e=>e.ToString(),photo,m=>DateOnly.FromDateTime(m.UtcDateTime));
                results.Add(new Case($"Mixed collection of {n}",new { props,plants,photos,logs,entries },
                    new { overall=overall is null ? null : Figures(overall),
                        byMedium=PropagationResults.ByMedium(p).Select(x=>new {code=(int)x.Key,row=Figures(x)}),
                        byType=PropagationResults.ByType(p).Select(x=>new {code=(int)x.Key,row=Figures(x)}),
                        aids=PropagationResults.ByRootingAid(p).Select(x=>new {code=(int)x.Aid,yes=Figures(x.With),no=Figures(x.Without)}),
                        drying=PropagationResults.ByDrying(p).Select(x=>Figures(x.Result)),
                        water=PropagationResults.ByWaterChanges(p,care).Select(x=>Figures(x.Result)),
                        lost=loss?.Total, reasons=loss?.Reasons.Select(x=>new {reason=x.Reason?.ToString(),x.Units}),
                        across=FairComparison.AcrossMediums(p,new Places([])).Select(x=>x.ToString()),
                        y.Added.Count,y.Propagations,y.PhotosTaken,quickest=y.Quickest?.Propagation.Id,medium=y.Medium?.Medium.ToString(),
                        most=y.MostPhotographed?.Plant.Id,grown=y.Grown?.DaysApart,dead=y.Lost.Select(x=>x.Plant.Id),cards=cards.Select(x=>x.Id)
                    }));
            }
            return results;
        }
    }
}
