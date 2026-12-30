using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;
using Stikling.Core.Away;
using Stikling.Core.Crosses;
using Stikling.Core.Examples;
using Stikling.Core.Flowering;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Problems;
using Stikling.Core.Promises;
using Stikling.Core.Today;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    // The stores added later are left out of the file when a case has none of them
    private sealed record ExtrasCollection(JsonElement Settings, JsonElement[] Plants, JsonElement[] Problems)
    {
        [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
        public JsonElement[]? FloweringMarks { get; init; }

        [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
        public JsonElement[]? Pollen { get; init; }

        [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
        public JsonElement[]? Crosses { get; init; }

        [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
        public JsonElement[]? PutOffs { get; init; }

        [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
        public JsonElement[]? Propagations { get; init; }

        [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
        public JsonElement[]? Promises { get; init; }

        [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
        public JsonElement[]? PestCases { get; init; }

        [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
        public JsonElement[]? AwayStretches { get; init; }

        [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
        public JsonElement[]? SitterSheets { get; init; }
    }

    private static ExtrasCollection Extras(JsonElement[]? problems = null, JsonElement[]? plants = null,
        JsonElement[]? marks = null, JsonElement[]? pollen = null, JsonElement[]? crosses = null, JsonElement[]? putOffs = null,
        JsonElement[]? propagations = null, JsonElement[]? promises = null, bool? promisesOnToday = null,
        JsonElement[]? pestCases = null, JsonElement[]? stretches = null, JsonElement[]? sheets = null) =>
        new(Json(promisesOnToday is { } on ? new Dictionary<string, object> { ["id"] = UserSettings.SettingsId, ["promisesOnToday"] = on }
                : new Dictionary<string, object> { ["id"] = UserSettings.SettingsId }), plants ?? [], problems ?? [])
        {
            FloweringMarks = marks, Pollen = pollen, Crosses = crosses, PutOffs = putOffs, Propagations = propagations, Promises = promises, PestCases = pestCases, AwayStretches = stretches, SitterSheets = sheets
        };

    private static JsonElement ExamplePlant(Guid id) => Json(new { id });

    // Where the last backup was and whether the person was signed in are on the device, so a case gives both
    private static readonly (int? Ago, bool SignedIn)[] BackupInputs =
    [
        (null, false), (null, true), (0, false), (1, false), (29, false), (30, false), (31, false), (400, false),
        (-1, false), (-100, false), (30, true), (90, true)
    ];

    private static JsonElement Away(int n, int fromAgo, int untilAhead, string? kind = null, bool deleted = false)
    {
        var record = new Dictionary<string, object?>
        {
            ["id"] = Id(n), ["from"] = Today.AddDays(-fromAgo), ["until"] = Today.AddDays(untilAhead)
        };
        if (kind is not null)
            record["kind"] = kind;
        if (deleted)
            record["deletedAt"] = Now;
        return Json(record);
    }

    // The visits are left out when null, so the record has the pattern a new sheet starts with
    private static JsonElement Sheet(string? visits, string? id = null, bool deleted = false)
    {
        var record = new Dictionary<string, object?> { ["id"] = id ?? SitterSheet.SheetId.ToString() };
        if (visits is not null)
            record["visits"] = visits;
        if (deleted)
            record["deletedAt"] = Now;
        return Json(record);
    }

    private static JsonElement PestCaseOf(int n, string? planName, bool deleted = false)
    {
        var record = new Dictionary<string, object?> { ["id"] = Id(n), ["pest"] = "Thrips" };
        if (planName is not null)
            record["planName"] = planName;
        if (deleted)
            record["deletedAt"] = Now;
        return Json(record);
    }

    private static JsonElement Batch(int n, string? nickname, string stage = "Rooted", int initial = 5, int potted = 0, int failed = 0,
        int given = 0, int split = 0, bool deleted = false)
    {
        var record = new Dictionary<string, object?>
        {
            ["id"] = Id(n), ["stage"] = stage, ["initialCount"] = initial, ["pottedUpCount"] = potted, ["failedCount"] = failed,
            ["givenAwayCount"] = given, ["splitOffCount"] = split
        };
        if (nickname is not null)
            record["nickname"] = nickname;
        if (deleted)
            record["deletedAt"] = Now;
        return Json(record);
    }

    // The state is left out when it is null, so the record has the one a new promise is made with
    private static JsonElement Promised(int n, int subject, string? to, string? state = null, int madeAgo = 10, string of = "Propagation",
        int? count = null, bool deleted = false)
    {
        var record = new Dictionary<string, object?> { ["id"] = Id(n), ["of"] = of, ["subjectId"] = Id(subject), ["madeOn"] = Today.AddDays(-madeAgo) };
        if (to is not null)
            record["to"] = to;
        if (state is not null)
            record["state"] = state;
        if (count is { } units)
            record["count"] = units;
        if (deleted)
            record["deletedAt"] = Now;
        return Json(record);
    }

    private static JsonElement Bloomer(int n, string? genus, string? nickname = null, string? status = null,
        bool deleted = false, bool elsewhere = false, int? pottedWith = null)
    {
        var record = new Dictionary<string, object?> { ["id"] = Id(n) };
        if (nickname is not null)
            record["nickname"] = nickname;
        if (genus is not null)
            record["genus"] = genus;
        if (status is not null)
            record["status"] = status;
        if (elsewhere)
            record["livesElsewhere"] = true;
        if (pottedWith is { } host)
            record["pottedWithPlantId"] = Id(host);
        if (deleted)
            record["deletedAt"] = Now;
        return Json(record);
    }

    // A mark for plant n. The day it is for is told as the text it is stored as
    private static JsonElement Mark(int n, int plant, string? stage, string on, int? made = null, bool deleted = false)
    {
        var record = new Dictionary<string, object?> { ["id"] = Id(n), ["plantId"] = Id(plant), ["on"] = on };
        if (stage is not null)
            record["stage"] = stage;
        if (made is { } minutes)
            record["createdAt"] = Now.AddMinutes(minutes);
        if (deleted)
            record["deletedAt"] = Now;
        return Json(record);
    }

    private static string Ago(int days) => Today.AddDays(-days).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);

    private static JsonElement PollenOf(int n, int? fromPlant, string? fromName, string? genus, int? collectedAgo,
        string? keptIn = null, int? usedUpAgo = null, bool deleted = false)
    {
        var record = new Dictionary<string, object?> { ["id"] = Id(n) };
        if (fromPlant is { } plant)
            record["fromPlantId"] = Id(plant);
        if (fromName is not null)
            record["fromName"] = fromName;
        if (genus is not null)
            record["genus"] = genus;
        if (collectedAgo is { } collected)
            record["collectedOn"] = Today.AddDays(-collected);
        if (keptIn is not null)
            record["keptIn"] = keptIn;
        if (usedUpAgo is { } used)
            record["usedUpOn"] = Today.AddDays(-used);
        if (deleted)
            record["deletedAt"] = Now;
        return Json(record);
    }

    private static JsonElement Crossed(int n, int? pod, int ago, bool deleted = false)
    {
        var record = new Dictionary<string, object?> { ["id"] = Id(n), ["pollinatedOn"] = Today.AddDays(-ago) };
        if (pod is { } plant)
            record["podParentPlantId"] = Id(plant);
        if (deleted)
            record["deletedAt"] = Now;
        return Json(record);
    }

    private static JsonElement PutOffUntil(int n, string key, int daysAhead, bool deleted = false)
    {
        var record = new Dictionary<string, object?> { ["id"] = Id(n), ["key"] = key, ["until"] = Today.AddDays(daysAhead) };
        if (deleted)
            record["deletedAt"] = Now;
        return Json(record);
    }

    private static JsonElement Hands(int n, string?[]? marks, bool deleted = false)
    {
        var record = new Dictionary<string, object> { ["id"] = Id(n), ["nickname"] = $"Plant {n}" };
        if (marks is not null)
            record["needsAHand"] = marks;
        if (deleted)
            record["deletedAt"] = Now;
        return Json(record);
    }

    // A block of characters from one range, without spaces, as one mark, so its lower case line shows each letter
    private static string Letters(int from, int to) =>
        string.Concat(Enumerable.Range(from, to - from + 1).Select(char.ConvertFromUtf32)
            .Where(s => !char.IsWhiteSpace(s, 0) && !char.IsSurrogate(s, 0)));

    private static readonly (int From, int To)[] LetterBlocks =
    [
        (0xC0, 0xFF), (0x100, 0x17F), (0x180, 0x24F), (0x370, 0x3FF), (0x400, 0x52F), (0x531, 0x556), (0x10A0, 0x10CF),
        (0x1E00, 0x1FFF), (0x2160, 0x216F), (0x24B6, 0x24CF), (0x2C00, 0x2C5F), (0x2C60, 0x2C7F), (0x2C80, 0x2CFF),
        (0xA640, 0xA69F), (0xFF21, 0xFF3A), (0x10400, 0x1044F), (0x104B0, 0x104FF), (0x10C80, 0x10CFF),
        (0x118A0, 0x118FF), (0x1E900, 0x1E95F)
    ];

    // A date left out stays out of the record, so the rule sees the model's default
    private static JsonElement Trouble(int n, string[] signs, int? startedAgo = 10, int? closedAgo = null, bool deleted = false)
    {
        var record = new Dictionary<string, object> { ["id"] = Id(n), ["subjectId"] = Id(1), ["signs"] = signs };
        if (startedAgo is { } started)
            record["startedOn"] = Today.AddDays(-started);
        if (closedAgo is { } closed)
            record["closedOn"] = Today.AddDays(-closed);
        if (deleted)
            record["deletedAt"] = Now;
        return Json(record);
    }

    // Each text is the only sign on its own problem, so the expected text shows whether this version reads it as a sign
    private static readonly string[] SignTexts =
    [
        "Spots", "spots", "SPOTS", " Spots", "Spots ", "\tSpots\n", "\u00a0Spots", "\u2003Spots\u2003", "\u0085Spots", "\u001cSpots",
        "Spots\u001c", "\u200bSpots", "\ufeffSpots", "Spots\0", "Sp ots", "Sp\u0301ots", "Spots\ud800",
        "3", "03", " 3 ", "+3", "-1", "-3", "-16", "16", "17", "+16", "+00016", "0016", "017", "00000000000000000000003",
        "+0", "-0", "-00", "0", "00", "1e1", "3.0", "0x3", "\u0663", "\uff13", "\uff11\uff16", "1 6", "1\t6", "+ 3", "- 1", "+-3", "--3",
        "3\0", "\03", "3 \0", "1\0\0", "16\0", "3\n", "\n3", "3\u2003", "\u20033", "\u001c3", "3\u001c", "\u200b3", "3\u00a0", "\u00a03",
        "", "  ", "\0",
        "Spots,Drooping", "YellowLeaves,BrownTips", "Spots , Drooping", "Spots ,\tDrooping", "Spots,,Drooping", "Spots,", ",Spots",
        "Spots,Nope", "1,Spots", "Spots,1", "3,3", "1,0", "Spots, ,Drooping", "Spots , ",
        "Drooping,Sticky", "LeafDrop,Sticky", "Leggy,Edema", "Edema,Leggy,Spots", "Other,Curled", "Other,Other", "Spots,Spots",
        "YellowLeaves,YellowLeaves", "Curled,Sticky,Speckled", "PaleNewGrowth,LostVariegation", "LostVariegation,PaleNewGrowth",
        "RootRot,LeafDrop", "Sunburn,Edema", "Leggy,Sunburn,MushyStem", "Spots,LeafDrop,Other", "spots,Spots", "Spots,spots",
        "Spots,\u00a0Drooping", "Spots\u2003,Drooping", "Spots,\u001cDrooping", "Spots,Drooping\u0085", "Spots,Drooping,"
    ];

    private static IEnumerable<(string Name, ExtrasCollection Collection)> ExtrasCollections()
    {
        yield return ("empty collection", Extras());
        yield return ("known signs", Extras([
            Trouble(1, ["YellowLeaves", "Drooping", "RootRot"]),
            Trouble(2, ["Other"]),
            Trouble(3, ["BrownTips", "Spots", "LeafDrop", "MushyStem", "Sunburn", "Leggy", "Edema"]),
            Trouble(4, ["PaleLeaves", "PaleNewGrowth", "LostVariegation", "Speckled", "Sticky", "Curled"])]));
        yield return ("empty, unknown and repeated", Extras([
            Trouble(1, []),
            Trouble(2, ["Nonsense"]),
            Trouble(3, ["Edema", "FromANewerVersion", "LostVariegation"]),
            Trouble(4, ["Spots", "Spots", "Spots"]),
            Trouble(5, ["RootRot", "YellowLeaves"])]));
        yield return ("deleted problem is skipped", Extras([
            Trouble(1, ["Spots"], deleted: true),
            Trouble(2, ["Sticky"])]));
        yield return ("open and closed", Extras([
            Trouble(1, ["Spots"], startedAgo: 10),
            Trouble(2, ["Spots"], startedAgo: 10, closedAgo: 4),
            Trouble(3, ["Spots"], startedAgo: 3, closedAgo: 3),
            Trouble(4, ["Spots"], startedAgo: 3, closedAgo: 8),
            Trouble(5, ["Spots"], startedAgo: -4),
            Trouble(6, ["Spots"], startedAgo: 0),
            Trouble(7, ["Spots"], startedAgo: null),
            Trouble(8, ["Spots"], startedAgo: null, closedAgo: 2)]));
        yield return ("no marks", Extras(plants: [
            Hands(1, null),
            Hands(2, []),
            Hands(3, ["Heavy"], deleted: true),
            Hands(4, ["High up"])]));
        yield return ("marks as written", Extras(plants: [
            Hands(1, ["High up", "Hanging", "Heavy"]),
            Hands(2, ["Dæk Ø Å", "ÆØÅ"]),
            Hands(3, ["I", "II", "Iris"]),
            Hands(4, ["Under the stairs"])]));
        yield return ("blanks", Extras(plants: [
            Hands(1, [""]),
            Hands(2, ["   "]),
            Hands(3, ["\t", "\n", "\u00a0", "\u0085", "\u2003", "\u3000"]),
            Hands(4, ["", "High up", " "]),
            Hands(5, ["\u001c"]),
            Hands(6, ["\u200b"]),
            Hands(7, ["\0"]),
            Hands(8, ["\u001c", "\u200b", "\ufeff"])]));
        yield return ("spacing", Extras(plants: [
            Hands(1, ["  High   up  "]),
            Hands(2, ["High\tup"]),
            Hands(3, ["High\u00a0up"]),
            Hands(4, ["\tHigh up\t"]),
            Hands(5, ["High \u00a0 up"]),
            Hands(6, ["High\u2003 up"]),
            Hands(7, [" \u0085High\n up\u3000 "]),
            Hands(8, ["High\u001c up"]),
            Hands(9, ["High \u200b up"])]));
        yield return ("repeats differing in case and spacing", Extras(plants: [
            Hands(1, ["High up", "high  up", " HIGH UP ", "Heavy"]),
            Hands(2, ["Hanging", "hanging", "Hanging"]),
            Hands(3, ["heavy", "Heavy", "HEAVY"]),
            Hands(4, ["High up", "High\tup"]),
            Hands(5, ["High up", "High\u00a0up"]),
            Hands(6, ["Æble", "æble", "ÆBLE"]),
            Hands(7, ["Øre", "øre", "ØRE", "Åben", "åben", "ÅBEN"]),
            Hands(8, ["Low", "High up", "low", "high up", "LOW"])]));
        yield return ("nulls in the list", Extras(plants: [
            Hands(1, [null]),
            Hands(2, [null, "Heavy", null, "heavy"]),
            Hands(3, [null, " ", null]),
            Hands(4, ["High up", null])]));
        yield return ("repeats of odd letters", Extras(plants: [
            Hands(1, ["\u0131", "I"]),
            Hands(2, ["I", "i"]),
            Hands(3, ["\u0130", "i"]),
            Hands(4, ["\u0130", "\u0130"]),
            Hands(5, ["\u017f", "S", "s"]),
            Hands(6, ["\u00b5", "\u03bc", "\u039c"]),
            Hands(7, ["\u00df", "SS", "ss"]),
            Hands(8, ["\u1e9e", "\u00df"]),
            Hands(9, ["\u01c5", "\u01c6", "\u01c4"]),
            Hands(10, ["\u01c8", "\u01c9", "\u01c7"]),
            Hands(11, ["\u03a3", "\u03c2", "\u03c3"]),
            Hands(12, ["\u212a", "K", "k"]),
            Hands(13, ["\u1e9b", "\u1e60", "\u1e61"]),
            Hands(14, ["\U00010428", "\U00010400"]),
            Hands(15, ["\u00e5", "a\u030a", "\u00c5"]),
            Hands(16, ["Stra\u00dfe", "STRASSE", "STRA\u1e9eE"]),
            Hands(17, ["\u1c80", "\u0412", "\u0432"]),
            Hands(18, ["\u0345", "\u0399", "\u03b9", "\u1fbe"])]));
        yield return ("lower case of odd letters", Extras(plants: [
            Hands(1, ["I\u0130\u0131i"]),
            Hands(2, ["\u00c6\u00d8\u00c5 \u00e6\u00f8\u00e5"]),
            Hands(3, ["\u03a3", "\u0391\u03a3", "\u0391\u03a3 \u0391\u03a3\u0391", "\u03c2"]),
            Hands(4, ["\u1e9e", "STRA\u1e9eE"]),
            Hands(5, ["\u01c5\u01c8\u01cb\u01f2"]),
            Hands(6, ["\u212a\u212b\u2126"]),
            Hands(7, ["\U00010400\U00010427"]),
            Hands(8, ["\u00df\u017f\u00b5\u0149\u01f0\u1e96"])]));
        yield return ("lower case by block", Extras(plants: [.. LetterBlocks.Select((b, i) => Hands(i + 1, [Letters(b.From, b.To)]))]));
        yield return ("pollen offered to flowering plants", Extras(
            plants: [Bloomer(1, "Hoya", "Alpha"), Bloomer(2, "hoya", "Beta"), Bloomer(3, "Hoya", "Gamma"), Bloomer(4, "Ficus", "Delta"),
                Bloomer(5, "Hoya", "Donor"), Bloomer(6, "Hoya", "Quiet")],
            marks: [Mark(1, 1, "Buds", Ago(10)), Mark(2, 2, "InFlower", Ago(3)), Mark(3, 3, "Buds", Ago(20)),
                Mark(4, 3, "InFlower", Ago(15)), Mark(5, 3, "Done", Ago(2)), Mark(6, 4, "Buds", Ago(5)), Mark(7, 5, "InFlower", Ago(1))],
            pollen: [PollenOf(1, null, "Typed donor", "Hoya", 20, "Freezer"), PollenOf(2, 5, null, null, 40, "Fridge"),
                PollenOf(3, null, "Cellar", " HOYA ", 3, "Room"), PollenOf(4, null, "Spent", "Hoya", 30, usedUpAgo: 1),
                PollenOf(5, 1, null, "Hoya", 8), PollenOf(6, null, "Removed", "Hoya", 2, deleted: true)]));
        yield return ("names put the matches in order", Extras(
            plants: [Bloomer(1, "Hoya", "beta"), Bloomer(2, "Hoya", "Alpha"), Bloomer(3, "Hoya", "alpha"), Bloomer(4, "Hoya", "Zulu"),
                Bloomer(5, "Hoya"), Bloomer(6, "Hoya", "  Mid ")],
            marks: [.. Enumerable.Range(1, 6).Select(n => Mark(n, n, "Buds", Ago(n)))],
            pollen: [PollenOf(1, null, "Someone", "Hoya", 5)]));
        yield return ("how a flowering is worked out", Extras(
            plants: [.. Enumerable.Range(1, 12).Select(n => Bloomer(n, "Hoya", $"Plant {n:00}"))],
            marks: [
                Mark(1, 1, "Buds", Ago(121)), Mark(2, 1, "InFlower", Ago(120)),
                Mark(3, 2, "Buds", Ago(121)),
                Mark(4, 3, "Buds", Ago(400)), Mark(5, 3, "InFlower", Ago(399)),
                Mark(6, 4, "Buds", Ago(366)), Mark(7, 4, "Buds", Ago(10)),
                Mark(8, 5, "Done", Ago(30)), Mark(9, 5, "Buds", Ago(10)),
                Mark(10, 6, "Buds", Ago(60)), Mark(11, 6, "Buds", Ago(50)), Mark(12, 6, "Buds", Ago(40)),
                Mark(13, 7, "Buds", Ago(60)), Mark(14, 7, "InFlower", Ago(50)), Mark(15, 7, "Buds", Ago(40)),
                Mark(16, 8, "InFlower", Ago(9), made: 2), Mark(17, 8, "Buds", Ago(9), made: 1),
                Mark(18, 9, "Buds", Ago(30)), Mark(19, 9, "Done", Ago(20)), Mark(20, 9, "Done", Ago(20), made: 5),
                Mark(21, 10, "Buds", Ago(10)), Mark(22, 10, "Sparkling", Ago(5)), Mark(23, 10, null, Ago(4)),
                Mark(24, 11, "Buds", Ago(10), deleted: true), Mark(25, 11, "Done", Ago(1), deleted: true),
                Mark(26, 12, "Buds", Today.AddMonths(-2).ToString("yyyy-MM", CultureInfo.InvariantCulture)),
                Mark(27, 12, "InFlower", Today.AddMonths(-1).ToString("yyyy-MM", CultureInfo.InvariantCulture))],
            pollen: [PollenOf(1, null, "Someone", "Hoya", 5)]));
        yield return ("flowering days: loose dates and stages as stored", Extras(
            plants: [.. Enumerable.Range(1, 7).Select(n => Bloomer(n, "Hoya", $"Plant {n:00}"))],
            marks: [
                Mark(1, 1, "InFlower", Today.ToString("yyyy-MM", CultureInfo.InvariantCulture)),
                Mark(2, 2, "Buds", Today.ToString("yyyy", CultureInfo.InvariantCulture)),
                Mark(3, 3, "Buds", Ago(5)), Mark(4, 3, "1", Ago(4)),
                Mark(5, 4, "0", Ago(5)), Mark(6, 4, " Buds", Ago(4)),
                Mark(7, 5, "buds", Ago(3)),
                Mark(8, 6, "InFlower,Buds", Ago(3)),
                Mark(9, 7, "Buds", Ago(5)), Mark(10, 7, "2", Ago(4))],
            pollen: [PollenOf(1, null, "Someone", "Hoya", 5)]));
        yield return ("crosses and put offs hide the card", Extras(
            plants: [Bloomer(1, "Hoya", "Plant 01"), Bloomer(2, "Hoya", "Plant 02"), Bloomer(3, "Hoya", "Plant 03"),
                Bloomer(4, "Hoya", "Plant 04"), Bloomer(5, "Hoya", "Plant 05"), Bloomer(6, "Hoya", "Plant 06"),
                Bloomer(7, "Hoya", "Plant 07"), Bloomer(8, "Hoya", "Plant 08")],
            marks: [.. Enumerable.Range(1, 8).Select(n => Mark(n, n, "Buds", Ago(10)))],
            pollen: [PollenOf(1, null, "Someone", "Hoya", 5)],
            crosses: [Crossed(1, 1, 10), Crossed(2, 2, 11), Crossed(3, 3, 9), Crossed(4, 4, 10, deleted: true), Crossed(5, null, 10)],
            putOffs: [PutOffUntil(1, PutOffs.Pollen(Id(5), Today.AddDays(-10)), 1),
                PutOffUntil(2, PutOffs.Pollen(Id(6), Today.AddDays(-10)), 0),
                PutOffUntil(3, PutOffs.Pollen(Id(7), Today.AddDays(-10)), 7, deleted: true),
                PutOffUntil(4, PutOffs.Pollen(Id(8), Today.AddDays(-9)), 7),
                PutOffUntil(5, PutOffs.Pollen(Id(4), Today.AddDays(-10)), 365)]));
        // A year-long skip follows the start of this one flowering, not all flowers on this plant or its genus.
        yield return ("not this flowering leaves the next flowering and the other plant", Extras(
            plants: [Bloomer(1, "Hoya", "Flowering again"), Bloomer(2, "Hoya", "Still the same buds"), Bloomer(3, "Hoya", "Another plant")],
            marks: [Mark(1, 1, "Buds", Ago(10)), Mark(2, 1, "Done", Ago(5)), Mark(3, 1, "Buds", Ago(1)),
                Mark(4, 2, "Buds", Ago(10)), Mark(5, 2, "InFlower", Ago(1)), Mark(6, 3, "Buds", Ago(10))],
            pollen: [PollenOf(1, null, "Donor", "Hoya", 12)],
            putOffs: [PutOffUntil(1, PutOffs.Pollen(Id(1), Today.AddDays(-10)), 365),
                PutOffUntil(2, PutOffs.Pollen(Id(2), Today.AddDays(-10)), 365)]));
        yield return ("plants that are not in the collection", Extras(
            plants: [Bloomer(1, "Hoya", "Here"), Bloomer(2, "Hoya", "Died", status: "Died"), Bloomer(3, "Hoya", "Elsewhere", elsewhere: true),
                Bloomer(4, "Hoya", "Potted", pottedWith: 1), Bloomer(5, null, "No genus"), Bloomer(6, "  ", "Blank genus"),
                Bloomer(7, "Hoya", "Deleted", deleted: true), Bloomer(8, "Hoya", "Sold", status: "Sold"), Bloomer(9, "Hoya", "Given", status: "GivenAway")],
            marks: [.. Enumerable.Range(1, 9).Select(n => Mark(n, n, "Buds", Ago(10)))],
            pollen: [PollenOf(1, null, "Someone", "Hoya", 5)]));
        yield return ("who the pollen came from", Extras(
            plants: [Bloomer(1, "Hoya", "Flowering"), Bloomer(2, "Hoya"), Bloomer(3, "Hoya", "Gone", deleted: true),
                Bloomer(4, "Hoya", "Late donor", status: "Died"), Bloomer(5, null, "Other genus donor")],
            marks: [Mark(1, 1, "InFlower", Ago(2))],
            pollen: [PollenOf(1, 2, "Kept name", null, 1), PollenOf(2, 3, null, "Hoya", 2), PollenOf(3, 3, "Kept beside id", "Hoya", 3),
                PollenOf(4, null, "   ", "Hoya", 4), PollenOf(5, null, "  Typed with space \t", "Hoya", 5),
                PollenOf(6, 4, null, null, 6), PollenOf(7, 5, null, null, 7), PollenOf(8, null, "No genus", null, 8),
                PollenOf(9, null, "Empty genus", "", 9), PollenOf(10, 5, "Empty genus, plant has one", "", 10),
                PollenOf(11, null, null, "Hoya", 11)]));
        yield return ("how long ago pollen was collected", Extras(
            plants: [Bloomer(1, "Hoya", "Flowering")],
            marks: [Mark(1, 1, "Buds", Ago(1))],
            pollen: [.. new[] { 0, 1, 2, 13, 14, 15, 20, 21, 28, 41, 55, 59, 60, 61, 75, 90, 91, 100, 152, 365, 700, 729, 730, 731, 1000, 4000 }
                .Select((ago, i) => PollenOf(i + 1, null, $"From {ago} days", "Hoya", ago, (i % 4) switch { 0 => "Freezer", 1 => "Fridge", 2 => "Room", _ => "Cellar" })),
                PollenOf(27, null, "In the future", "Hoya", -3), PollenOf(28, null, "Without a day", "Hoya", null)]));
        var batches = new[]
        {
            Batch(1, "Pothos"), Batch(2, "Alpha", initial: 3, given: 3), Batch(3, "Fig", stage: "Started"), Batch(4, "Monstera"),
            Batch(5, "Deleted", deleted: true), Batch(6, "Finished", stage: "Done"), Batch(7, "Zed", initial: 4, potted: 1, split: 1),
            Batch(8, "beta"), Batch(9, "Every one gone", initial: 4, potted: 1, failed: 1, given: 1, split: 1), Batch(10, "Failed", stage: "Failed")
        };
        var promised = new[]
        {
            Promised(1, 1, "Anna", "Reserved", 10), Promised(2, 1, " anna ", "Reserved", 5), Promised(3, 1, "Ben", "Reserved", 8),
            Promised(4, 1, "Cleo", "Asked", 3), Promised(5, 1, "Dave", "HandedOver", 2), Promised(6, 1, "Eve", "Reserved", 1, deleted: true),
            Promised(7, 2, "Fay"), Promised(8, 3, "Gus"), Promised(9, 4, "  "), Promised(10, 4, null),
            Promised(11, 5, "Hal"), Promised(12, 6, "Ida"), Promised(13, 7, "Jo", "Whatever"), Promised(14, 7, "Kit", of: "Somewhere"),
            Promised(15, 7, "Lou", "Sold"), Promised(16, 8, "Bo", of: "Plant"), Promised(17, 8, "Mia", "OwedBack"),
            Promised(18, 9, "Ned"), Promised(19, 10, "Oda")
        };
        var upcoming = new[] { Away(1, -3, 10), Away(2, -20, -15) };
        yield return ("upcoming trip in three days", Extras(stretches: upcoming));
        yield return ("upcoming trip in seven days", Extras(stretches: [Away(1, -7, 10)]));
        yield return ("no upcoming trip in eight days", Extras(stretches: [Away(1, -8, 12)]));
        yield return ("quiet time is not an upcoming trip", Extras(stretches: [Away(1, -2, 5, "Quiet")]));
        yield return ("first of two upcoming trips", Extras(stretches: [Away(1, -6, 9), Away(2, -2, 4)]));
        yield return ("an upcoming trip is not mentioned while away", Extras(stretches: [Away(1, 2, 3), Away(2, -5, 8)]));
        yield return ("an upcoming trip is not mentioned in quiet time", Extras(stretches: [Away(1, 2, 3, "Quiet"), Away(2, -5, 8)]));
        yield return ("upcoming trips that touch are one", Extras(stretches: [Away(1, -2, 5), Away(2, -5, 9)]));
        yield return ("upcoming trip that was deleted", Extras(stretches: [Away(1, -2, 5, deleted: true)]));
        yield return ("backup with nothing", Extras());
        yield return ("backup with only deleted records", Extras(plants: [Bloomer(1, null, "Gone", deleted: true)],
            propagations: [Batch(1, "Gone", deleted: true)]));
        yield return ("backup with only the example", Extras(
            // In the order the store lists them, which is by id
            plants: [ExamplePlant(ExampleFamily.YoungPlantId), ExamplePlant(ExampleFamily.MotherId)],
            propagations: [Json(new { id = ExampleFamily.CurrentCuttingId }), Json(new { id = ExampleFamily.FirstCuttingId })]));
        yield return ("backup with part of the example", Extras(plants: [ExamplePlant(ExampleFamily.MotherId)]));
        yield return ("backup with the example and my own plant", Extras(
            plants: [ExamplePlant(ExampleFamily.MotherId), Bloomer(1, null, "Mine")]));
        yield return ("backup with the example and my own cutting", Extras(
            plants: [ExamplePlant(ExampleFamily.MotherId)], propagations: [Batch(1, "Mine")]));
        yield return ("backup with a plant that is gone", Extras(plants: [Bloomer(1, null, "Died", status: "Died")]));
        yield return ("backup with only a cutting", Extras(propagations: [Batch(1, "Mine")]));
        yield return ("backup with a plant", Extras(plants: [Bloomer(1, null, "Mine")]));
        var trip = new[] { Away(1, 4, 20) };
        yield return ("visits with no sheet saved", Extras(stretches: trip));
        foreach (var pattern in new[] { "None", "EveryDay", "EveryTwoDays", "EveryThreeDays", "TwiceAWeek", "Weekly", "everyday", "WEEKLY" })
            yield return ($"visits {pattern}", Extras(stretches: trip, sheets: [Sheet(pattern)]));
        yield return ("visits when the sheet has no pattern", Extras(stretches: trip, sheets: [Sheet(null)]));
        yield return ("visits with the sheet deleted", Extras(stretches: trip, sheets: [Sheet("Weekly", deleted: true)]));
        yield return ("visits with a sheet under another id", Extras(stretches: trip, sheets: [Sheet("Weekly", id: Id(1).ToString())]));
        yield return ("visits only count trips that are on", Extras(stretches: [Away(1, 40, -30), Away(2, -3, 10), Away(3, 40, -2, deleted: true)],
            sheets: [Sheet("EveryDay")]));
        yield return ("visits not for quiet time", Extras(stretches: [Away(1, 4, 20, "Quiet")], sheets: [Sheet("EveryDay")]));
        yield return ("visits count the trip without the quiet time round it", Extras(stretches: [Away(1, 10, -2, "Quiet"), Away(2, 4, 5),
            Away(3, -5, 12, "Quiet")], sheets: [Sheet("EveryDay")]));
        yield return ("visits of two trips that touch", Extras(stretches: [Away(1, 10, 3), Away(2, -3, 9)], sheets: [Sheet("EveryThreeDays")]));
        yield return ("visits of a short trip", Extras(stretches: [Away(1, 0, 1)], sheets: [Sheet("EveryDay")]));
        yield return ("visits of a trip of two days", Extras(stretches: [Away(1, 0, 2)], sheets: [Sheet("EveryDay")]));
        yield return ("visits of a long trip", Extras(stretches: [Away(1, 30, 300)], sheets: [Sheet("TwiceAWeek")]));
        yield return ("name of the plan a case was started on", Extras(pestCases: [
            PestCaseOf(1, null), PestCaseOf(2, "Neem oil"), PestCaseOf(3, ""), PestCaseOf(4, "  Spaced   out  "), PestCaseOf(5, "Sæbe & Åbent {0}"),
            PestCaseOf(6, "Deleted", deleted: true), PestCaseOf(7, "Done\twith\nlines"), PestCaseOf(8, "\u00e9\u0301 \ud83c\udf3f")]));
        yield return ("cuttings started and what is left", Extras(propagations: [
            Json(new { id = Id(1) }),
            Batch(2, "Fresh", "Started", initial: 6),
            Batch(3, "Some potted up", initial: 6, potted: 2, failed: 1),
            Batch(4, "Some given away", initial: 6, given: 2),
            Batch(5, "Split off", initial: 8, split: 3),
            Batch(6, "All of it", initial: 8, potted: 1, failed: 2, given: 1, split: 3, stage: "Done"),
            Batch(7, "More than there was", initial: 2, potted: 2, failed: 2, split: 1, stage: "Failed"),
            Batch(8, "Deleted", initial: 4, deleted: true),
            Json(new { id = Id(9), initialCount = 0 }),
            Json(new { id = Id(10), initialCount = 12, splitOffCount = 12 })]));
        yield return ("promised cuttings that have rooted", Extras(propagations: batches, promises: promised, promisesOnToday: true));
        yield return ("promised cuttings with the line off", Extras(propagations: batches, promises: promised, promisesOnToday: false));
        yield return ("promised cuttings with the setting missing", Extras(propagations: batches, promises: promised));
        yield return ("who the cuttings are held for", Extras(
            propagations: [Batch(1, "One"), Batch(2, "Two"), Batch(3, "Three"), Batch(4, "Four")],
            promises: [Promised(1, 1, "Åse", madeAgo: 5), Promised(2, 1, "åse", madeAgo: 4), Promised(3, 1, "Ægir", madeAgo: 9),
                Promised(4, 1, "ÆGIR", madeAgo: 3), Promised(5, 1, "Straße", madeAgo: 2), Promised(6, 1, "STRASSE", madeAgo: 1),
                Promised(7, 2, "Same day b", madeAgo: 4), Promised(8, 2, "Same day a", madeAgo: 4), Promised(9, 2, "Earlier", madeAgo: 6),
                Promised(10, 3, "\tTabbed\n", madeAgo: 2), Promised(11, 3, "Tabbed", madeAgo: 1), Promised(12, 3, "Open first", "Asked", madeAgo: 1),
                Promised(13, 3, "A very long name that is kept whole however long it is", count: 3),
                Promised(14, 4, "Aegir", madeAgo: 8), Promised(15, 4, "Ægir", madeAgo: 7), Promised(16, 4, "Ægir", madeAgo: 6),
                Promised(17, 4, "e\u0301", madeAgo: 5), Promised(18, 4, "\u00e9", madeAgo: 4), Promised(19, 4, "e", madeAgo: 3),
                Promised(20, 4, "i", madeAgo: 2), Promised(21, 4, "I", madeAgo: 1)],
            promisesOnToday: true));
        // Fifty or so at a time keeps each case readable
        foreach (var (chunk, texts) in SignTexts.Chunk(24).Select((texts, i) => (i + 1, texts)))
            yield return ($"spellings {chunk}", Extras([.. texts.Select((text, i) => Trouble(i + 1, [text]))]));
    }

    // As the page does: the pollen store resolves each parent, and the plants are the ones not deleted
    private static IReadOnlyList<FlowerMatch> FlowerMatches(ExtrasCollection collection, IReadOnlyList<Plant> plants)
    {
        var byId = plants.ToDictionary(p => p.Id);
        var pollen = (collection.Pollen ?? []).Select(Read<Pollen>).Where(p => !p.IsDeleted)
            .OrderBy(p => p.IsUsedUp).ThenByDescending(p => p.CollectedOn)
            .Select(p => new PollenView(p, ParentRef.Of(p.FromPlantId, p.FromName, byId))).ToList();
        var marks = (collection.FloweringMarks ?? []).Select(Read<FloweringMark>).Where(m => !m.IsDeleted).ToList();
        var crosses = (collection.Crosses ?? []).Select(Read<Cross>).Where(c => !c.IsDeleted).ToList();
        var putOffs = PutOffs.From((collection.PutOffs ?? []).Select(Read<PutOff>), Today);
        return PollenMatches.For(plants, marks, pollen, putOffs, Today, crosses);
    }

    // What the page decides about a backup reminder once the device has told it the last backup and the sign-in:
    // null for none, "never", or the days since the last one
    private static object? BackupReminder(IReadOnlyList<Plant> plants, IReadOnlyList<Propagation> propagations, DateOnly? last, bool signedIn)
    {
        if (plants.Count == 0 && propagations.Count == 0)
            return null;
        if (plants.All(p => ExampleFamily.IsExample(p.Id)) && propagations.All(p => ExampleFamily.IsExample(p.Id)))
            return null;
        if (signedIn)
            return null;
        return TodayBoard.DaysSinceBackup(last, Today) switch
        {
            null => "never",
            >= 30 and var days => days,
            _ => null
        };
    }

    // As the page does: the visit days of the trip that is on, from the sheet or its defaults
    private static IReadOnlyList<DateOnly> Visits(ExtrasCollection collection)
    {
        var stretches = (collection.AwayStretches ?? []).Select(Read<AwayStretch>).Where(s => !s.IsDeleted).ToList();
        var sheet = (collection.SitterSheets ?? []).Select(Read<SitterSheet>).Where(s => !s.IsDeleted)
            .FirstOrDefault(s => s.Id == SitterSheet.SheetId) ?? new SitterSheet();
        return AwayTime.Current(stretches, Today) is { Kind: AwayKind.Away } now
            ? SitterVisits.Dates(sheet.Visits, now.Trip.From, now.Trip.Until)
            : [];
    }

    // As the page does: the promises are only read when the line is on
    private static IReadOnlyList<RootedReservation> Reservations(ExtrasCollection collection)
    {
        var propagations = (collection.Propagations ?? []).Select(Read<Propagation>).Where(p => !p.IsDeleted).ToList();
        var on = Read<UserSettings>(collection.Settings).PromisesOnToday == true;
        var promises = on ? (collection.Promises ?? []).Select(Read<Promise>).Where(p => !p.IsDeleted).ToList() : [];
        return PromiseRules.RootedReservations(propagations, promises);
    }

    [Fact]
    public void TodayExtras()
    {
        var cases = new List<Case>();
        foreach (var (name, collection) in ExtrasCollections())
        {
            var problems = collection.Problems.Select(Read<Problem>).Where(p => !p.IsDeleted).ToList();
            var plants = collection.Plants.Select(Read<Plant>).Where(p => !p.IsDeleted).ToList();
            var ids = problems.Select(p => p.Id).ToList();
            var signs = ids.ToDictionary(id => id, id => new Dictionary<string, string>());
            var hands = plants.ToDictionary(p => p.Id, p => new Dictionary<string, string?>());
            var matches = FlowerMatches(collection, plants);
            var reservations = Reservations(collection);
            var matchTexts = matches.ToDictionary(m => m.Plant.Id, m => new Dictionary<string, (string[] Titles, string[] Lines)>());
            foreach (var language in new[] { "en", "da" })
            {
                CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(language);
                CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                foreach (var problem in problems)
                    signs[problem.Id][language] = ProblemText.Signs(problem.KnownSigns);
                foreach (var plant in plants)
                    hands[plant.Id][language] = NeedsAHand.Line(plant);
                var byId = plants.ToDictionary(p => p.Id);
                foreach (var match in matches)
                    matchTexts[match.Plant.Id][language] = (
                        [.. match.Pollen.Select(p => ParentRef.Of(p.Pollen.FromPlantId, p.Pollen.FromName, byId).Name)],
                        [.. match.Pollen.Select(p => PollenService.Line(p.Pollen, Today))]);
            }
            CultureInfo.CurrentCulture = CultureInfo.InvariantCulture;
            CultureInfo.CurrentUICulture = CultureInfo.InvariantCulture;
            var backups = name.StartsWith("backup ", StringComparison.Ordinal) ? BackupInputs : null;
            var stretches = (collection.AwayStretches ?? []).Select(Read<AwayStretch>).Where(s => !s.IsDeleted).ToList();
            var upcoming = AwayTime.Current(stretches, Today) is null ? AwayTime.Upcoming(stretches, Today) : null;
            var expected = JsonSerializer.SerializeToNode(new
            {
                problems = problems.Select(p => new
                {
                    id = p.Id, signs = signs[p.Id], daysLasted = ProblemText.DaysLasted(p, Today)
                }),
                hands = plants.Select(p => new { id = p.Id, en = hands[p.Id]["en"], da = hands[p.Id]["da"] }),
                flowerMatches = matches.Select(m => new
                {
                    plant = m.Plant.Id,
                    stage = m.Stage,
                    since = m.Since,
                    pollen = m.Pollen.Select(p => p.Pollen.Id),
                    titles = new { en = matchTexts[m.Plant.Id]["en"].Titles, da = matchTexts[m.Plant.Id]["da"].Titles },
                    lines = new { en = matchTexts[m.Plant.Id]["en"].Lines, da = matchTexts[m.Plant.Id]["da"].Lines }
                }),
                upcoming = upcoming is null ? null : new { from = upcoming.From, until = upcoming.Until },
                visits = Visits(collection),
                pestCases = (collection.PestCases ?? []).Select(Read<PestCase>).Where(c => !c.IsDeleted)
                    .Select(c => new { id = c.Id, planName = c.PlanName }),
                propagations = (collection.Propagations ?? []).Select(Read<Propagation>).Where(p => !p.IsDeleted)
                    .Select(p => new { id = p.Id, startedCount = p.StartedCount, remainingCount = p.RemainingCount }),
                promised = reservations.Select(r => new
                {
                    propagation = r.Propagation.Id,
                    promises = r.Promises.Select(p => p.Id),
                    names = PromiseRules.ReservedNames(r.Promises, PromiseOf.Propagation, r.Propagation.Id)
                })
            }, Format)!.AsObject();
            if (backups is not null)
            {
                var propagations = (collection.Propagations ?? []).Select(Read<Propagation>).Where(p => !p.IsDeleted).ToList();
                expected["backup"] = JsonSerializer.SerializeToNode(backups.Select(b => BackupReminder(
                    plants, propagations, b.Ago is { } ago ? Today.AddDays(-ago) : null, b.SignedIn)), Format);
            }
            var input = backups is null
                ? (object)new { now = Now, collection }
                : new
                {
                    now = Now, collection,
                    backupInputs = backups.Select(b => new { lastBackup = b.Ago is { } ago ? Today.AddDays(-ago) : (DateOnly?)null, signedIn = b.SignedIn })
                };
            cases.Add(new(name, input, expected));
        }
        Check("today-extras.json", "Problem signs and days lasted, the needs-a-hand line, the pollen offered to plants in flower and the rooted cuttings promised to someone, how many cuttings were started and are left, the name of the plan on a pest case, the days a plant-sitter comes by, the trip coming up and whether a backup is due, read from each collection.", cases);
    }
}
