using System.Globalization;
using System.Text.Json;
using Stikling.Core.Labels;
using Stikling.Core.Models;
using Stikling.Core.Text;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Labels_match_the_options_content_and_links_in_Core() =>
        Check("labels-page.json", "Compare local label options, sizes, sticker choices, label text and scanned routes with Core, without printing or scanning.", LabelsPageExamples.Cases());

    private static class LabelsPageExamples
    {
        public static List<Case> Cases()
        {
            var cases = new List<Case>();
            var culture = CultureInfo.CurrentCulture;
            var ui = CultureInfo.CurrentUICulture;
            try
            {
                foreach (var language in new[] { "en-GB", "da-DK" })
                {
                    CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                    foreach (var style in Enum.GetValues<DateStyle>())
                    {
                        using var dates = TextCulture.ScopeStyle(style);
                        // Raw JSON is the stored spelling, not a reconstruction from the C# object.
                        var samples = new (bool plant,string extra)[]
                        {
                            (true, """ "NickName":"First","NICKNAME":" Shelf ","GENUS":"hoya","species":"CARNOSA","collectionNumber":" # 7A ","ACQUIREDON":"2024-09-11","pricePaid":"2.50" """),
                            (true, """ "nickname":"MONSTERA DELICIOSA","genus":"Monstera","species":"deliciosa","acquiredOn":"2024-05" """),
                            (true, """ "genus":"Hoya","species":"no","cultivar":"'Gold'","nameQualifier":"Sp","nameNote":" Shelf ","acquiredOn":"0003" """),
                            (true, """ "nameQualifier":"Unknown","acquiredOn":null """),
                            (false, """ "genus":"Philodendron","species":"Micans","nameQualifier":"Cf","nickname":"Small","collectionNumber":"11C","StartedOn":"2024-02-29" """),
                            (false, """ "nameQualifier":3,"startedOn":"0001-01-01" """),
                            (false, """ "nameQualifier":"Unknown" """),
                            (false, """ "nickname":"Second","Nickname":"Last","genus":"ıSİK","species":"SİCER","collectionNumber":"# 9İ","nameQualifier":"205" """),
                        };
                        var n = 0;
                        foreach (var (plant, extra) in samples)
                        {
                            var row = JsonDocument.Parse("{\"id\":\"" + Id(++n) + "\"," + extra + "}").RootElement.Clone();
                            var label = plant ? LabelContent.For(Read<Plant>(row)) : LabelContent.For(Read<Propagation>(row));
                            cases.Add(new($"Content {language} {style} {n}", new { action = "content", language, style, plant, row },
                                new { label.Number, label.Name, label.Botanical, label.DateLine }));
                        }
                    }
                }
            }
            finally
            {
                CultureInfo.CurrentCulture = culture;
                CultureInfo.CurrentUICulture = ui;
            }

            var inputs = new List<string?> { null, "bad json", """{"parts":null}""", """{"tab":"Tape","parts":{"date":true}}""",
                """{"tab":"Unknown","customWidthMm":29}""", """{"tab":12,"customWidthMm":29}""", """{"Tab":"Tape","type":"unknown"}""",
                """{"tab":"Tape","tapeMm":"18","customWidthMm":22}""", """{"parts":{"qr":1},"customWidthMm":20}""",
                """{"tab":"Sheet","paper":"Letter","layout":"Stickers","parts":{"number":false,"botanical":true,"qr":true}}""",
                """{"appSize":"custom","customWidthMm":1,"customLengthMm":500}""", """{"appSize":"custom","customWidthMm":10,"customLengthMm":25}""",
                """{"appSize":"unknown","tapeMm":15,"tapeLengthMm":99}""" };
            inputs.AddRange(LabelSettings.AppSizes.Select(s => JsonSerializer.Serialize(new { appSize = s.Id })));
            foreach (var tapeMm in LabelSettings.TapeWidths)
                inputs.AddRange(LabelSettings.TapeLengths.Select(tapeLengthMm => JsonSerializer.Serialize(new { tab = "Tape", tapeMm, tapeLengthMm })));
            foreach (var layout in Enum.GetNames<LabelSheetLayout>())
                inputs.AddRange(Enum.GetNames<LabelPaper>().Select(paper => JsonSerializer.Serialize(new { tab = "Sheet", paper, layout })));
            for (var i = 0; i < inputs.Count; i++)
            {
                var raw = inputs[i];
                var s = LabelSettings.FromJson(raw);
                var shape = s.Shape();
                var sheet = StickerSheet.For(s.Paper);
                cases.Add(new($"Size {i}", new { action = "size", raw }, new { s.Tab, s.AppSize, s.CustomWidthMm, s.CustomLengthMm,
                    s.TapeMm, s.TapeLengthMm, s.Paper, s.Layout, s.Parts, shape.WidthMm, shape.HeightMm, shape.Cut, shape.Stake, shape.OneLine, shape.QrFits,
                    cells = new[] { 0, 4, 99 }.Select(start => new { start, row = sheet.CellOf(start).Row, column = sheet.CellOf(start).Column, sheets = sheet.Sheets(start, 22) }) }));
            }

            var id = Id(22);
            foreach (var baseUri in new[] { "https://stikling.app/", "http://localhost:5000/demo", "https://example.test/Collection/" })
            {
                var built = LabelLinks.For(id, baseUri);
                var scans = new[] { built, " " + built + "?x=1#where ", $"https://stikling.app/PLANTS/{id:N}/", $"https://stikling.app/propagations/{id:D}",
                    $"https://example.test/Collection/L/{id}", $"https://example.test/L/{id}", "not a link", $"https://unrelated.test/L/{id}",
                    "https://stikling.app/l/" + Guid.Empty.ToString("N"), "https://stikling.app/l/{"+id+"}", "https://stikling.app/settings",
                    $"https://stikling.app/plants/{id:D}", "https://stikling.app/plants/" + id.ToString("D").Replace("-", "%2D"),
                    $"https://stikling.app/%70lants/{id:D}",
                    $"https://stikling.app/%50LANTS/{id:D}",
                    "https://stikling.app/l/%61" + id.ToString("N")[1..],
                    $"https://stikling.app/plants%2F{id:D}",
                    "https://stikling.app/plants/" + id.ToString("D").Replace("-", "%252D"),
                    $"https://stikling.app/other/%70lants/{id:D}",
                    $"https://unrelated.test/%70lants/{id:D}" };
                cases.Add(new("Links " + baseUri, new { action = "links", baseUri, id, scans }, new { built, paths = scans.Select(v => LabelLinks.AppPath(v, baseUri)).ToArray() }));
            }
            return cases;
        }
    }
}
