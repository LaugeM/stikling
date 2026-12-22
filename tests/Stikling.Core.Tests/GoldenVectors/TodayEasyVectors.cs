using System.Text.Json;
using System.Text.Json.Serialization;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.Rooms;
using Stikling.Core.Today;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void TodayOnAnEasyDayMatchesCore()
    {
        var cases = new List<Case>();
        // In November there is winter light, and in September there is a stocktake and round days are set
        EasyDayCases(cases, new DateOnly(2026, 11, 1), "in November", roundDays: null);
        EasyDayCases(cases, new DateOnly(2026, 9, 1), "in September with round days", roundDays: [Weekday.Thursday]);
        Check("today-easy.json", "Every section of Today before and after TodaySections.Shown, which cuts them down on an easy day.", cases);
    }

    private static void EasyDayCases(List<Case> cases, DateOnly day, string when, List<Weekday>? roundDays)
    {
        var clock = new FixedTime(new DateTimeOffset(day.ToDateTime(new TimeOnly(12, 0)), TimeSpan.Zero));
        var old = new DateTimeOffset(2026, 6, 1, 12, 0, 0, TimeSpan.Zero);
        T Saved<T>(T entity, int id) where T : Entity
        {
            entity.Id = Id(id);
            entity.CreatedAt = old;
            entity.UpdatedAt = old;
            return entity;
        }

        var room = Saved(new Place { Name = "Stue" }, 500);
        var thirsty = Saved(new Plant { Nickname = "Thirsty", PlaceId = room.Id }, 1);
        var flagged = Saved(new Plant { Nickname = "Flagged", Attention = new Attention("Yellow leaves", day.AddDays(-1)) }, 2);
        var quarantined = Saved(new Plant { Nickname = "New", QuarantinedSince = day.AddDays(-20) }, 3);
        var moving = Saved(new Plant { Nickname = "Moving", TransitionSince = day.AddDays(-60) }, 4);
        var resting = Saved(new Plant { Nickname = "Resting", GrowingSeason = GrowingSeason.Summer }, 5);
        var bright = Saved(new Plant { Nickname = "Bright", LikesLight = LightLevel.DirectSun }, 6);
        var balcony = Saved(new Place { Name = "Altan", Outdoors = true }, 501);
        var outside = Saved(new Plant { Nickname = "Outside", PlaceId = balcony.Id }, 7);

        var potted = Saved(new Plant { Nickname = "Potted", PlaceId = room.Id, OuterPotId = Id(900) }, 8);

        var soon = Saved(new Plant { Nickname = "Soon" }, 9);

        var later = Saved(new Plant { Nickname = "Later" }, 10);

        var logs = new List<CareLog>();
        for (var i = 0; i < 4; i++)
            logs.Add(Saved(new CareLog { PlantId = thirsty.Id, Kind = CareKind.Watered, OccurredOn = day.AddDays(-14 - 7 * i) }, 100 + i));

        for (var i = 0; i < 4; i++)
            logs.Add(Saved(new CareLog { PlantId = soon.Id, Kind = CareKind.Watered, OccurredOn = day.AddDays(-6 - 7 * i) }, 110 + i));

        for (var i = 0; i < 4; i++)
            logs.Add(Saved(new CareLog { PlantId = later.Id, Kind = CareKind.Watered, OccurredOn = day.AddDays(-2 - 7 * i) }, 120 + i));

        var today = Saved(new CareLog { PlantId = potted.Id, Kind = CareKind.Watered, OccurredOn = day }, 104);
        today.CreatedAt = today.UpdatedAt = clock.GetUtcNow().AddHours(-4);
        logs.Add(today);

        var cutting = Saved(new Propagation
        {
            Nickname = "Cutting", Medium = GrowingMedium.Water, StartedOn = day.AddDays(-30), WaterChangeDays = 3
        }, 200);
        var waiting = Saved(new Propagation { Nickname = "Waiting", Medium = GrowingMedium.Soil, StartedOn = day.AddDays(-30) }, 201);

        var fresh = Saved(new Propagation { Nickname = "Fresh", Medium = GrowingMedium.Soil, StartedOn = day.AddDays(-5) }, 202);

        var treatment = Saved(new PestCase
        {
            Pest = Pest.Thrips, StartedOn = day.AddDays(-10), Scope = PestScope.PickedPlants, PlantIds = [thirsty.Id]
        }, 300);
        var treated = Saved(new PestTreatment { CaseId = treatment.Id, OccurredOn = day.AddDays(-8), What = "Soap spray" }, 301);
        var watched = Saved(new PestCase
        {
            Pest = Pest.Mealybugs, StartedOn = day.AddDays(-90), Status = PestCaseStatus.Monitoring,
            Scope = PestScope.PickedPlants, PlantIds = [flagged.Id]
        }, 302);
        var clean = Saved(new PestTreatment
        {
            CaseId = watched.Id, OccurredOn = day.AddDays(-40), Kind = PestTreatmentKind.Treated, What = "Soap spray"
        }, 303);
        var done = Saved(new PestCase
        {
            Pest = Pest.Scale, StartedOn = day.AddDays(-90), Status = PestCaseStatus.Monitoring,
            Scope = PestScope.PickedPlants, PlantIds = [moving.Id]
        }, 304);
        var looks = new[] { -40, -25, -10, -1 }.Select((offset, i) => Saved(new PestTreatment
        {
            CaseId = done.Id, OccurredOn = day.AddDays(offset),
            Kind = i == 0 ? PestTreatmentKind.Treated : PestTreatmentKind.Checked
        }, 305 + i)).ToArray();
        var planned = Saved(new PestCase
        {
            Pest = Pest.Aphids, StartedOn = day.AddDays(-30), Scope = PestScope.PickedPlants, PlantIds = [resting.Id],
            PlanSteps = [new PlanStep { Id = Id(320), DaysAfter = 0, What = "Shower" }], PlanStartedOn = day.AddDays(-30)
        }, 310);
        var step = Saved(new PestTreatment
        {
            CaseId = planned.Id, OccurredOn = day.AddDays(-30), PlanRound = 1, PlanStepId = Id(320), What = "Shower"
        }, 311);
        var problem = Saved(new Problem { SubjectId = bright.Id, StartedOn = day.AddDays(-9), Signs = ["YellowLeaves"], LookAgainOn = day }, 400);
        var interval = Saved(new CareInterval { Kind = CareKind.Fertilised, Every = 1, StartsOn = day.AddDays(-20) }, 600);
        var coming = Saved(new CareInterval { Kind = CareKind.Rotated, Every = 1, StartsOn = day.AddDays(-5) }, 601);
        var order = Saved(new Order { SellerName = "Planteskolen", OrderedOn = day.AddDays(-7), ExpectedOn = day }, 700);
        var item = Saved(new OrderItem { OrderId = order.Id, Name = "Monstera" }, 701);

        var settings = new UserSettings
        {
            WateringReminder = true, PhotoReminder = true, GoodMonthsLine = true, DailyRound = true,
            Latitude = 56, FirstFrost = $"{day.Month:00}-05", RoundDays = roundDays, StocktakeReminder = true,
            LastFrost = $"{day.AddDays(-7):MM-dd}",
            CreatedAt = old, UpdatedAt = old
        };
        bright.GoodMonths = new() { ["Cuttings"] = [day.Month] };

        Plant[] plants = [thirsty, flagged, quarantined, moving, resting, bright, outside, potted, soon, later];
        void Add(string name, bool easy, AwayStretch[] stretches)
        {
            settings.EasyDay = easy ? day : null;
            var data = new TodayData
            {
                Settings = settings, Plants = plants, Propagations = [cutting, waiting, fresh], Places = new Places([room, balcony]),
                CareLogs = logs, PestCases = [treatment, watched, done, planned], PestTreatments = [treated, clean, .. looks, step], Problems = [problem],
                CareIntervals = [interval, coming], Stretches = stretches,
                Orders = [new OrderView { Order = order, Items = [item], SellerName = order.SellerName }]
            };
            var full = TodaySections.For(data, day, clock);
            var shown = full.Shown();
            cases.Add(new(name, new
            {
                now = clock.GetUtcNow(),
                collection = new
                {
                    settings = Envelope(settings), plants = plants.Select(Envelope), propagations = new[] { cutting, waiting, fresh }.Select(Envelope),
                    places = new[] { room, balcony }.Select(Envelope), careLogs = logs.Select(Envelope),
                    pestCases = new[] { treatment, watched, done, planned }.Select(Envelope),
                    pestTreatments = new[] { treated, clean, step }.Concat(looks).OrderBy(t => t.Id).Select(Envelope),
                    problems = new[] { problem }.Select(Envelope), careIntervals = new[] { interval, coming }.Select(Envelope),
                    orders = new[] { order }.Select(Envelope), orderItems = new[] { item }.Select(Envelope),
                    awayStretches = stretches.Select(Envelope)
                }
            }, new { full = Observe(full), shown = Observe(shown) }));
        }

        Add($"a full day {when}", easy: false, []);
        Add($"an easy day {when}", easy: true, []);
        Add($"an easy day on the day back {when}", easy: true,
            [Saved(new AwayStretch { From = day.AddDays(-20), Until = day, Kind = AwayKind.Away }, 800)]);
        Add($"an easy day while away {when}", easy: true,
            [Saved(new AwayStretch { From = day.AddDays(-2), Until = day.AddDays(3), Kind = AwayKind.Away }, 800)]);
    }

    // Without the fields that are null, which read the same and would make the file several times as long
    private static readonly JsonSerializerOptions Sparse = new(Format) { DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull };

    private static JsonElement Envelope<T>(T record) => JsonSerializer.SerializeToElement(record, Sparse);

    private static object Observe(TodaySections s) => new
    {
        s.IsEasyDay, s.Away, s.Holding, s.DueCount, s.WateringOn,
        backRows = s.BackRows.Select(r => r.Subject.Id),
        round = s.RoundSuggestion?.Room.Id,
        dueTreatments = s.DueTreatments.Select(v => v.Case.Id),
        dueChecks = s.DueChecks.Select(v => v.Case.Id),
        ready = s.ReadyNow.Select(v => v.Case.Id),
        planDone = s.PlanDoneNow.Select(v => v.Case.Id),
        flagged = s.FlaggedNow.Select(i => i.Subject.Id),
        lookAgain = s.LookAgainNow.Select(i => i.Problem.Id),
        quarantine = s.QuarantineNow.Select(p => p.Id),
        transition = s.TransitionNow.Select(p => p.Id),
        rest = s.RestNow.Select(r => r.Plant.Id),
        winterLight = s.WinterLightNow.Select(p => p.Id),
        winterSeason = s.WinterLightSeason is not null,
        bringIn = s.BringInNow.Select(p => p.Id),
        s.FirstFrost,
        putOut = s.PutOutNow.Select(p => p.Id),
        s.LastFrost,
        daylight = s.Daylight is not null,
        outerPot = s.OuterPot.Due.Count,
        wateringDue = s.WateringDue.Select(w => w.Plant.Id),
        waterNow = s.WaterNow.Select(w => w.Plant.Id),
        waterComing = s.WaterComing.Select(w => w.Plant.Id),
        nextRound = s.NextRound?.Count,
        careItems = s.CareItems.Count,
        careNow = s.CareNow.SelectMany(g => g.Items).Select(i => i.Plant.Id),
        careComing = s.CareComing.SelectMany(g => g.Items).Select(i => i.Plant.Id),
        careNextRound = s.CareNextRound?.Count,
        orders = s.OrdersArriving.Select(o => o.OrderId),
        checks = s.Checks.Select(c => c.Propagation.Id),
        checksNow = s.ChecksNow.Select(c => c.Propagation.Id),
        nextRoundChecks = s.NextRoundChecks?.Count,
        waterChanges = s.WaterChanges.Select(w => w.Propagation.Id),
        photos = s.PhotosDue.Select(p => p.Subject.Id),
        s.PhotoRoundShows, s.StocktakeShows, s.StocktakeRemaining, s.StocktakeTotal,
        goodMonths = s.GoodMonthsNow.Count
    };
}
