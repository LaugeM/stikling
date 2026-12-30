using System.Text;
using Stikling.Core.Models;
using Stikling.Core.Text;

namespace Stikling.Core.Search;

/// <summary>
/// Everything that can be searched, read once. <see cref="Find"/> then runs in memory, so it can be
/// called on every keystroke.
/// </summary>
public sealed class SearchIndex
{
    /// <summary>Where else than in its name a record can match, like a tag, its number or its notes.</summary>
    internal sealed record Extra(Func<string, bool> Matches, string Reason, bool IsNotes = false);

    /// <summary>A record that is found by its names, with the places beyond them that count.</summary>
    internal sealed record Doc(SearchItem Item, string Names, IReadOnlyList<Extra> Extras)
    {
        public string FoldedTitle { get; } = SearchText.Fold(Item.Title);
    }

    /// <summary>A note, with its text folded once and the places beyond the text that count.</summary>
    internal sealed record NoteDoc(
        Guid RecordId,
        string Href,
        NoteSource Source,
        DateTimeOffset Date,
        SubjectType? OwnerType,
        Guid OwnerId,
        string OwnerName,
        string Label,
        string Text,
        IReadOnlyList<Extra> Extras,
        bool ShowsNumbers = false)
    {
        public FoldedText Folded { get; } = FoldedText.From(Text);

        /// <summary>
        /// The word as it stands in the text, or null when it isn't there. A line the app wrote shows its numbers
        /// with the sign of the language, so "7.5" also finds "7,5" there in Danish.
        /// </summary>
        public string? InText(string word)
        {
            if (Folded.Text.Contains(word, StringComparison.Ordinal))
                return word;
            if (!ShowsNumbers || !word.Any(char.IsAsciiDigit))
                return null;
            var shown = ShownNumber.OfStored(word);
            return Folded.Text.Contains(shown, StringComparison.Ordinal) ? shown : null;
        }
    }

    private readonly IReadOnlyDictionary<SearchKind, IReadOnlyList<Doc>> docs;
    private readonly IReadOnlyList<NoteDoc> notes;

    internal SearchIndex(IReadOnlyDictionary<SearchKind, IReadOnlyList<Doc>> docs, IReadOnlyList<NoteDoc> notes)
    {
        // Sorted once here in the order the results are shown, so a search only has to pick from them
        this.docs = docs.ToDictionary(d => d.Key, d => (IReadOnlyList<Doc>)[.. d.Value
            .OrderBy(x => x.Item.Gone)
            .ThenBy(x => x.Item.Title, StringComparer.CurrentCultureIgnoreCase)]);
        var ranks = Ranks(notes.Select(n => n.OwnerName));
        this.notes = [.. notes.OrderByDescending(n => n.Date).ThenBy(n => ranks[n.OwnerName])];
    }

    // Where each name comes A to Z, the same for names that sort as equal. Many notes share a name, so this
    // compares far fewer texts than sorting the notes by it.
    private static Dictionary<string, int> Ranks(IEnumerable<string> names)
    {
        var comparer = StringComparer.CurrentCultureIgnoreCase;
        var ranks = new Dictionary<string, int>();
        string? before = null;
        var rank = 0;
        foreach (var name in names.Distinct().Order(comparer))
        {
            if (before is not null && comparer.Compare(before, name) != 0)
                rank++;
            ranks[name] = rank;
            before = name;
        }
        return ranks;
    }

    /// <summary>
    /// Every word has to be found, ignoring case and accents. Notes leave out words of one letter, since one
    /// letter would find nearly every note, so "went to a friend" or the Danish "gik i hvile" still finds a note.
    /// A search of only one-letter words doesn't look in notes.
    /// </summary>
    public SearchResults Find(string? query)
    {
        var words = SearchText.Words(query);
        if (words.Count == 0)
            return SearchResults.Empty;

        var notesOk = words.All(w => w.Length >= 2);
        var noteWords = words.Where(w => w.Length >= 2).ToList();
        var groups = new Dictionary<SearchKind, IReadOnlyList<SearchItem>>();
        foreach (var (kind, list) in docs)
            groups[kind] = Order(list.Select(d => Match(d, words, notesOk)).OfType<Found>(), words[0]);

        groups[SearchKind.Note] = noteWords.Count > 0 ? FindNotes(noteWords) : [];
        return new SearchResults(groups);
    }

    private sealed record Found(Doc Doc, SearchItem Item);

    private static Found? Match(Doc doc, IReadOnlyList<string> words, bool notesOk)
    {
        string? reason = null;
        foreach (var word in words)
        {
            if (doc.Names.Contains(word, StringComparison.Ordinal))
                continue;
            var extra = ExtraFor(doc.Extras, word, notesOk);
            if (extra is null)
                return null;
            reason ??= extra.Reason;
        }

        return new Found(doc, reason is null ? doc.Item : doc.Item with { Meta = reason });
    }

    private static Extra? ExtraFor(IReadOnlyList<Extra> extras, string word, bool notesOk)
    {
        for (var i = 0; i < extras.Count; i++)
        {
            if ((notesOk || !extras[i].IsNotes) && extras[i].Matches(word))
                return extras[i];
        }
        return null;
    }

    // Not gone first, then the names that start with what was typed, then A to Z, which they already are
    private static IReadOnlyList<SearchItem> Order(IEnumerable<Found> found, string first) =>
        [.. found
            .OrderBy(f => f.Item.Gone)
            .ThenBy(f => !f.Doc.FoldedTitle.StartsWith(first, StringComparison.Ordinal))
            .Select(f => f.Item)];

    private IReadOnlyList<SearchItem> FindNotes(IReadOnlyList<string> words)
    {
        var found = new List<SearchItem>();
        foreach (var note in notes)
        {
            // A word is found in the note's text or in one of its extras, like its pest's kind
            string? reason = null;
            var all = true;
            var inText = new List<string>();
            foreach (var word in words)
            {
                if (note.InText(word) is { } written)
                {
                    inText.Add(written);
                    continue;
                }
                var extra = ExtraFor(note.Extras, word, notesOk: true);
                if (extra is null)
                {
                    all = false;
                    break;
                }
                reason ??= extra.Reason;
            }
            if (!all)
                continue;

            found.Add(new SearchItem(
                SearchKind.Note, note.RecordId, note.OwnerName, null, reason, false, note.Href,
                new SearchNote(note.Source, note.Date, note.OwnerType, note.OwnerId, note.OwnerName, note.Label,
                    () => TextSnippet.Around(note.Text, note.Folded, inText))));
        }

        return found;
    }

    /// <summary>Whitespace of any kind, runs of it included, becomes a single space.</summary>
    internal static string Collapse(string text)
    {
        var result = new StringBuilder(text.Length);
        var space = false;
        foreach (var c in text)
        {
            if (char.IsWhiteSpace(c))
                space = result.Length > 0;
            else
            {
                if (space)
                    result.Append(' ');
                space = false;
                result.Append(c);
            }
        }

        return result.ToString();
    }
}
