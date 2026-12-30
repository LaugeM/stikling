using System.Globalization;
using Stikling.Core.Models;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Note_mention_picker_and_links_match_the_web()
    {
        var names = new[] { "Hoya", "Big Hoya", "Ahoya", "Hoya red", "Hoya 'Ruby'", "Hoya yellow", "Hoya green", "Fern", "Aalborg", "Ålegræs", "Gul åkande", "A\u030Ase" };
        var all = names.Select((n, i) => new MentionChoice(SubjectType.Plant, Id(i + 1), n, null)).ToArray();
        var picked = all.Select(c => new Mention { Id = c.Id, Kind = c.Kind, Name = c.Name }).ToArray();
        var cases = new List<Case>();
        foreach (var (label, text, caret) in new[] {
            ("email", "x@Hoya", 6), ("caret in the middle", "Pot: @ho beside it", 8),
            ("empty query is limited", "(@", 2), ("next line", "@Fern\nand", 9),
            ("Danish aa and the composed ring", "@ål", 3), ("decomposed ring in English", "@A\u030A", 3),
            ("over forty characters", "@" + new string('a', 41), 42),
            ("multiple names and a longer match", "@Hoya red / @Fern / @Hoya / @Fern.", 10),
            ("not part of a word", "me@Hoya or @Fernanda", 7),
            ("a long snippet", "One @Fern " + string.Join(" ", Enumerable.Repeat("grew", 25)) + "\nSecond line", 9)
        })
        {
            var language = label.StartsWith("Danish", StringComparison.Ordinal) ? "da" : "en";
            CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(language);
            var typing = Mentions.Typing(text, caret);
            cases.Add(new Case(label, new { names, text, caret, language }, new {
                start = typing?.Start, query = typing?.Query,
                choices = typing is { } t ? Mentions.Choose(t.Query, all).Select(c => c.Name).ToArray() : [],
                kept = Mentions.Keep(text, picked)?.Select(m => m.Name).ToArray() ?? [],
                snippet = Mentions.Snippet(text)
            }));
        }
        Check("note-mentions.json", "Typing, choosing and keeping links in a plant or propagation note, and its backlink snippet.", cases);
    }
}
