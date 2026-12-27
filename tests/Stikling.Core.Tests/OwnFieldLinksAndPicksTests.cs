using System.Text.Json;
using Stikling.Core.Backup;
using Stikling.Core.Care;
using Stikling.Core.Fields;
using Stikling.Core.Import;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;
using Stikling.Core.Search;

namespace Stikling.Core.Tests;

// Text fields that hold a link and choice fields that take several picks: the values, the service,
// the table, the filter, the search, the spreadsheet import and the CSV export
public class OwnFieldLinksAndPicksTests
{
    private static readonly DateTimeOffset Now = new(2026, 10, 18, 12, 0, 0, TimeSpan.Zero);
    private static readonly DateOnly Today = new(2026, 10, 18);

    private readonly FakePlantRepository plants = new();
    private readonly FakeCareLogRepository logs = new();
    private readonly FakePlaceRepository places = new();
    private readonly FakeTimelineRepository timeline = new();
    private readonly FakeOwnFieldRepository fields = new();
    private readonly SpreadsheetImportService importService;
    private readonly OwnFieldService service;

    public OwnFieldLinksAndPicksTests()
    {
        var time = new FixedTime(Now);
        service = new OwnFieldService(fields, plants);
        importService = new SpreadsheetImportService(
            new PlantService(plants, timeline, time),
            new CareService(logs, timeline, plants, new FakeFeedRepository(), new FakeProductRepository(), new FakeOwnCareKindRepository(), time),
            new RoomService(places, plants, new FakePropagationRepository()),
            service,
            plants,
            logs,
            time);
    }

    private static OwnField Link() => new() { Name = "Page", Kind = OwnFieldKind.Text, IsLink = true };

    private static OwnField Months() =>
        new() { Name = "Blooms", Kind = OwnFieldKind.Choice, SeveralPicks = true, Choices = ["May", "June", "July"] };

    private Plant AddPlant(string name, params (Guid Field, string Value)[] values)
    {
        var plant = new Plant { Nickname = name, CreatedAt = Now };
        foreach (var (field, value) in values)
            plant.OwnFields[field] = value;
        plants.Plants[plant.Id] = plant;
        return plant;
    }

    private string? ValueOn(Plant plant, Guid field) =>
        plants.Plants[plant.Id].OwnFields.TryGetValue(field, out var value) ? value : null;

    private static Plant With(string name, OwnField field, string? value) =>
        new Plant { Nickname = name, CreatedAt = Now }.Also(p =>
        {
            if (value is not null)
                p.OwnFields[field.Id] = value;
        });

    private static string Label(Enum value) => value.ToString();

    // Values

    [Fact]
    public void A_link_gets_https_when_it_was_typed_without_a_scheme()
    {
        Assert.Equal("https://etsy.com/x", OwnFieldValues.Normalize(Link(), " etsy.com/x ", out var error));
        Assert.Null(error);
        Assert.Equal("https://www.etsy.com/x", OwnFieldValues.Normalize(Link(), "www.etsy.com/x", out _));
        Assert.Equal("http://etsy.com/x", OwnFieldValues.Normalize(Link(), "http://etsy.com/x", out _));
        Assert.Equal("ftp://x.com", OwnFieldValues.Normalize(Link(), "ftp://x.com", out _));
        Assert.Equal("see the seller", OwnFieldValues.Normalize(Link(), "see the seller", out _));
        Assert.Equal("etsy", OwnFieldValues.Normalize(Link(), "etsy", out _));
        Assert.Null(OwnFieldValues.Normalize(Link(), "  ", out _));
    }

    [Fact]
    public void A_link_that_is_too_long_is_an_error_and_a_text_field_is_left_alone()
    {
        Assert.Null(OwnFieldValues.Normalize(Link(), "https://x.com/" + new string('a', 200), out var error));
        Assert.NotNull(error);
        var text = new OwnField { Name = "Page", Kind = OwnFieldKind.Text };
        Assert.Equal("etsy.com/x", OwnFieldValues.Normalize(text, "etsy.com/x", out _));
    }

    [Fact]
    public void Only_http_and_https_addresses_are_links()
    {
        Assert.NotNull(OwnFieldValues.LinkAddress("https://etsy.com/x"));
        Assert.NotNull(OwnFieldValues.LinkAddress(" http://etsy.com "));
        Assert.Null(OwnFieldValues.LinkAddress("javascript:alert(1)"));
        Assert.Null(OwnFieldValues.LinkAddress("ftp://x.com"));
        Assert.Null(OwnFieldValues.LinkAddress("etsy.com/x"));
        Assert.Null(OwnFieldValues.LinkAddress("see the seller"));
        Assert.Equal("javascript:alert(1)", OwnFieldValues.Normalize(Link(), "javascript:alert(1)", out _));
        Assert.Equal("mailto:a@b.com", OwnFieldValues.Normalize(Link(), "mailto:a@b.com", out _));
    }

    [Fact]
    public void The_short_address_has_no_scheme_www_or_trailing_slash()
    {
        static string Short(string text) => OwnFieldValues.ShortAddress(OwnFieldValues.LinkAddress(text)!);

        Assert.Equal("etsy.com/listing/123", Short("https://www.etsy.com/listing/123/"));
        Assert.Equal("etsy.com", Short("http://etsy.com/"));
        Assert.Equal("etsy.com/s?q=hoya&page=2", Short("https://etsy.com/s?q=hoya&page=2"));
        Assert.Equal("etsy.com/listing/123", OwnFieldValues.Display(Link(), "https://www.etsy.com/listing/123/"));
        Assert.Equal("see the seller", OwnFieldValues.Display(Link(), "see the seller"));
    }

    [Fact]
    public void Several_picks_are_split_tidied_and_put_in_the_order_of_the_choices()
    {
        var field = Months();

        Assert.Equal("MAY\njune\nJuly", OwnFieldValues.Normalize(field, "July\r\n june \n\nMAY\nJune", out var error));
        Assert.Null(error);
        // The first spelling of a repeat is kept (the order is the list's, the spelling the person's), and a pick that isn't a choice goes after the others in the order given
        Assert.Equal("June\nZed\nAnt", OwnFieldValues.Normalize(field, "Zed\nJune\nAnt\nzed", out _));
        Assert.Null(OwnFieldValues.Normalize(field, " \n \n", out _));
        Assert.Null(OwnFieldValues.Normalize(field, null, out _));
        Assert.Null(OwnFieldValues.Normalize(field, new string('a', 201), out var tooLong));
        Assert.NotNull(tooLong);
    }

    [Fact]
    public void The_joined_picks_are_capped_like_any_other_value()
    {
        var field = Months();
        var fits = string.Join('\n', Enumerable.Range(0, 10).Select(i => $"pick number {i}"));
        Assert.NotNull(OwnFieldValues.Normalize(field, fits, out var fine));
        Assert.Null(fine);
        var tooMany = string.Join('\n', Enumerable.Range(0, 20).Select(i => $"pick number {i}"));
        Assert.Null(OwnFieldValues.Normalize(field, tooMany, out var error));
        Assert.NotNull(error);
    }

    [Theory]
    [InlineData("etsy.com", "https://etsy.com")]
    [InlineData("etsy.com/x", "https://etsy.com/x")]
    [InlineData("www.shop.dk", "https://www.shop.dk")]
    [InlineData("shop.dk/hoya?x=1", "https://shop.dk/hoya?x=1")]
    [InlineData("my-shop.example/p", "https://my-shop.example/p")]
    [InlineData("v1.2", "v1.2")]
    [InlineData("3.5", "3.5")]
    [InlineData("e.g.", "e.g.")]
    [InlineData("Hoya.pubi", "Hoya.pubi")]
    [InlineData("a..com", "a..com")]
    [InlineData("-x.com", "-x.com")]
    public void A_link_only_gets_https_when_it_clearly_looks_like_a_web_address(string typed, string stored)
    {
        Assert.Equal(stored, OwnFieldValues.TidyLink(typed));
    }

    [Fact]
    public void Picks_and_display_work_for_any_choice_value()
    {
        var single = new OwnField { Name = "Sun", Kind = OwnFieldKind.Choice, Choices = ["Full"] };

        Assert.Equal(["May", "June"], OwnFieldValues.Picks(" May\n\nJune \n"));
        Assert.Equal("May, June", OwnFieldValues.Display(single, "May\nJune"));
        Assert.Equal("Full", OwnFieldValues.Display(single, "Full"));
        Assert.True(OwnFieldValues.ContainsPick("May\nJune", " june "));
        Assert.False(OwnFieldValues.ContainsPick("May\nJune", "Jun"));
    }

    [Fact]
    public void An_old_field_reads_with_both_flags_off_and_the_flags_survive_a_backup()
    {
        var options = new JsonSerializerOptions(JsonSerializerDefaults.Web);

        var old = JsonSerializer.Deserialize<OwnField>("""{"name":"X","kind":"Choice"}""", options)!;
        Assert.False(old.IsLink);
        Assert.False(old.SeveralPicks);

        var field = new OwnField { Name = "Blooms", Kind = OwnFieldKind.Choice, SeveralPicks = true, IsLink = true, Choices = ["May"] };
        var json = JsonSerializer.Serialize(field, options);
        Assert.DoesNotContain("takesSeveral", json);
        Assert.DoesNotContain("holdsLink", json);
        var back = JsonSerializer.Deserialize<OwnField>(json, options)!;
        Assert.True(back.SeveralPicks);
        Assert.True(back.IsLink);
        Assert.True(back.TakesSeveral);
        Assert.False(back.HoldsLink);
    }

    // The service

    [Fact]
    public async Task A_field_is_added_as_a_link_or_with_several_picks_and_the_flags_can_be_changed()
    {
        var link = await service.AddAsync("Page", OwnFieldKind.Text, isLink: true);
        var months = await service.AddAsync("Blooms", OwnFieldKind.Choice, ["May", "June"], severalPicks: true);
        Assert.True(fields.Fields[link.Id].HoldsLink);
        Assert.True(fields.Fields[months.Id].TakesSeveral);

        var plant = AddPlant("P", (months.Id, "May\nJune"), (link.Id, "etsy.com"));
        await service.SetLinkAsync(link.Id, false);
        await service.SetSeveralPicksAsync(months.Id, false);

        Assert.False(fields.Fields[link.Id].IsLink);
        Assert.False(fields.Fields[months.Id].SeveralPicks);
        Assert.Equal("May\nJune", ValueOn(plant, months.Id));
        Assert.Equal("etsy.com", ValueOn(plant, link.Id));
    }

    [Fact]
    public async Task A_removed_field_comes_back_with_the_flags_it_is_added_with()
    {
        var field = await service.AddAsync("Page", OwnFieldKind.Text, isLink: true);
        await service.RemoveAsync(field.Id);

        var back = await service.AddAsync("Page", OwnFieldKind.Text);

        Assert.Equal(field.Id, back.Id);
        Assert.False(back.IsLink);
    }

    [Fact]
    public async Task Plants_with_more_than_one_pick_are_counted()
    {
        var months = await service.AddAsync("Blooms", OwnFieldKind.Choice, ["May", "June"], severalPicks: true);
        AddPlant("A", (months.Id, "May\nJune"));
        AddPlant("B", (months.Id, "May"));
        AddPlant("C");

        Assert.Equal(1, await service.SeveralPicksCountAsync(months.Id));
    }

    [Fact]
    public async Task Setting_a_value_on_a_link_or_several_picks_field_tidies_it()
    {
        var link = await service.AddAsync("Page", OwnFieldKind.Text, isLink: true);
        var months = await service.AddAsync("Blooms", OwnFieldKind.Choice, ["May", "June"], severalPicks: true);
        var plant = AddPlant("P");

        await service.SetValueAsync([plant.Id], link.Id, "etsy.com/x");
        await service.SetValueAsync([plant.Id], months.Id, "June\nMay");

        Assert.Equal("https://etsy.com/x", ValueOn(plant, link.Id));
        Assert.Equal("May\nJune", ValueOn(plant, months.Id));
    }

    [Fact]
    public async Task Renaming_a_choice_rewrites_it_inside_several_picks_and_merges_repeats()
    {
        var months = await service.AddAsync("Blooms", OwnFieldKind.Choice, ["May", "June", "July"], severalPicks: true);
        var a = AddPlant("A", (months.Id, "May\nJune"));
        var b = AddPlant("B", (months.Id, "June\nJuly"));
        var c = AddPlant("C", (months.Id, "May"));

        Assert.Equal(2, await service.RenameChoiceAsync(months.Id, "june", "Juni"));
        Assert.Equal("May\nJuni", ValueOn(a, months.Id));
        Assert.Equal("Juni\nJuly", ValueOn(b, months.Id));
        Assert.Equal("May", ValueOn(c, months.Id));

        // Into a pick the plant already has: one is left
        Assert.Equal(2, await service.RenameChoiceAsync(months.Id, "Juni", "July"));
        Assert.Equal("May\nJuly", ValueOn(a, months.Id));
        Assert.Equal("July", ValueOn(b, months.Id));
        Assert.Equal(["May", "July"], fields.Fields[months.Id].Choices);
    }

    [Fact]
    public async Task Renaming_a_choice_that_would_make_a_value_too_long_renames_nothing()
    {
        // Four picks of 40 characters and one of 35 come to 199 with the line breaks
        string[] choices = [new('a', 40), new('b', 40), new('c', 40), new('d', 40), new('e', 35)];
        var field = await service.AddAsync("Long", OwnFieldKind.Choice, choices, severalPicks: true);
        var full = AddPlant("Full", (field.Id, string.Join("\n", choices)));
        var few = AddPlant("Few", (field.Id, choices[4]));

        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => service.RenameChoiceAsync(field.Id, choices[4], new string('f', 40)));

        Assert.Contains(OwnFieldValues.MaxTextLength.ToString(), error.Message);
        Assert.Equal(choices, fields.Fields[field.Id].Choices);
        Assert.Equal(string.Join("\n", choices), ValueOn(full, field.Id));
        Assert.Equal(choices[4], ValueOn(few, field.Id));

        // A name that still fits goes through
        Assert.Equal(2, await service.RenameChoiceAsync(field.Id, choices[4], new string('f', 36)));
        Assert.Equal(200, ValueOn(full, field.Id)!.Length);
    }

    [Fact]
    public async Task Becoming_a_choice_gathers_the_picks_from_the_lines_of_the_values()
    {
        var field = await service.AddAsync("Blooms", OwnFieldKind.Text);
        AddPlant("A", (field.Id, "May\nJune"));
        AddPlant("B", (field.Id, "june\n July "));

        await service.SetKindAsync(field.Id, OwnFieldKind.Choice);

        Assert.Equal(["July", "June", "May"], fields.Fields[field.Id].Choices);
    }

    // The table, filter and search

    [Fact]
    public void A_pick_matches_a_plant_that_has_it_among_several_picks()
    {
        var months = Months();
        var both = With("Both", months, "May\nJune");
        var june = With("June", months, "June");
        var none = With("None", months, null);
        Plant[] all = [both, june, none];

        static IEnumerable<string> Names(IEnumerable<Plant> found) => found.Select(p => p.DisplayName);

        Assert.Equal(["Both", "June"], Names(new PlantFilter(Picks: [new FieldPick(months.Id, "june")]).Apply(all)));
        Assert.Equal(["Both"], Names(new PlantFilter(Picks: [new FieldPick(months.Id, "May")]).Apply(all)));
        Assert.Equal(["None"], Names(new PlantFilter(Picks: [new FieldPick(months.Id, null)]).Apply(all)));
    }

    [Fact]
    public void Sorting_by_a_several_picks_field_goes_by_the_first_pick_in_the_list()
    {
        var months = Months();
        Plant[] all =
        [
            With("Late", months, "July"), With("Both", months, "May\nJune"), With("Mid", months, "June\nJuly"),
            With("Blank", months, null), With("Odd", months, "Zed\nJuly")
        ];

        var rows = PlantTable.Rows(all, [], Today, _ => null, _ => null);
        var sorted = PlantTable.Sort(rows, new PlantTableSort(TableColumn.Field(months.Id)), fields: [months]);

        Assert.Equal(["Both", "Mid", "Late", "Odd", "Blank"], sorted.Select(r => r.Plant.DisplayName));
    }

    [Fact]
    public async Task A_plant_is_found_by_one_of_several_picks_in_a_choice_field()
    {
        var months = Months();
        var ownFields = new FakeOwnFieldRepository();
        await ownFields.SaveAsync(months);
        var plant = AddPlant("Big", (months.Id, "May\nJune"));
        AddPlant("Other");

        var index = await new SearchService(plants, new FakePropagationRepository(), timeline, logs, new FakePropagationCareLogRepository(),
                new FakeProblemRepository(), new FakeProblemUpdateRepository(), new FakePestCaseRepository(), new FakePestTreatments(),
                new FakeTreatmentRecipeRepository(), new FakeWishRepository(), new FakePotRepository(), new FakeSoilMixRepository(),
                new FakeFeedRepository(), new FakeProductRepository(), places, new FakeOwnCareKindRepository(), ownFields,
                new FakeMeasurementRepository(), new FakeOwnMeasureKindRepository(), new FixedTime(Now))
            .LoadAsync(e => e.ToString(), e => e.ToString());

        Assert.Equal([plant.Id], index.Find("june").Plants.Select(i => i.Id));
    }

    // The spreadsheet import and the CSV export

    private static OwnField Live(string name, OwnFieldKind kind, params string[] choices) =>
        new() { Id = OwnField.IdFor(name), Name = name, Kind = kind, Choices = [.. choices] };

    private static ImportGuess Guess(string csv, params OwnField[] live) =>
        ImportFields.Guess(SheetReader.Read(csv), live, DateOrder.DayFirst, Today);

    private static IReadOnlyList<ImportRow> Preview(string csv, ImportGuess guess) =>
        SpreadsheetImport.Preview(SheetReader.Read(csv), guess.Matches, DateOrder.DayFirst, PlantDictionary.Empty, [], Today, guess.Targets);

    [Fact]
    public void A_column_of_links_becomes_a_link_field_even_when_a_link_repeats()
    {
        Assert.True(ImportFields.LooksLikeLinks(["https://a.com/x", "", "http://b.org"]));
        Assert.False(ImportFields.LooksLikeLinks(["https://a.com/x", "see seller"]));
        Assert.False(ImportFields.LooksLikeLinks(["ftp://a.com", "https://a.com"]));
        Assert.False(ImportFields.LooksLikeLinks(["", " "]));

        var guess = Guess("Name,Page\nBasil,https://a.com/x\nMint,https://a.com/x\n");

        Assert.Equal(new ImportOwnField("Page", OwnFieldKind.Text, null, IsLink: true), guess.Targets[1]);
    }

    [Fact]
    public void A_live_field_brings_its_flags_and_choices()
    {
        var months = Live("Blooms", OwnFieldKind.Choice, "May", "June");
        months.SeveralPicks = true;

        var target = Guess("Name,Blooms\nBasil,May\n", months).Targets[1]!;

        Assert.True(target.TakesSeveral);
        Assert.Equal(["May", "June"], target.Choices);
    }

    [Fact]
    public void A_link_cell_is_tidied_like_a_typed_link()
    {
        var csv = "Name,Page\nBasil,etsy.com/x\nMint,https://a.com\n";
        var guess = Guess(csv);
        var targets = guess.Targets.ToList();
        targets[1] = new ImportOwnField("Page", OwnFieldKind.Text, null, IsLink: true);

        var rows = Preview(csv, new ImportGuess(guess.Matches, targets));

        Assert.Equal("https://etsy.com/x", rows[0].Draft.OwnFields[OwnField.IdFor("Page")]);
        Assert.Equal("https://a.com", rows[1].Draft.OwnFields[OwnField.IdFor("Page")]);
    }

    [Fact]
    public void Picks_are_read_from_line_breaks_commas_and_semicolons_in_the_order_of_the_list()
    {
        var months = Live("Blooms", OwnFieldKind.Choice, "May", "June", "July");
        months.SeveralPicks = true;
        var csv = "Name,Blooms\nA,\"June\nMay\"\nB,\"July, june\"\nC,May;July\nD,\n";

        var rows = Preview(csv, Guess(csv, months));

        Assert.Equal("May\nJune", rows[0].Draft.OwnFields[months.Id]);
        Assert.Equal("june\nJuly", rows[1].Draft.OwnFields[months.Id]);
        Assert.Equal("May\nJuly", rows[2].Draft.OwnFields[months.Id]);
        Assert.False(rows[3].Draft.OwnFields.ContainsKey(months.Id));
    }

    [Fact]
    public void A_cell_that_is_a_choice_as_a_whole_is_not_split_on_a_comma()
    {
        var mix = Live("Grown with", OwnFieldKind.Choice, "Peat, perlite", "Bark");
        mix.SeveralPicks = true;
        var csv = "Name,Grown with\nA,\"Peat, perlite\"\n";

        var rows = Preview(csv, Guess(csv, mix));

        Assert.Equal("Peat, perlite", rows[0].Draft.OwnFields[mix.Id]);
    }

    [Fact]
    public async Task Import_adds_each_pick_of_a_several_picks_field_as_a_choice()
    {
        var months = await service.AddAsync("Blooms", OwnFieldKind.Choice, ["May"], severalPicks: true);
        var csv = "Name,Blooms\nA,\"May, June\"\nB,July\n";
        var guess = Guess(csv, fields.Fields[months.Id]);

        await importService.ImportAsync(Preview(csv, guess), Label, targets: guess.Targets);

        Assert.Equal(["May", "June", "July"], fields.Fields[months.Id].Choices);
        Assert.Contains(plants.Plants.Values, p => p.OwnFields.TryGetValue(months.Id, out var v) && v == "May\nJune");
    }

    [Fact]
    public async Task Import_makes_a_link_field_for_a_column_of_links()
    {
        var csv = "Name,Page\nBasil,https://a.com/x\n";
        var guess = Guess(csv);

        await importService.ImportAsync(Preview(csv, guess), Label, targets: guess.Targets);

        Assert.True(Assert.Single(fields.Fields.Values, f => f.Name == "Page").HoldsLink);
    }

    [Fact]
    public async Task Several_picks_from_our_own_export_come_back_as_the_same_picks()
    {
        var months = await service.AddAsync("Blooms", OwnFieldKind.Choice, ["May", "June", "July"], severalPicks: true);
        var plant = new Plant { Nickname = "Basil", CreatedAt = Now };
        plant.OwnFields[months.Id] = "May\nJuly";
        var csv = CsvExport.Plants([plant], Places.None, [fields.Fields[months.Id]], TimeProvider.System);
        var guess = Guess(csv, fields.Fields[months.Id]);
        Assert.Equal(months.Id, guess.Targets[20]!.ExistingId);

        var result = await importService.ImportAsync(Preview(csv, guess), Label, targets: guess.Targets);

        Assert.Equal("May\nJuly", plants.Plants[result.PlantIds.Single()].OwnFields[months.Id]);
    }
}

internal static class PlantExtensions
{
    public static Plant Also(this Plant plant, Action<Plant> set)
    {
        set(plant);
        return plant;
    }
}
