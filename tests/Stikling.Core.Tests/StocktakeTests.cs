using System.Text.Json;

using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;
using Stikling.Core.Settings;
using Stikling.Core.Stocktake;
using Stikling.Core.Today;

namespace Stikling.Core.Tests;

/// <summary>The stocktake: the record's checks, the rules for rooms, results and season, the service, and Today's card.</summary>
public class StocktakeTests
{
    private static readonly DateOnly Today = new(2026, 3, 14);
    private static readonly TimeProvider Time = new FixedTime(new DateTimeOffset(2026, 3, 14, 12, 0, 0, TimeSpan.Zero));

    private static StocktakeEntry Entry(Guid plantId, DateOnly on, StocktakeAnswer? answer, bool deleted = false)
    {
        var entry = new StocktakeEntry { PlantId = plantId, On = on, Answer = answer };
        if (deleted)
            entry.DeletedAt = DateTimeOffset.UtcNow;
        return entry;
    }

    private static Plant Plant(string name, Guid? placeId = null, Action<Plant>? setup = null)
    {
        var plant = new Plant { Nickname = name, PlaceId = placeId };
        setup?.Invoke(plant);
        return plant;
    }

    private static Places Places(params Place[] places) => new(places);

    private static Place Room(string name, bool leftBehind = false) =>
        new() { Name = name, LeftOn = leftBehind ? new DateOnly(2026, 1, 1) : null };

    private static Place Spot(string name, Place room) =>
        new() { Name = name, RoomId = room.Id };

    // ---- the record ----

    [Fact]
    public void A_full_entry_passes_validation()
    {
        Assert.Empty(Entry(Guid.NewGuid(), Today, StocktakeAnswer.Here).Validate(Today));
    }

    [Fact]
    public void An_entry_needs_a_plant_an_answer_and_a_day_not_in_the_future()
    {
        var entry = new StocktakeEntry();

        Assert.Equal(3, entry.Validate(Today).Count);

        entry.PlantId = Guid.NewGuid();
        Assert.Equal(2, entry.Validate(Today).Count);

        entry.Answer = StocktakeAnswer.NotFound;
        Assert.Single(entry.Validate(Today));

        entry.On = Today.AddDays(1);
        Assert.Single(entry.Validate(Today));

        entry.On = Today;
        Assert.Empty(entry.Validate(Today));
    }

    [Fact]
    public void An_unknown_answer_in_json_reads_as_null_and_a_known_one_reads()
    {
        var options = new JsonSerializerOptions(JsonSerializerDefaults.Web);

        var unknown = JsonSerializer.Deserialize<StocktakeEntry>("""{"plantId":"60b8b0f0-1f2a-4c3d-8e4f-5a6b7c8d9e0f","on":"2026-03-14","answer":"Telepathy"}""", options);

        Assert.NotNull(unknown);
        Assert.Null(unknown.Answer);

        var known = JsonSerializer.Deserialize<StocktakeEntry>("""{"plantId":"60b8b0f0-1f2a-4c3d-8e4f-5a6b7c8d9e0f","on":"2026-03-14","answer":"LabelLost"}""", options);

        Assert.Equal(StocktakeAnswer.LabelLost, known!.Answer);
    }

    // ---- LatestAnswers ----

    [Fact]
    public void LatestAnswers_takes_the_newest_answer_inside_the_30_day_window()
    {
        var plant = Guid.NewGuid();
        var entries = new[]
        {
            Entry(plant, Today.AddDays(-40), StocktakeAnswer.Here),
            Entry(plant, Today.AddDays(-10), StocktakeAnswer.NotFound),
            Entry(plant, Today.AddDays(-2), StocktakeAnswer.LabelLost),
            Entry(plant, Today.AddDays(1), StocktakeAnswer.Here),
            Entry(plant, Today, StocktakeAnswer.Here, deleted: true),
            Entry(Guid.NewGuid(), Today, StocktakeAnswer.Here),
            Entry(plant, Today.AddDays(-5), null),
        };

        var latest = StocktakeRules.LatestAnswers(entries, Today);

        var answer = Assert.Single(latest, kv => kv.Key == plant);
        Assert.Equal(StocktakeAnswer.LabelLost, answer.Value.Answer);
        Assert.Equal(Today.AddDays(-2), answer.Value.On);
    }

    [Fact]
    public void LatestAnswers_breaks_a_same_day_tie_by_the_last_saved_then_the_id()
    {
        var plant = Guid.NewGuid();
        var older = Entry(plant, Today, StocktakeAnswer.Here);
        older.Id = Guid.NewGuid();
        older.UpdatedAt = new DateTimeOffset(2026, 3, 14, 10, 0, 0, TimeSpan.Zero);
        var newer = Entry(plant, Today, StocktakeAnswer.NotFound);
        newer.Id = Guid.NewGuid();
        newer.UpdatedAt = new DateTimeOffset(2026, 3, 14, 11, 0, 0, TimeSpan.Zero);

        var latest = StocktakeRules.LatestAnswers([older, newer], Today);

        Assert.Equal(StocktakeAnswer.NotFound, latest[plant].Answer);
    }

    // ---- LastSeen ----

    [Fact]
    public void LastSeen_is_the_latest_here_or_label_lost_over_all_time_and_ignores_cant_find_it()
    {
        var plant = Guid.NewGuid();
        var entries = new[]
        {
            Entry(plant, new DateOnly(2025, 9, 3), StocktakeAnswer.Here),
            Entry(plant, new DateOnly(2026, 3, 10), StocktakeAnswer.NotFound),
            Entry(plant, new DateOnly(2026, 3, 12), StocktakeAnswer.LabelLost),
            Entry(plant, new DateOnly(2026, 3, 13), StocktakeAnswer.Here, deleted: true),
            Entry(Guid.NewGuid(), new DateOnly(2026, 3, 13), StocktakeAnswer.Here),
        };

        Assert.Equal(new DateOnly(2026, 3, 12), StocktakeRules.LastSeen(entries, plant));
        Assert.Null(StocktakeRules.LastSeen(entries, Guid.NewGuid()));
    }

    // ---- BuildRooms ----

    [Fact]
    public void BuildRooms_groups_by_room_with_room_level_plants_first_then_spots_then_names()
    {
        var kitchen = Room("Kitchen");
        kitchen.CreatedAt = new DateTimeOffset(2026, 1, 1, 0, 0, 0, TimeSpan.Zero);
        var shelf = Spot("Shelf", kitchen);
        var bench = Spot("Bench", kitchen);
        var living = Room("Living room");
        living.CreatedAt = new DateTimeOffset(2026, 1, 2, 0, 0, 0, TimeSpan.Zero);
        var places = Places(kitchen, shelf, bench, living);

        var plants = new[]
        {
            Plant("Zucchini", bench.Id),
            Plant("Aloe", kitchen.Id),
            Plant("Basil", shelf.Id),
            Plant("Fern", living.Id),
            Plant("No room"),
        };
        var answers = new Dictionary<Guid, StocktakeEntry> { [plants[2].Id] = Entry(plants[2].Id, Today, StocktakeAnswer.Here) };

        var rooms = StocktakeRules.BuildRooms(plants, places, answers);

        Assert.Equal(3, rooms.Count);
        Assert.Equal("Kitchen", rooms[0].RoomName);
        Assert.Equal("Living room", rooms[1].RoomName);
        Assert.Null(rooms[2].RoomId);
        Assert.Null(rooms[2].RoomName);

        Assert.Equal(new string?[] { "Aloe", "Zucchini", "Basil" }, rooms[0].Plants.Select(r => (string?)r.Plant.Nickname).ToArray());
        Assert.Null(rooms[0].Plants[0].SpotName);
        Assert.Equal("Bench", rooms[0].Plants[1].SpotName);
        Assert.Equal("Shelf", rooms[0].Plants[2].SpotName);
        Assert.Equal(StocktakeAnswer.Here, rooms[0].Plants.Single(r => r.Plant.Nickname == "Basil").CurrentAnswer?.Answer);
        Assert.Single(rooms[2].Plants);
    }

    [Fact]
    public void BuildRooms_keeps_rooms_left_behind_in_a_move_after_the_current_ones_and_includes_dormant_and_quarantined()
    {
        var oldRoom = Room("Old flat", leftBehind: true);
        var newRoom = Room("New flat");
        var places = Places(oldRoom, newRoom);

        var plants = new[]
        {
            Plant("Dormant", newRoom.Id, p => p.DormantSince = new DateOnly(2025, 11, 1)),
            Plant("Quarantined", newRoom.Id, p => p.QuarantinedSince = Today),
            Plant("Still in the old flat", oldRoom.Id),
        };

        var rooms = StocktakeRules.BuildRooms(plants, places, new Dictionary<Guid, StocktakeEntry>());

        Assert.Equal(new string?[] { "New flat", "Old flat" }, rooms.Select(r => (string?)r.RoomName).ToArray());
        Assert.Equal(2, rooms[0].Plants.Count);
    }

    [Fact]
    public void BuildRooms_leaves_out_gone_potted_with_lives_elsewhere_and_deleted_plants()
    {
        var room = Room("Kitchen");
        var places = Places(room);

        var plants = new[]
        {
            Plant("Died", room.Id, p => p.Status = PlantStatus.Died),
            Plant("Given away", room.Id, p => p.Status = PlantStatus.GivenAway),
            Plant("Potted with another", room.Id, p => p.PottedWithPlantId = Guid.NewGuid()),
            Plant("Lives with Grandma", room.Id, p => p.LivesElsewhere = true),
            Plant("Deleted", room.Id, p => p.DeletedAt = DateTimeOffset.UtcNow),
            Plant("Here", room.Id),
        };

        var rooms = StocktakeRules.BuildRooms(plants, places, new Dictionary<Guid, StocktakeEntry>());

        var room0 = Assert.Single(rooms);
        Assert.Equal(new string?[] { "Here" }, room0.Plants.Select(r => (string?)r.Plant.Nickname).ToArray());
    }

    [Fact]
    public void A_room_is_done_when_every_plant_in_it_is_checked()
    {
        var room = Room("Kitchen");
        var plants = new[] { Plant("A", room.Id), Plant("B", room.Id) };
        var answers = new Dictionary<Guid, StocktakeEntry>
        {
            [plants[0].Id] = Entry(plants[0].Id, Today, StocktakeAnswer.Here),
            [plants[1].Id] = Entry(plants[1].Id, Today, StocktakeAnswer.NotFound),
        };

        var built = StocktakeRules.BuildRooms(plants, Places(room), answers);

        var room0 = Assert.Single(built);
        Assert.True(room0.IsDone);
        Assert.Equal(2, room0.CheckedCount);
        Assert.Equal(1, room0.HereCount);
        Assert.Equal(1, room0.NotFoundCount);
        Assert.Equal(0, room0.LabelLostCount);
    }

    // ---- BuildSummary ----

    [Fact]
    public void BuildSummary_counts_and_lists_not_found_label_lost_and_no_photo()
    {
        var kitchen = Room("Kitchen");
        var shelf = Spot("Shelf", kitchen);
        var living = Room("Living room");
        var places = Places(kitchen, shelf, living);

        var found = Plant("Found", kitchen.Id);
        var missing = Plant("Missing", shelf.Id);
        var labelLost = Plant("No label", living.Id);
        var notChecked = Plant("Unchecked", living.Id);
        var withPhoto = Plant("Has photo", kitchen.Id);
        var plants = new[] { found, missing, labelLost, notChecked, withPhoto };

        var answers = new Dictionary<Guid, StocktakeEntry>
        {
            [found.Id] = Entry(found.Id, Today, StocktakeAnswer.Here),
            [missing.Id] = Entry(missing.Id, Today.AddDays(-1), StocktakeAnswer.NotFound),
            [labelLost.Id] = Entry(labelLost.Id, Today.AddDays(-2), StocktakeAnswer.LabelLost),
        };

        var photos = new[]
        {
            new Photo { SubjectType = SubjectType.Plant, SubjectId = withPhoto.Id },
            new Photo { SubjectType = SubjectType.Plant, SubjectId = found.Id, IsReference = true },
            new Photo { SubjectType = SubjectType.Plant, SubjectId = missing.Id, DeletedAt = DateTimeOffset.UtcNow },
            new Photo { SubjectType = SubjectType.Propagation, SubjectId = notChecked.Id },
        };

        var summary = StocktakeRules.BuildSummary(plants, places, photos, answers);

        Assert.Equal(5, summary.TotalPlants);
        Assert.Equal(1, summary.HereCount);
        Assert.Equal(1, summary.NotFoundCount);
        Assert.Equal(1, summary.LabelLostCount);
        Assert.Equal(2, summary.UncheckedCount);

        var notFound = Assert.Single(summary.NotFound);
        Assert.Equal(missing.Id, notFound.Plant.Id);
        Assert.Equal("Kitchen / Shelf", notFound.Location);
        Assert.Equal(Today.AddDays(-1), notFound.MarkedOn);

        var lost = Assert.Single(summary.LabelLost);
        Assert.Equal(labelLost.Id, lost.Plant.Id);
        Assert.Equal("Living room", lost.Location);

        Assert.Equal(new string?[] { "Found", "Missing", "No label", "Unchecked" }, summary.NoPhoto.Select(r => (string?)r.Plant.Nickname).ToArray());
        Assert.All(summary.NoPhoto, r => Assert.Null(r.MarkedOn));
    }

    // ---- season ----

    [Theory]
    [InlineData(3, true)]
    [InlineData(9, true)]
    [InlineData(1, false)]
    [InlineData(8, false)]
    [InlineData(12, false)]
    public void The_season_is_march_and_september(int month, bool expected) =>
        Assert.Equal(expected, StocktakeRules.IsSeasonMonth(new DateOnly(2026, month, 14)));

    [Fact]
    public void RemainingForSeason_counts_in_collection_plants_without_an_answer_in_the_window()
    {
        var plants = new[] { Plant("A"), Plant("B"), Plant("C", setup: p => p.Status = PlantStatus.Died), Plant("D") };
        var entries = new[]
        {
            Entry(plants[0].Id, Today, StocktakeAnswer.Here),
            Entry(plants[1].Id, Today.AddDays(-31), StocktakeAnswer.Here),
            Entry(plants[3].Id, Today.AddDays(-30), StocktakeAnswer.NotFound, deleted: true),
        };

        Assert.Equal(2, StocktakeRules.RemainingForSeason(plants, entries, Today));
    }

    [Fact]
    public void NextSeason_is_the_first_of_the_next_month()
    {
        Assert.Equal(new DateOnly(2026, 4, 1), StocktakeRules.NextSeason(new DateOnly(2026, 3, 14)));
        Assert.Equal(new DateOnly(2026, 10, 1), StocktakeRules.NextSeason(new DateOnly(2026, 9, 30)));
        Assert.Equal(new DateOnly(2027, 1, 1), StocktakeRules.NextSeason(new DateOnly(2026, 12, 1)));
    }

    // ---- the service ----

    private sealed class Rig
    {
        public FakeStocktakeRepository Entries { get; } = new();
        public FakePlantRepository Plants { get; } = new(stampsDates: true);
        public FakePhotoRepository Photos { get; } = new();
        public FakePlaceRepository Places { get; } = new();
        public FakeTimelineRepository Timeline { get; } = new();
        public FakeCareLogRepository CareLogs { get; } = new();
        public StocktakeService Service { get; }

        public Rig(TimeProvider? clock = null)
        {
            var rooms = new RoomService(Places, Plants, new FakePropagationRepository());
            Service = new StocktakeService(Entries, Plants, Photos, rooms, clock ?? Time);
        }
    }

    [Theory]
    [InlineData(StocktakeAnswer.NotFound, 0)]
    // An answer that is too old to count the day after has not changed
    [InlineData(StocktakeAnswer.Here, StocktakeRules.RecentDays)]
    public async Task A_card_from_before_midnight_can_still_be_answered(StocktakeAnswer shown, int daysAgo)
    {
        var clock = new MovingClock { Now = new DateTimeOffset(2026, 3, 14, 23, 59, 0, TimeSpan.Zero) };
        var rig = new Rig(clock);
        var plant = Plant("A");
        await rig.Plants.SaveAsync(plant);
        await rig.Entries.SaveAsync(Entry(plant.Id, Today.AddDays(-daysAgo), shown));
        var row = Assert.Single(Assert.Single((await rig.Service.LoadAsync()).Rooms).Plants);

        clock.Now = clock.Now.AddMinutes(2);

        Assert.Equal(plant.Id, (await rig.Service.ReadForDepartureAsync(plant.Id, row.Card))!.Id);
        Assert.True(await rig.Service.AnswerAsync(row, StocktakeAnswer.Here));
        Assert.Contains(rig.Entries.Entries.Values, e => e.On == Today.AddDays(1) && e.Answer == StocktakeAnswer.Here);
    }

    private sealed class MovingClock : TimeProvider
    {
        public DateTimeOffset Now { get; set; }
        public override DateTimeOffset GetUtcNow() => Now;
        public override TimeZoneInfo LocalTimeZone => TimeZoneInfo.Utc;
    }

    [Fact]
    public async Task Recording_an_answer_saves_one_entry_for_today_and_writes_nothing_else()
    {
        var rig = new Rig();
        var plant = Plant("A");
        await rig.Plants.SaveAsync(plant);
        var plantSaves = rig.Plants.Saves;

        await rig.Service.RecordAsync(plant.Id, StocktakeAnswer.Here);

        var entry = Assert.Single(rig.Entries.Entries.Values);
        Assert.Equal(plant.Id, entry.PlantId);
        Assert.Equal(Today, entry.On);
        Assert.Equal(StocktakeAnswer.Here, entry.Answer);
        Assert.Equal(plantSaves, rig.Plants.Saves);
        Assert.Empty(rig.Timeline.Entries);
        Assert.Empty(rig.CareLogs.Logs);
    }

    [Fact]
    public async Task Recording_twice_on_the_same_day_changes_the_one_entry()
    {
        var rig = new Rig();
        var plant = Plant("A");

        await rig.Service.RecordAsync(plant.Id, StocktakeAnswer.Here);
        await rig.Service.RecordAsync(plant.Id, StocktakeAnswer.NotFound);

        var entry = Assert.Single(rig.Entries.Entries.Values);
        Assert.Equal(StocktakeAnswer.NotFound, entry.Answer);
    }

    [Fact]
    public async Task Recording_on_another_day_adds_a_separate_entry()
    {
        var rig = new Rig();
        var plant = Plant("A");
        var yesterday = Today.AddDays(-1);
        await rig.Entries.SaveAsync(Entry(plant.Id, yesterday, StocktakeAnswer.Here));

        await rig.Service.RecordAsync(plant.Id, StocktakeAnswer.LabelLost);

        Assert.Equal(2, rig.Entries.Entries.Count);
        Assert.Equal(StocktakeAnswer.Here, rig.Entries.Entries.Values.Single(e => e.On == yesterday).Answer);
        Assert.Equal(StocktakeAnswer.LabelLost, rig.Entries.Entries.Values.Single(e => e.On == Today).Answer);
    }

    [Fact]
    public async Task Clearing_today_soft_deletes_only_todays_entry()
    {
        var rig = new Rig();
        var plant = Plant("A");
        var yesterday = Today.AddDays(-1);
        await rig.Entries.SaveAsync(Entry(plant.Id, yesterday, StocktakeAnswer.Here));
        await rig.Service.RecordAsync(plant.Id, StocktakeAnswer.NotFound);

        await rig.Service.ClearTodayAsync(plant.Id);

        Assert.Equal(2, rig.Entries.Entries.Count);
        Assert.True(rig.Entries.Entries.Values.Single(e => e.On == Today).IsDeleted);
        Assert.False(rig.Entries.Entries.Values.Single(e => e.On == yesterday).IsDeleted);
        Assert.Equal(yesterday, await rig.Service.GetLastSeenAsync(plant.Id));
    }

    [Fact]
    public async Task GetLastSeen_comes_from_the_entries()
    {
        var rig = new Rig();
        var plant = Plant("A");
        await rig.Entries.SaveAsync(Entry(plant.Id, new DateOnly(2026, 3, 2), StocktakeAnswer.LabelLost));

        Assert.Equal(new DateOnly(2026, 3, 2), await rig.Service.GetLastSeenAsync(plant.Id));
    }

    [Fact]
    public async Task LoadAsync_builds_the_rooms_and_the_summary()
    {
        var rig = new Rig();
        var kitchen = rig.Places.Add("Kitchen");
        var plant = Plant("A", kitchen.Id);
        await rig.Plants.SaveAsync(plant);
        await rig.Service.RecordAsync(plant.Id, StocktakeAnswer.Here);

        var overview = await rig.Service.LoadAsync();

        var room = Assert.Single(overview.Rooms);
        Assert.Equal("Kitchen", room.RoomName);
        Assert.True(room.IsDone);
        Assert.Equal(1, overview.Summary.HereCount);
        Assert.Equal(0, overview.Summary.UncheckedCount);
        Assert.Single(overview.Summary.NoPhoto);
        Assert.Equal(Today, overview.Today);
    }

    // ---- Today ----

    private static TodaySections Sections(DateOnly day, bool reminder = true, IEnumerable<StocktakeEntry>? entries = null, PutOffs? putOffs = null, IEnumerable<Plant>? plants = null, DateOnly? easyDay = null, IReadOnlyList<AwayStretch>? stretches = null)
    {
        plants ??= [Plant("A")];
        return TodaySections.For(new TodayData
        {
            Plants = [.. plants ?? [Plant("A")]],
            Settings = new UserSettings { StocktakeReminder = reminder, EasyDay = easyDay },
            StocktakeEntries = [.. entries ?? []],
            PutOffs = putOffs ?? PutOffs.Empty(),
            Stretches = stretches ?? [],
        }, day, Time);
    }

    [Fact]
    public void The_stocktake_card_shows_in_march_while_a_plant_is_unchecked_and_counts_as_due()
    {
        var sections = Sections(Today);

        Assert.True(sections.StocktakeShows);
        Assert.Equal(1, sections.StocktakeRemaining);
        Assert.Equal(1, sections.StocktakeTotal);
        Assert.Equal(1, sections.DueCount);
    }

    [Fact]
    public void The_card_shows_in_september_too()
    {
        Assert.True(Sections(new DateOnly(2026, 9, 1)).StocktakeShows);
    }

    [Fact]
    public void The_card_stays_off_in_other_months_and_when_the_reminder_is_off()
    {
        Assert.False(Sections(new DateOnly(2026, 4, 1)).StocktakeShows);
        Assert.False(Sections(new DateOnly(2026, 8, 31)).StocktakeShows);
        Assert.False(Sections(Today, reminder: false).StocktakeShows);
    }

    [Fact]
    public void The_card_stays_off_when_every_plant_is_checked_or_there_are_none()
    {
        var plant = Plant("A");
        var allChecked = Sections(Today, plants: [plant], entries: [Entry(plant.Id, Today, StocktakeAnswer.Here)]);
        Assert.False(allChecked.StocktakeShows);
        Assert.Equal(0, allChecked.StocktakeRemaining);

        Assert.False(Sections(Today, plants: []).StocktakeShows);
    }

    [Fact]
    public void A_put_off_hides_the_card_until_it_ends()
    {
        var putOffs = PutOffs.From([new PutOff { Key = PutOffs.Stocktake(Today), Until = Today.AddDays(3) }], Today);

        Assert.False(Sections(Today, putOffs: putOffs).StocktakeShows);
        Assert.True(Sections(Today.AddDays(3), putOffs: putOffs).StocktakeShows);
    }

    [Fact]
    public void An_easy_day_and_being_away_leave_the_card_out()
    {
        var shown = Sections(Today, easyDay: Today).Shown();
        Assert.True(shown.IsEasyDay);
        Assert.False(shown.StocktakeShows);

        var away = Sections(Today, stretches: [new AwayStretch { From = Today.AddDays(-1), Until = Today.AddDays(2) }]);
        Assert.NotNull(away.AwayNow);
        Assert.Equal(0, away.DueCount);
    }

    // ---- settings ----

    [Fact]
    public async Task The_stocktake_reminder_is_off_until_set_and_then_saved()
    {
        var repository = new FakeSettingsRepository();
        var service = new SettingsService(repository);

        Assert.False((await service.GetAsync()).StocktakeReminder);

        await service.SetStocktakeReminderAsync(true);

        var saved = Assert.Single(repository.Settings.Values);
        Assert.True(saved.StocktakeReminder);
        Assert.True((await service.GetAsync()).StocktakeReminder);
    }
}
