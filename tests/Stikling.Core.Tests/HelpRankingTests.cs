using System.Text.RegularExpressions;
using Stikling.Core.Search;

namespace Stikling.Core.Tests;

public class HelpRankingTests
{
    private static readonly (string Question, string Answer)[] Items =
    [
        ("Where do I keep the backup?", "In Settings under Data you can export everything."),
        ("How do I water in winter?", "Less often. The backup of the plan is in the calendar."),
        ("Hvor gemmer jeg sikkerhedskopien?", "Under Indstillinger og Data kan du eksportere det hele."),
        ("Hvordan vander jeg om vinteren?", "Mindre ofte. Kopien af planen ligger i kalenderen."),
    ];

    [Fact]
    public void QuestionMatchesComeBeforeAnswerOnlyMatches()
    {
        // "backup" is in the question of item 0 and only in the answer of item 1. Item 2 matches
        // through "sikkerhedskopi" in its question, so it comes before item 1.
        Assert.Equal([0, 2, 1], HelpRanking.Rank("backup", Items));
    }

    [Fact]
    public void PrefixMatchOnly()
    {
        Assert.Equal([0, 1], HelpRanking.Rank("back", Items));
        Assert.Empty(HelpRanking.Rank("ackup", Items));
    }

    [Fact]
    public void EveryWordOfTheQueryMustMatch()
    {
        Assert.Equal([0], HelpRanking.Rank("backup keep", Items));
        Assert.Empty(HelpRanking.Rank("backup watering", Items));
    }

    [Fact]
    public void FoldingFindsAccentsAndCapitals()
    {
        // "eksportere" is only in the Danish answer, folded the same way.
        Assert.Equal([2], HelpRanking.Rank("eksportere", Items));
        Assert.Equal([2], HelpRanking.Rank("EKSPORTERE", Items));
        Assert.Equal([3], HelpRanking.Rank("vinter", Items));
    }

    [Fact]
    public void SynonymsFindTheOtherLanguage()
    {
        var items = new (string Question, string Answer)[]
        {
            ("Hvordan vander jeg?", "Mindre ofte."),
            ("Hvor gemmer jeg mine data?", "Du kan tage en sikkerhedskopi under Indstillinger."),
        };
        Assert.Equal([1], HelpRanking.Rank("backup", items));
        Assert.Equal([1], HelpRanking.Rank("settings", items));
        Assert.Equal([1], HelpRanking.Rank("sikkerhedskopi", items));
        Assert.Empty(HelpRanking.Rank("backups", items));
    }

    [Fact]
    public void EmptyQueryRanksNothing()
    {
        Assert.Empty(HelpRanking.Rank("", Items));
        Assert.Empty(HelpRanking.Rank(null, Items));
    }

    [Fact]
    public void TheSynonymsAreTheSameAsTheOnesInHelpJs()
    {
        var folder = new DirectoryInfo(AppContext.BaseDirectory);
        while (folder is not null && !File.Exists(Path.Combine(folder.FullName, "Stikling.slnx")))
            folder = folder.Parent;
        var script = File.ReadAllText(Path.Combine(folder!.FullName, "src", "Stikling.Web", "wwwroot", "js", "help.js"));

        var inScript = Regex.Matches(script, "\\[\"([^\"]+)\", \"([^\"]+)\"\\]")
            .Select(m => (m.Groups[1].Value, m.Groups[2].Value));

        Assert.Equal(SearchSynonyms.Pairs, inScript);
    }
}
