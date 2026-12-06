using System.Text;
using Stikling.Core.Backup;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

public class CsvExportTests
{
    private static readonly DateTimeOffset Now = new(2026, 9, 20, 12, 0, 0, TimeSpan.Zero);

    private static string[] Lines(string csv) => csv.Split("\r\n", StringSplitOptions.RemoveEmptyEntries);

    [Fact]
    public void Plants_start_with_a_header_row_and_use_crlf()
    {
        var csv = CsvExport.Plants([new Plant { Nickname = "Basil", CreatedAt = Now }], Places.None, [], TimeProvider.System);

        Assert.Equal("Name,Number,Nickname,Genus,Species,Cultivar,Name sure,Locality or code,Status,Room,Acquired,Origin,Raised,Source,Price paid,How many,Potted with,Tags,Notes,Added", Lines(csv)[0]);
        Assert.EndsWith("\r\n", csv);
        Assert.DoesNotContain("\n", csv.Replace("\r\n", ""));
    }

    [Fact]
    public void Plants_have_the_price_paid_without_a_currency_or_trailing_zeros()
    {
        var csv = CsvExport.Plants(
            [new Plant { Nickname = "A", PricePaid = 79.50m, CreatedAt = Now }, new Plant { Nickname = "B", CreatedAt = Now }],
            Places.None, [], TimeProvider.System);

        var lines = Lines(csv);
        Assert.Contains(",79.5,", lines[1]);
        Assert.DoesNotContain("79.5,", lines[2]);
    }

    [Fact]
    public void Fields_with_commas_quotes_and_newlines_are_quoted()
    {
        var plant = new Plant { Nickname = "Big, green", Notes = "She said \"hi\"\nsecond line", CreatedAt = Now };

        var csv = CsvExport.Plants([plant], Places.None, [], TimeProvider.System);

        Assert.Contains("\"Big, green\"", csv);
        Assert.Contains("\"She said \"\"hi\"\"\nsecond line\"", csv);
    }

    [Theory]
    [InlineData("=HYPERLINK(\"http://x\")", "'=HYPERLINK(\"http://x\")")]
    [InlineData("+1+2", "'+1+2")]
    [InlineData("-2+3", "'-2+3")]
    [InlineData("@SUM(A1)", "'@SUM(A1)")]
    [InlineData("- water weekly", "'- water weekly")]
    [InlineData("\tindent", "'\tindent")]
    [InlineData("\rline", "'\rline")]
    [InlineData("Plain", "Plain")]
    [InlineData("a=b", "a=b")]
    [InlineData("-5", "-5")]
    [InlineData("+5", "+5")]
    [InlineData("-2.5", "-2.5")]
    [InlineData("-2,5", "-2,5")]
    [InlineData("12", "12")]
    public void Text_a_spreadsheet_would_run_as_a_formula_gets_a_quote_in_front(string field, string expected)
    {
        Assert.Equal(expected, CsvExport.Neutralised(field));
    }

    [Fact]
    public void Formulas_in_any_cell_are_neutralised_and_quoting_still_works()
    {
        var field = new OwnField { Name = "=Field" };
        var temperature = new OwnField { Name = "Lowest" };
        var plant = new Plant { Nickname = "=1+1", Notes = "@cmd, \"run\"", Source = "+shop", CreatedAt = Now };
        plant.OwnFields[field.Id] = "-a";
        plant.OwnFields[temperature.Id] = "-5";

        var lines = Lines(CsvExport.Plants([plant], Places.None, [field, temperature], TimeProvider.System));

        Assert.EndsWith(",'=Field,Lowest", lines[0]);
        Assert.StartsWith("'=1+1,", lines[1]);
        Assert.Contains(",'+shop,", lines[1]);
        Assert.Contains(",\"'@cmd, \"\"run\"\"\",", lines[1]);
        Assert.EndsWith(",'-a,-5", lines[1]);
    }

    [Fact]
    public void Neutralised_cells_read_back_as_they_were()
    {
        var plant = new Plant { Nickname = "=1+1", Notes = "- water weekly, from below", Source = "@home", CreatedAt = Now };

        var sheet = Import.SheetReader.Read(CsvExport.Plants([plant], Places.None, [], TimeProvider.System));

        var row = sheet.Rows[0];
        Assert.Equal("=1+1", row[2]);
        Assert.Equal("@home", row[13]);
        Assert.Equal("- water weekly, from below", row[18]);
    }

    [Fact]
    public void The_day_a_plant_was_added_is_the_one_in_the_clock_s_time_zone()
    {
        var late = new DateTimeOffset(2026, 9, 20, 23, 30, 0, TimeSpan.Zero);
        var plant = new Plant { Nickname = "Basil", CreatedAt = late };

        var utc = Lines(CsvExport.Plants([plant], Places.None, [], new FixedTime(late)))[1];
        var plusTwo = Lines(CsvExport.Plants([plant], Places.None, [], new FixedTime(late, TimeSpan.FromHours(2))))[1];

        Assert.EndsWith(",2026-09-20", utc);
        Assert.EndsWith(",2026-09-21", plusTwo);
    }

    [Fact]
    public void Deleted_plants_are_skipped_and_the_rest_sorted_by_name()
    {
        var plants = new[]
        {
            new Plant { Nickname = "Zebra", CreatedAt = Now },
            new Plant { Nickname = "Gone", CreatedAt = Now, DeletedAt = Now },
            new Plant { Nickname = "Aloe", CreatedAt = Now, Status = PlantStatus.Died }
        };

        var lines = Lines(CsvExport.Plants(plants, Places.None, [], TimeProvider.System));

        Assert.Equal(3, lines.Length);
        Assert.StartsWith("Aloe,", lines[1]);
        Assert.Contains(",Died,", lines[1]);
        Assert.StartsWith("Zebra,", lines[2]);
    }

    [Fact]
    public void Tags_are_joined_and_the_added_date_has_no_time()
    {
        var plant = new Plant { Nickname = "Basil", Tags = ["rare", "for swap"], CreatedAt = Now };

        var line = Lines(CsvExport.Plants([plant], Places.None, [], TimeProvider.System))[1];

        Assert.Contains(",rare; for swap,", line);
        Assert.Matches(@",\d{4}-\d{2}-\d{2}$", line);
    }

    [Fact]
    public void Propagations_name_their_parent_plant()
    {
        var parent = new Plant { Nickname = "Mother, big", CreatedAt = Now };
        var propagations = new[]
        {
            new Propagation { Nickname = "Cutting", ParentPlantId = parent.Id, StartedOn = new DateOnly(2026, 9, 1) },
            new Propagation { Nickname = "Seeds" },
            new Propagation { Nickname = "Gone", DeletedAt = Now }
        };

        var lines = Lines(CsvExport.Propagations(propagations, [parent], Places.None));

        Assert.Equal("Name,Number,Parent plant,Stage,Medium,Started,Room,Notes", lines[0]);
        Assert.Equal(3, lines.Length);
        Assert.Equal("Cutting,,\"Mother, big\",Started,Water,2026-09-01,,", lines[1]);
        Assert.StartsWith("Seeds,,,", lines[2]);
    }

    [Fact]
    public void Encoded_bytes_start_with_a_byte_order_mark()
    {
        var bytes = CsvExport.Encode("æ");

        Assert.Equal(new byte[] { 0xEF, 0xBB, 0xBF }, bytes[..3]);
        Assert.Equal("æ", Encoding.UTF8.GetString(bytes[3..]));
    }
}
