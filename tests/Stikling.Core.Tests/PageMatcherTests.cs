using Stikling.Core.Search;

namespace Stikling.Core.Tests;

public class PageMatcherTests
{
    private static readonly (string Title, string Words)[] Pages =
    [
        ("Map of the home", "map, kort, home map, floor plan, house, flat, layout"),
        ("Sikkerhedskopi", "sikkerhedskopi, backup, gem, gendan, eksport, kopi"),
        ("Rød alarm", "red, alert"),
        ("Planteordbog", "dictionary, names, latin"),
    ];

    [Fact]
    public void PrefixMatchFindsPage()
    {
        Assert.Equal([0], PageMatcher.Match("map", Pages));
        Assert.Equal([0], PageMatcher.Match("floor", Pages));
    }

    [Fact]
    public void EveryWordOfTheQueryMustMatch()
    {
        Assert.Equal([0], PageMatcher.Match("home map", Pages));
        Assert.Equal([0], PageMatcher.Match("kort house", Pages));
        Assert.Empty(PageMatcher.Match("map house plants", Pages));
    }

    [Fact]
    public void TitleMatchesRankAboveWordMatches()
    {
        // "names" is a word of the dictionary page, but the title "Planteordbog" does not match it;
        // a query that matches a title and a words list ranks the title first.
        var pages = new (string Title, string Words)[]
        {
            ("Backup", "export, save"),
            ("Save the backup", "copy"),
        };
        Assert.Equal([1, 0], PageMatcher.Match("backup save", pages));
    }

    [Fact]
    public void TiesKeepListOrder()
    {
        var pages = new (string Title, string Words)[]
        {
            ("Alpha home", "house"),
            ("Beta home", "house"),
        };
        Assert.Equal([0, 1], PageMatcher.Match("home", pages));
    }

    [Fact]
    public void FoldingFindsAccentsAndCapitals()
    {
        // "sikkerhedskopi" finds "Sikkerhedskopi" through its words, "rod" finds "Rød alarm" in the title.
        Assert.Equal([1], PageMatcher.Match("sikkerhedskopi", Pages));
        Assert.Equal([2], PageMatcher.Match("rod", Pages));
        Assert.Equal([2], PageMatcher.Match("RØD", Pages));
    }

    [Fact]
    public void NoMatchInsideAWord()
    {
        Assert.Empty(PageMatcher.Match("ort", Pages));
        Assert.Empty(PageMatcher.Match("loor", Pages));
    }

    [Fact]
    public void EmptyQueryMatchesNothing()
    {
        Assert.Empty(PageMatcher.Match("", Pages));
        Assert.Empty(PageMatcher.Match(null, Pages));
        Assert.Empty(PageMatcher.Match("   ", Pages));
    }
}
