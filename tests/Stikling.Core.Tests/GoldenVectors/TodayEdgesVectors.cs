using System.Globalization;
using System.Text.Json;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Rooms;
using Stikling.Core.Today;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void TheCalendarEdgesForTodayAndTheWateringRoundMatchCore() => TodayEdgesSupport.Run();

    private static class TodayEdgesSupport
    {
        private static readonly Guid PlantId = Id(2);
        private static readonly Guid RoomId = Id(3);

        private static DateTimeOffset At(string instant) =>
            DateTimeOffset.Parse(instant, CultureInfo.InvariantCulture, DateTimeStyles.AdjustToUniversal);
        private static DateOnly Date(string day) => DateOnly.ParseExact(day, "yyyy-MM-dd", CultureInfo.InvariantCulture);

        private static object Observe(int id, string at, bool photo = false) => new
        {
            id = Id(id), subjectId = PlantId, subjectType = "Plant", occurredAt = At(at),
            createdAt = At(at), updatedAt = At(at), kind = photo ? "Photo" : "Change", @event = photo ? null : "LookedOver"
        };

        public static void Run()
        {
            var cases = new List<Case>();
            void Add(string name, string instant, string zoneName, string anchorDate, int[] watered,
                object[]? timeline = null, int? postponeLast = null, int? postponeUntil = null, bool seasonal = false)
            {
                var now = At(instant);
                var zone = zoneName == "UTC" ? TimeZoneInfo.Utc : TimeZoneInfo.FindSystemTimeZoneById(zoneName);
                var clock = new FixedTime(now, zone: zone);
                var day = clock.Today();
                var anchor = Date(anchorDate);
                var old = new DateTimeOffset(2020, 1, 1, 12, 0, 0, TimeSpan.Zero);
                var plant = Json(new { id = PlantId, placeId = RoomId, nickname = "Test fern",
                    growingSeason = seasonal ? "Summer" : null, createdAt = old, updatedAt = old });
                var room = Json(new { id = RoomId, name = "Test room", createdAt = old, updatedAt = old });
                var settings = Json(new { id = UserSettings.SettingsId, wateringReminder = true, photoReminder = false });
                JsonElement[] careLogs = [.. watered.Select((delta, i) =>
                {
                    var on = anchor.AddDays(delta);
                    var saved = new DateTimeOffset(on.ToDateTime(new TimeOnly(12, 0)), TimeSpan.Zero);
                    return Json(new { id = Id(100 + i), plantId = PlantId, kind = "Watered", occurredOn = on, createdAt = saved, updatedAt = saved });
                })];
                JsonElement[] entries = [.. (timeline ?? []).Select(Json)];
                var key = postponeLast.HasValue ? PutOffs.Water(PlantId, anchor.AddDays(postponeLast.Value)) : null;
                JsonElement[] puts = key is not null ? [Json(new { id = PutOff.IdFor(key), key,
                    until = anchor.AddDays(postponeUntil!.Value), createdAt = old, updatedAt = old })] : [];
                var data = new TodayData
                {
                    Plants = [Read<Plant>(plant)], Places = new Places([Read<Place>(room)]), Settings = Read<UserSettings>(settings),
                    CareLogs = [.. careLogs.Select(Read<CareLog>)], PutOffs = PutOffs.From(puts.Select(Read<PutOff>), day)
                };
                var sections = TodaySections.For(data, day, clock);
                var hemisphere = Seasons.HemisphereOf(clock);
                var placeCards = GoingRound.ForPlace(RoomId, data.Plants, [], data.CareLogs, [], null, [], data.Places, [],
                    hemisphere, clock, wateringOn: true, putOffs: data.PutOffs);
                var dueCards = GoingRound.ForDue(data.Plants, data.CareLogs, [], null, [], data.Places, [], hemisphere, clock, data.PutOffs);
                var days = GoingRound.Days(placeCards, data.CareLogs, entries.Select(Read<TimelineEntry>), clock);
                var local = clock.GetLocalNow();
                cases.Add(new(name, new { now, zone = zoneName, roomId = RoomId, collection = new
                {
                    settings, plants = new[] { plant }, places = new[] { room }, careLogs, putOffs = puts, timeline = entries
                } }, new
                {
                    day, localHour = local.Hour, localMinute = local.Minute, offsetMinutes = (int)local.Offset.TotalMinutes,
                    sections.DueCount,
                    waterNow = sections.WaterNow.Select(x => x.Plant.Id),
                    waterComing = sections.WaterComing.Select(x => x.Plant.Id),
                    rest = sections.RestNow.Select(x => new { x.Plant.Id, x.WindowStart }),
                    roundDue = dueCards.Select(x => x.Subject.Id),
                    placeCards = placeCards.Select(x => new { x.Subject.Id, x.DueNow, lastWatered = x.Guess?.LastWatered, checkOn = x.Guess?.CheckOn }),
                    answered = days.Select(x => new { x.WateredId, x.LookedOverId, x.Photo, x.Any }),
                    startAt = GoingRound.StartAt(placeCards, days)
                }));
            }

            // The late-evening photo belongs to different local dates on opposite sides of the two transitions.
            object[] spring = [Observe(80, "2026-03-28T22:30:00Z", photo: true), Observe(81, "2026-03-29T00:20:00Z")];
            object[] fall = [Observe(80, "2026-10-24T22:30:00Z", photo: true), Observe(81, "2026-10-25T00:15:00Z")];
            int[] weekly = [-28, -21, -14, -7];
            const string dk = "Europe/Copenhagen";
            Add("The spring gap starts one tick after the last standard hour", "2026-03-29T00:59:59.9999999Z", dk, "2026-03-29", weekly, spring);
            Add("The missing spring hour does not start a new round day", "2026-03-29T01:00:00Z", dk, "2026-03-29", weekly, spring);
            Add("The autumn repeated hour is first seen in summer time", "2026-10-25T00:30:00Z", dk, "2026-10-25", weekly, fall);
            Add("The same autumn hour in standard time keeps both round entries", "2026-10-25T01:30:00Z", dk, "2026-10-25", weekly, fall);

            object[] evening = [Observe(82, "2026-07-14T20:30:00Z", true), Observe(83, "2026-07-14T21:59:00Z")];
            Add("A room round retains its answers up to local midnight", "2026-07-14T21:59:59.9999999Z", dk, "2026-07-14", [-21,-14,-7,0], evening);
            Add("One tick later the local round starts unanswered", "2026-07-14T22:00:00Z", dk, "2026-07-14", [-21,-14,-7,0], evening);

            Add("The soil check is coming on the day before leap day", "2024-02-28T12:00:00Z", "UTC", "2024-02-29", weekly);
            Add("The soil check is due on leap day", "2024-02-29T12:00:00Z", "UTC", "2024-02-29", weekly);
            Add("A February 29 watering is yesterday on March 1", "2024-03-01T10:00:00Z", "UTC", "2024-02-29", [-21,-14,-7,0]);
            Add("A new plant with no history has a room card but no due check", "2026-07-14T12:00:00Z", "UTC", "2026-07-14", []);
            Add("A watering today remains an answer while the reminder is put off", "2026-07-14T12:00:00Z", "UTC", "2026-07-14", [-21,-14,-7,0], postponeLast: 0, postponeUntil: 2);
            Add("An active put off hides an otherwise due check", "2026-07-14T12:00:00Z", "UTC", "2026-07-14", weekly, postponeLast: -7, postponeUntil: 1);
            Add("The check returns on the end date of the same put off", "2026-07-15T12:00:00Z", "UTC", "2026-07-14", weekly, postponeLast: -7, postponeUntil: 1);
            Add("A future dated care row is not an answer for this day", "2026-07-14T12:00:00Z", "UTC", "2026-07-14", [-21,-14,-7,1]);
            Add("The rest window before the new year starts in November", "2026-12-31T23:59:59.9999999Z", "UTC", "2026-12-31", weekly, seasonal: true);
            Add("The same season and watering history cross New Year", "2027-01-01T00:00:00Z", "UTC", "2026-12-31", weekly, seasonal: true);
            Add("The previous year's rest window is still open on day ninety", "2027-01-29T12:00:00Z", "UTC", "2027-01-29", [], seasonal: true);
            Add("The previous year's rest window is closed on day ninety one", "2027-01-30T12:00:00Z", "UTC", "2027-01-29", [], seasonal: true);
            Check("today-edges.json", "Synthetic calendar boundaries compared with TodaySections and GoingRound on the device's local day. " +
                "Each pair reuses the same collection at both instants.", cases);
        }
    }
}
