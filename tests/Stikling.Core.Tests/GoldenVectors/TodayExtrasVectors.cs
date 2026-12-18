using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Problems;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    private sealed record ExtrasCollection(JsonElement Settings, JsonElement[] Problems);

    private static ExtrasCollection Extras(JsonElement[]? problems = null) =>
        new(Json(new { id = UserSettings.SettingsId }), problems ?? []);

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
            var ids = problems.Select(p => p.Id).ToList();
            var signs = ids.ToDictionary(id => id, id => new Dictionary<string, string>());
            foreach (var language in new[] { "en", "da" })
            {
                CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(language);
                CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                foreach (var problem in problems)
                    signs[problem.Id][language] = ProblemText.Signs(problem.KnownSigns);
            }
            CultureInfo.CurrentCulture = CultureInfo.InvariantCulture;
            CultureInfo.CurrentUICulture = CultureInfo.InvariantCulture;
            cases.Add(new(name, new { now = Now, collection }, new
            {
                problems = problems.Select(p => new
                {
                    id = p.Id, signs = signs[p.Id], daysLasted = ProblemText.DaysLasted(p, Today)
                })
            }));
        }
        Check("today-extras.json", "Problem signs and days lasted, read from each collection.", cases);
    }
}
