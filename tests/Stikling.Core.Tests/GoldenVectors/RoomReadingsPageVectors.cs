using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Readings;
using Stikling.Core.Text;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Room_readings_match_the_page_services_and_units()
    {
        var cases = new List<Case>();
        var pr = new FakePlaceRepository();
        var rr = new FakePlaceReadingRepository();
        var service = new PlaceReadingService(rr, pr);
        var room = Id(101);
        var merged = Id(102);
        var other = Id(103);
        var gone = Id(104);
        var places = new[] {
            new Place { Id=room, Name="Room" }, new Place { Id=merged, DeletedAt=Now, MergedIntoId=room },
            new Place { Id=other, Name="Window", RoomId=room }, new Place { Id=gone, DeletedAt=Now } };
        foreach (var p in places) pr.Places[p.Id] = p;
        void Add(int n, Guid place, int? lux, string? window, int day, string? time = null, int created = 0, bool deleted = false)
        {
            var r = new PlaceReading { Id=Id(n), PlaceId=place, Day=Today.AddDays(day), Lux=lux, Window=window,
                CreatedAt=Now.AddSeconds(created), UpdatedAt=Now, Time=time is null ? null : TimeOnly.Parse(time, CultureInfo.InvariantCulture),
                DeletedAt=deleted ? Now : null };
            rr.Readings[r.Id]=r;
        }
        Add(1, room, 0, "North", 0); Add(2, merged, 2153, " North ", 0, "08:00:00.012");
        Add(3, room, 5382, "north", 0, "08:00:00.013"); Add(4, room, 10764, "VEST", 0, "08:00:00.013", 1);
        Add(5, room, 1, null, -1); Add(6, gone, 1, "Gone", 2); Add(7, other, 1, "Side", 2);
        Add(8, room, null, "No values", 0); Add(9, room, 1, "Removed", 0, deleted:true);
        Add(10, room, 1, " A-B ", 1); Add(11, room, 1, "ab", 1);
        Add(12, room, 1, "ı", -1); Add(13, room, 1, "I", -1);
        foreach (var p in new[] {room, merged, other, gone})
        {
            var rows = await service.GetForPlaceAsync(p);
            cases.Add(new("Rows of " + p, new { kind="rows", places, readings=rr.Readings.Values, placeId=p },
                new { ids=rows.Select(x => x.Id).ToArray(), windows=await service.WindowsUsedAsync(p) }));
        }
        foreach (var da in new[] { false, true })
        foreach (var inches in new[] { false, true })
        foreach (var fahrenheit in new[] { false, true })
        {
            CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(da ? "da-DK" : "en-GB");
            using var lengths = Lengths.Scope(inches ? LengthUnit.Inches : LengthUnit.Centimetres);
            using var temperatures = Climate.Scope(fahrenheit ? TemperatureUnit.Fahrenheit : TemperatureUnit.Celsius);
            foreach (var (lux,c,h) in new (int,decimal,int)[]{(0,0m,0),(1,-17.85m,99),(107,0.05m,1),(108,-0.05m,10),(2152,19.5m,40),(2153,20m,60),(5381,2.25m,50),(5382,-39.95m,55),(10763,-40m,80),(10764,60m,100),(200000,59.95m,1)})
            {
                var inLux=Climate.LightToInput(lux); var inTemp=Climate.TemperatureToInput(c);
                cases.Add(new($"Units {da} {inches} {fahrenheit} {lux}",new {kind="units",da,inches,fahrenheit,lux,c,h},
                    new { light=Climate.Light(lux), temperature=Climate.Temperature(c), humidity=Climate.Humidity(h),
                        guess=LightGuess.For(lux).ToString(), inputLight=inLux.ToString("0.####",CultureInfo.InvariantCulture),
                        inputTemperature=inTemp.ToString("0.####",CultureInfo.InvariantCulture),
                        backLux=Climate.LightFromInput(inLux), backC=Climate.TemperatureFromInput(inTemp) }));
            }
        }
        var names = new[] { "NeedsPlace", "NeedsValue", "Future", "LuxRange", "TemperatureRange", "HumidityRange" };
        var resources = new System.Resources.ResourceManager("Stikling.Core.Resources.Shared", typeof(PlaceReading).Assembly);
        var problemNames = names.ToDictionary(x => resources.GetString("Reading" + x, CultureInfo.CurrentUICulture)!, x => x);
        foreach (var (n, v) in new (int,PlaceReading)[]{
            (1,new() { PlaceId=Guid.Empty, Day=Today.AddDays(1) }),
            (2,new() { PlaceId=room, Day=Today, Lux=-1, TemperatureC=-50.1m, HumidityPercent=101 }),
            (3,new() { PlaceId=room, Day=Today, Lux=200001, TemperatureC=60.1m, HumidityPercent=-1 }),
            (4,new() { PlaceId=room, Day=Today, Lux=0, TemperatureC=-50m, HumidityPercent=0 }),
            (5,new() { PlaceId=room, Day=Today, Lux=200000, TemperatureC=60m, HumidityPercent=100 }) })
        {
            cases.Add(new("Validation "+n, new { kind="validation",v.PlaceId,v.Day,today=Today,v.Lux,v.TemperatureC,v.HumidityPercent },
                new { problems=v.Validate(Today).Select(x => problemNames[x]).ToArray() }));
        }
        Check("room-readings-page.json", "Compare the page's own readings and window suggestions, then light and temperature in each unit.", cases);
    }
    [Fact]
    public void Room_reading_clocks_match_stored_json_and_the_invariant_sheet_input()
    {
        var cases = new List<Case>();
        foreach (var time in new string?[] {
            null, "", "00:00", "08:00", "8:0:1", "08:00:00", "008:00", "09:15:001",
            "00000000000000000000008:000", "008:000:000.000001", "23:59:59.9999999",
            "08:00:00.0", "08:00:00.", "08:00:00.12345678", "08:00:00.123456789012345",
            "03:04:05,1", "03:04:05,12345678", "03:04:05,12345674", "03:04:05,12345675",
            "07:03:04.12345665", "07:03:04.00000005", "08:00:00.99999999", "23:59:59.99999999",
            "0 AM", "0 PM", "00am", "00:15 AM", "00:15 PM", "12 AM", "12 PM", "13am", "13pm",
            "23:15 PM", "7pm", "7 PM", "7", "7:08 AM", "7:08:09.10pm", "7:08:09,10 PM",
            "08: 00", " 08 : 00", "08:00 ", " 08:00:00 ", "08 :00:  01",
            "08:00:00 .10", "08:00:00. 10", "008:00 PM", "08:000001:000000010",
            "08:00:00.00000001", "08:00:00,", "24:00", "00:60", "00:00:60", "-08:00", "+08:00",
            "٨:٠٠", "08:00Z", "08:00:00 AM", " 08:00 AM ", "AM 8:00", "AM8:00", "PM13:00",
            "PM 8", "8 AM:00", "8:00:00 pm", "8:00\tPM", "08:00:00\n", "08:00:00\u00A0",
            "08:00:00\u0000", "7:1:0 \u0000", "7:1:0\u0000 ", "7:1:0\u0000\u0000",
            "8:00p", "8:00a", "8:00P.M.", "8:00 a.m.", "8:00 pm pm", "PM 7:1:0 PM",
            "8:00:00,5 PM", "8:00:00,5000 AM", "08:00.5", "8:00.5pm", "8:00:00.5 AM",
            "8:00:00:5", "8.00", "8 00", "08:00+00:00", "8:00-03:00", "08:00:00, 1",
            "08:00:00 PM ", "\u008508:00:00", "7:1:0,PM", "7:1:0. AM",
            "7:01:0.5000000000000000000000001", "7:01:0.1234566499999999"
        })
        {
            TimeOnly? wire = null;
            var accepted = true;
            try
            {
                wire = JsonSerializer.Deserialize<TimeOnly?>(JsonSerializer.Serialize(time), JsonSerializerOptions.Web);
            }
            catch (JsonException)
            {
                accepted = false;
            }
            TimeOnly? form = TimeOnly.TryParse(time, CultureInfo.InvariantCulture, out var clock) ? clock : null;
            cases.Add(new($"Clock {cases.Count + 1}", new { time }, new { accepted, wire, form }));
        }
        Check("room-readings-clock-review.json", "Compare stored JSON and a typed clock with the two different web parsers.", cases);
    }
}
