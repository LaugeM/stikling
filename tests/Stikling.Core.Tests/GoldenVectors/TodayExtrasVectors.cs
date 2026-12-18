using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Problems;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    private sealed record ExtrasCollection(JsonElement Settings, JsonElement[] Plants, JsonElement[] Problems);

    private static ExtrasCollection Extras(JsonElement[]? problems = null, JsonElement[]? plants = null) =>
        new(Json(new { id = UserSettings.SettingsId }), plants ?? [], problems ?? []);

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
        // Fifty or so at a time keeps each case readable
        foreach (var (chunk, texts) in SignTexts.Chunk(24).Select((texts, i) => (i + 1, texts)))
            yield return ($"spellings {chunk}", Extras([.. texts.Select((text, i) => Trouble(i + 1, [text]))]));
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
            foreach (var language in new[] { "en", "da" })
            {
                CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(language);
                CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                foreach (var problem in problems)
                    signs[problem.Id][language] = ProblemText.Signs(problem.KnownSigns);
                foreach (var plant in plants)
                    hands[plant.Id][language] = NeedsAHand.Line(plant);
            }
            CultureInfo.CurrentCulture = CultureInfo.InvariantCulture;
            CultureInfo.CurrentUICulture = CultureInfo.InvariantCulture;
            cases.Add(new(name, new { now = Now, collection }, new
            {
                problems = problems.Select(p => new
                {
                    id = p.Id, signs = signs[p.Id], daysLasted = ProblemText.DaysLasted(p, Today)
                }),
                hands = plants.Select(p => new { id = p.Id, en = hands[p.Id]["en"], da = hands[p.Id]["da"] })
            }));
        }
        Check("today-extras.json", "Problem signs and days lasted, and the needs-a-hand line, read from each collection.", cases);
    }
}
