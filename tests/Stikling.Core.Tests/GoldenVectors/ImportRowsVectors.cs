using Stikling.Core.Care;
using Stikling.Core.Fields;
using Stikling.Core.Import;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;
using Stikling.Core.Propagations;
using System.Globalization;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Import_rows_read_spreadsheets_and_check_a_second_import() => ImportRowExamples.Run();

    private static class ImportRowExamples
    {
        public static async Task Run()
        {
            var today = new DateOnly(2026, 10, 14);
            var time = new FixedTime(new DateTimeOffset(2026, 10, 14, 12, 0, 0, TimeSpan.Zero));
            var cases = new List<Case>();
            foreach (var (csv, headers) in new (string,bool)[] {
                ("Navn;Pris;Pris;Noter\r\nRose;1.234,50;dkk;\"første\nanden\"\r\n\r\nMynte;12,50;;'@tekst", true),
                ("A\tB\tC\n,;,;\tX\tY\nD\t\"med \"\"citat\"\"\"\t",false),
                ("#;Kaldenavn;Mor;Dato;Metode\nA01;Test;Mor;3. maj 2024;stikling",true),
                ("Navn\nÉn\nTo",true), ("",true), ("; ;\nA;B;C\n\nD;E",false),
                ("\"Name, once\";dato\rnavn;2024-06-02",true) })
            {
                var sheet = SheetReader.Read(csv,headers);
                cases.Add(new("Read sheet " + cases.Count, new { kind="sheet", csv,headers },
                    new { sheet.Headings, sheet.Rows, rowNumbers=sheet.Rows.Select((_,i)=>sheet.RowNumber(i)).ToArray(),
                        delimiter=sheet.Separator?.ToString(),
                        plant=ImportFields.Guess(sheet.Headings).Select(x=>x.ToString()).ToArray(),
                        propagation=PropagationImportFields.Guess(sheet.Headings).Select(x=>x.ToString()).ToArray() }));
            }
            foreach (var value in new[]{"3. maj 2024","2024-02","31/02/2024","03/04/24","2024","April 3rd 2024","2024-02-29 12:00",
                "€1.234,50","1,234.50","kr 0004","−12,50","1 200,50","79228162514264337593543950335","79228162514264337593543950336"})
            {
                cases.Add(new("Read value " + value,new { kind="value", value },
                    new { dayFirst=ImportValues.ReadDate(value,DateOrder.DayFirst,today)?.ToString(),
                        monthFirst=ImportValues.ReadDate(value,DateOrder.MonthFirst,today)?.ToString(),
                        price=ImportValues.ReadPrice(value)?.ToString("G29",System.Globalization.CultureInfo.InvariantCulture) }));
            }
            {
                const string csv="Kaldenavn;Acquired;Notes\nSynthetic A;2024-01;Første\nSynthetic B;;Anden";
                var sheet=SheetReader.Read(csv);
                var fields=ImportFields.Guess(sheet.Headings);
                var plants=new FakePlantRepository();
                var logs=new FakeCareLogRepository();
                var timeline=new FakeTimelineRepository();
                var service = new SpreadsheetImportService(new PlantService(plants,timeline,time),
                    new CareService(logs,timeline,plants,new FakeFeedRepository(),new FakeProductRepository(),new FakeOwnCareKindRepository(),time),
                    new RoomService(new FakePlaceRepository(),plants,new FakePropagationRepository()),
                    new OwnFieldService(new FakeOwnFieldRepository(),plants),plants,logs,time);
                var before=SpreadsheetImport.Preview(sheet,fields,DateOrder.DayFirst,PlantDictionary.Empty,[],today);
                var saved=await service.ImportAsync(before.Where(r=>r.TickedByDefault).ToList(), x=>x.ToString());
                var after=SpreadsheetImport.Preview(sheet,fields,DateOrder.DayFirst,PlantDictionary.Empty,plants.Plants.Values.ToList(),today);
                await service.UndoAsync(saved);
                var undone=SpreadsheetImport.Preview(sheet,fields,DateOrder.DayFirst,PlantDictionary.Empty,
                    plants.Plants.Values.Where(p=>!p.IsDeleted).ToList(),today);
                cases.Add(new("Check a second plant import after a real save",new {kind="save",csv},
                    new {first=before.Count(r=>r.TickedByDefault),added=saved.Added,second=after.Count(r=>r.TickedByDefault),
                        afterUndo=undone.Count(r=>r.TickedByDefault)}));
            }
            {
                const string csv="Kaldenavn;Started;Method;Medium;How many\nSynthetic A;2024-01-03;frø;vand;3\nSynthetic B;;stikling;bark;1";
                var sheet=SheetReader.Read(csv);
                var fields=PropagationImportFields.Guess(sheet.Headings);
                var plants=new FakePlantRepository();
                var batches=new FakePropagationRepository();
                var service = new PropagationImportService(
                    new PropagationService(batches,plants,new FakeTimelineRepository(),new FakePropagationCareLogRepository(),
                        new FakeCareLogRepository(),new FakePhotoRepository(),time),
                    new RoomService(new FakePlaceRepository(),plants,batches),time);
                var rows=PropagationImport.Preview(sheet,fields,DateOrder.DayFirst,PlantDictionary.Empty,[],[],today);
                var saved=await service.ImportAsync(rows.Where(r=>r.TickedByDefault).ToList(), x=>x.ToString());
                var second=PropagationImport.Preview(sheet,fields,DateOrder.DayFirst,PlantDictionary.Empty,[],batches.Propagations.Values.ToList(),today);
                await service.UndoAsync(saved);
                var undone=PropagationImport.Preview(sheet,fields,DateOrder.DayFirst,PlantDictionary.Empty,[],
                    batches.Propagations.Values.Where(p=>!p.IsDeleted).ToList(),today);
                cases.Add(new("Check a second batch import after a real save",new {kind="batchSave",csv},
                    new {first=rows.Count(r=>r.TickedByDefault),added=saved.Added,second=second.Count(r=>r.TickedByDefault),
                        afterUndo=undone.Count(r=>r.TickedByDefault)}));
            }
            foreach (var csv in new[]{"Genus;Species;Cultivar;Name;Nickname;Notes\nSynthetic;alba;Blue;Another;Pot;Intro",
                "Nickname;Date;Price;Count;Last watered;Notes\nFirst;2024-06;1.234,50;1;3. maj 2024;Note\n;2200-01-01;−3;0;2024;",
                "Nickname;Medium;Source;Raised;Status;Potted with;#\nHerb;vand;Shelf;stikling;solgt;Pot A;12-ab\nNew;bogus;;;oops;;wrong",
                "Genus;Species;Name sure;Locality or code\nTest;alba;sp;B01\n;;?;"})
            {
                var sheet=SheetReader.Read(csv);
                var rows=SpreadsheetImport.Preview(sheet,ImportFields.Guess(sheet.Headings),DateOrder.DayFirst,PlantDictionary.Empty,[],today);
                cases.Add(new("Plant row validation " + cases.Count,new {kind="plantRows",csv},new { rows=rows.Select(r=>new {
                    r.Line, display=r.Draft.DisplayName,notes=r.Draft.Notes,ready=r.TickedByDefault,problemCount=r.Problems.Count,
                    care=r.Care.Select(c=>c.Kind.ToString()+":"+c.On.ToString("yyyy-MM-dd",CultureInfo.InvariantCulture)) }) }));
            }
            foreach(var csv in new[]{"Nickname;Started;Method;Medium;How many;Parent;Notes\nGreen;2024-04-04;blad;mos;3;Absent;Intro",
                "Kaldenavn;Dato;Metode;Antal;Moder\nA;31/02/2024;bogus;0;Lost\n;2024;frø;1;",
                "Genus;Species;Name sure;Locality or code\nTest;alba;sp;B01\n;;?;"})
            {
                var sheet=SheetReader.Read(csv);
                var rows=PropagationImport.Preview(sheet,PropagationImportFields.Guess(sheet.Headings),DateOrder.DayFirst,PlantDictionary.Empty,[],[],today);
                cases.Add(new("Propagation row validation " + cases.Count,new {kind="batchRows",csv},new {rows=rows.Select(r=>new {
                    r.Line,display=r.Draft.DisplayName,notes=r.Draft.Notes,ready=r.TickedByDefault,problemCount=r.Problems.Count,
                    parent=r.Parent.ToString(), day=r.Draft.StartedOn.ToString("yyyy-MM-dd",CultureInfo.InvariantCulture) }) }));
            }
            // Every cell is wrong and has its own text, so the order of the problems can be read back from them
            foreach (var (batch,csv) in new[] {
                (false,"Last repotted;Last fed;Last watered;Count;Price;Status;Medium;Raised;Origin;Acquired;#;Name sure;Nickname\nqm;ql;qk;qj;qi;qh;qg;qf;qe;qd;q c!;qb;Green"),
                (true,"How many;Medium;Method;Started;Name sure;Nickname\nqe;qd;qc;qb;qa;Green") })
            {
                var sheet=SheetReader.Read(csv);
                var bad=sheet.Rows[0].Take(sheet.Rows[0].Count-1).ToArray();
                var problems=batch
                    ? PropagationImport.Preview(sheet,PropagationImportFields.Guess(sheet.Headings),DateOrder.DayFirst,PlantDictionary.Empty,[],[],today)[0].Problems
                    : SpreadsheetImport.Preview(sheet,ImportFields.Guess(sheet.Headings),DateOrder.DayFirst,PlantDictionary.Empty,[],today)[0].Problems;
                Assert.Equal(bad.Length,problems.Count);
                cases.Add(new((batch?"Batch":"Plant")+" problems are listed in one order",new {kind="problemOrder",batch,csv},
                    new {values=problems.Select(p=>bad.Single(value=>p.Contains(value,StringComparison.Ordinal))).ToArray()}));
            }
            {
                // Only a cell that is an http or https address makes a link field
                const string csv="Nickname;Page one;Page two;Page three;Page four\nA;www.shop.dk;https://example.com/a b;HTTP://x.dk;https://a.dk\nB;etsy.com/x;https://example.com;http://y.dk?q=1;www.b.dk";
                var sheet=SheetReader.Read(csv);
                var guess=ImportFields.Guess(sheet,[],DateOrder.DayFirst,today);
                cases.Add(new("Suggest link fields",new {kind="linkColumns",csv},
                    new {fields=guess.Targets.Where(t=>t is not null).Select(t=>new {t!.Name,kind=t.Kind.ToString(),t.IsLink}).ToArray()}));
            }
            Check("import-rows.json","Read sheets, recognise both sets of columns and avoid importing the same plants again.", cases);
        }
    }
}
