namespace Stikling.Core.Search;

/// <summary>One question of the Help page, with the heading it stands under and its text.</summary>
/// <param name="GroupTitle">The heading it stands under, like "Backups", for the line under a result.</param>
/// <param name="EntryId">Its name in the address, help/{topic}#{entryId}.</param>
/// <param name="Question">The question, without HTML.</param>
/// <param name="Answer">The answers as one text, without HTML and with only the ones that fit the person reading.</param>
/// <param name="Essential">Whether it is one of the few answers worth reading first.</param>
public sealed record HelpSearchEntry(string GroupTitle, string EntryId, string Question, string Answer, bool Essential);

/// <summary>One topic of the Help page, with the questions it holds.</summary>
/// <param name="Id">The name in the address, help/{id}.</param>
/// <param name="Title">Its title, which a search can name it by.</param>
/// <param name="Lead">The line under the title, for the card that leads to the topic.</param>
/// <param name="Entries">The questions, in the order the page shows them.</param>
public sealed record HelpSearchTopic(string Id, string Title, string Lead, IReadOnlyList<HelpSearchEntry> Entries);

/// <summary>A topic the search names, for the card that leads to it above the answers.</summary>
public sealed record HelpSearchTopicHit(string Id, string Title, string Lead);

/// <summary>
/// One question that matched, with the words to show in bold in the question and in the piece of the answer.
/// </summary>
/// <param name="TopicId">The topic it stands in, for help/{topicId}#{entryId}.</param>
/// <param name="TopicTitle">The title of that topic.</param>
/// <param name="GroupTitle">The heading it stands under.</param>
/// <param name="EntryId">Its name in the address.</param>
/// <param name="Question">The question as it is written.</param>
/// <param name="QuestionHighlights">The words of the question that matched, in order.</param>
/// <param name="Snippet">A piece of the answer around the first match, with an ellipsis at a cut end.</param>
/// <param name="SnippetHighlights">The matches in <c>Snippet</c>, in order and not overlapping.</param>
public sealed record HelpSearchHit(
    string TopicId,
    string TopicTitle,
    string GroupTitle,
    string EntryId,
    string Question,
    IReadOnlyList<TextRange> QuestionHighlights,
    string Snippet,
    IReadOnlyList<TextRange> SnippetHighlights);

/// <summary>What a search of the Help page found.</summary>
/// <param name="Topics">The topics the search names, best first, for the card that leads to one.</param>
/// <param name="Strong">The answers whose own words hold the search, best first.</param>
/// <param name="Weak">The answers that only hold the start of a word, or whose topic or heading does.</param>
public sealed record HelpSearchResult(
    IReadOnlyList<HelpSearchTopicHit> Topics,
    IReadOnlyList<HelpSearchHit> Strong,
    IReadOnlyList<HelpSearchHit> Weak)
{
    /// <summary>A search that found nothing.</summary>
    public static readonly HelpSearchResult Empty = new([], [], []);

    /// <summary>How many answers matched, the weak ones included.</summary>
    public int Count => Strong.Count + Weak.Count;

    /// <summary>Whether the search found anything at all.</summary>
    public bool IsEmpty => Topics.Count == 0 && Count == 0;
}

/// <summary>
/// Finds the Help answers a search is looking for. It works on the text alone, so the Help page and the search
/// panel find the same answers by the same words: the page filters what it shows and the panel lists the three
/// best. A word counts more in the question than in the answer, words that mean the same in the other language
/// count too, and an answer is only strong when its own words hold the search rather than the topic it is under.
/// docs/dev/help-page.md has the page.
/// </summary>
public static class HelpSearch
{
    /// <summary>What a word in the question is worth.</summary>
    private const double QuestionWeight = 1.0;

    /// <summary>What a word in the name of the answer is worth, like the rooms-spots-work in help#rooms-spots-work.</summary>
    private const double KeywordWeight = 0.9;

    /// <summary>What a word in the heading over it is worth.</summary>
    private const double GroupWeight = 0.5;

    /// <summary>What a word in the title of its topic is worth.</summary>
    private const double TopicWeight = 0.4;

    /// <summary>What a word in the answers is worth.</summary>
    private const double AnswerWeight = 0.25;

    /// <summary>A word that is the one searched for.</summary>
    private const double Exact = 1.0;

    /// <summary>The same word with an ending on it, like rummet for rum.</summary>
    private const double Inflected = 0.85;

    /// <summary>A word that means the same in the other language, like sikkerhedskopi for backup.</summary>
    private const double BySynonym = 0.80;

    /// <summary>The start of the last word typed, so "back" already finds "backup".</summary>
    private const double LastWordPrefix = 0.60;

    /// <summary>The start of any other word.</summary>
    private const double OtherPrefix = 0.35;

    /// <summary>What a question is worth when every word searched for is in it.</summary>
    private const double AllInQuestion = 0.5;

    /// <summary>What a question is worth when the words stand next to each other in it.</summary>
    private const double WordsSideBySide = 0.3;

    /// <summary>What one of the answers worth reading first is worth.</summary>
    private const double ReadFirst = 0.1;

    /// <summary>How long the start of a word has to be before it is worth matching.</summary>
    private const int ShortestPrefix = 2;

    /// <summary>The longest ending together with the letter a word doubles, like et in rummet.</summary>
    private const int LongestEnding = 5;

    /// <summary>The endings that make a word another form of the same word, longest first.</summary>
    private static readonly string[] Endings =
        ["erne", "ing", "ene", "ens", "es", "en", "et", "er", "ed", "e", "s", "t"];

    /// <summary>The endings a word that doubles its last letter takes, like rumm in rummet and rummene.</summary>
    private static readonly string[] DoubledEndings = ["erne", "ene", "en", "et", "er"];

    /// <summary>The short words of both languages that carry no meaning of their own in a search.</summary>
    private static readonly HashSet<string> StopWords = new(StringComparer.Ordinal)
    {
        "a", "an", "the", "and", "or", "of", "to", "in", "on", "at", "is", "are", "am", "be", "been", "do", "does",
        "did", "i", "my", "me", "we", "you", "your", "it", "its", "for", "with", "can", "could", "should", "would",
        "how", "what", "when", "where", "why", "who", "which", "if", "as", "by", "from", "that", "this", "there",
        "not", "but", "any", "og", "på", "af", "til", "er", "var", "være", "bliver", "blev", "det", "den",
        "de", "en", "et", "som", "om", "med", "kan", "kunne", "skal", "jeg", "du", "man", "vi", "hvad",
        "hvor", "hvordan", "hvornår", "hvorfor", "hvem", "hvilken", "min", "mit", "mine", "din", "dit", "dine",
        "har", "ikke", "der", "når", "så", "at", "ud", "op", "ned", "fra", "ved"
    };

    /// <summary>
    /// The answers that hold the search, the best first. A blank search finds nothing, and a word of the search
    /// that no answer holds leaves it out.
    /// </summary>
    public static HelpSearchResult Search(string? query, IReadOnlyList<HelpSearchTopic> topics)
    {
        var words = ContentWords(query);
        if (words.Count == 0 || topics.Count == 0)
            return HelpSearchResult.Empty;

        var strong = new List<(double Score, int Order, HelpSearchHit Hit)>();
        var weak = new List<(double Score, int Order, HelpSearchHit Hit)>();
        var shortcuts = new List<(double Score, int Order, HelpSearchTopicHit Hit)>();
        var order = 0;
        var topicOrder = 0;

        foreach (var topic in topics)
        {
            var topicWords = PageMatcher.SplitWords(topic.Title);
            if (TitleScore(words, topicWords) is { } titleScore)
                shortcuts.Add((titleScore, topicOrder, new HelpSearchTopicHit(topic.Id, topic.Title, topic.Lead)));
            topicOrder++;

            var headings = new Dictionary<string, List<string>>(StringComparer.Ordinal);
            foreach (var entry in topic.Entries)
            {
                var index = order++;
                if (Match(words, topic, topicWords, entry, headings) is not { } found)
                    continue;
                (found.Strong ? strong : weak).Add((found.Score, index, found.Hit));
            }
        }

        return new HelpSearchResult(Ordered(shortcuts), Ordered(strong), Ordered(weak));
    }

    /// <summary>A question that matched, how much it is worth, and whether its own words hold the search.</summary>
    private readonly record struct Found(double Score, bool Strong, HelpSearchHit Hit);

    private static IReadOnlyList<HelpSearchTopicHit> Ordered(List<(double Score, int Order, HelpSearchTopicHit Hit)> hits) =>
        [.. hits.OrderByDescending(hit => hit.Score).ThenBy(hit => hit.Order).Select(hit => hit.Hit)];

    private static IReadOnlyList<HelpSearchHit> Ordered(List<(double Score, int Order, HelpSearchHit Hit)> hits) =>
        [.. hits.OrderByDescending(hit => hit.Score).ThenBy(hit => hit.Order).Select(hit => hit.Hit)];

    // What the title of a topic is worth for the whole search, or null when it doesn't hold every word of it
    private static double? TitleScore(IReadOnlyList<string> words, IReadOnlyList<string> title)
    {
        var score = 0.0;
        for (var i = 0; i < words.Count; i++)
        {
            var best = Best(words[i], title, i == words.Count - 1, null);
            if (best <= 0)
                return null;
            score += best;
        }
        return score;
    }

    private static Found? Match(IReadOnlyList<string> words, HelpSearchTopic topic, IReadOnlyList<string> topicWords,
        HelpSearchEntry entry, Dictionary<string, List<string>> headings)
    {
        if (!headings.TryGetValue(entry.GroupTitle, out var headingWords))
            headings[entry.GroupTitle] = headingWords = PageMatcher.SplitWords(entry.GroupTitle);
        var questionWords = PageMatcher.SplitWords(entry.Question);
        var answerWords = PageMatcher.SplitWords(entry.Answer);
        var keywordWords = PageMatcher.SplitWords(entry.EntryId);
        // Slugs mix singular and plural nouns. Give both forms the same keyword for a singular search.
        foreach (var keyword in keywordWords.ToArray())
            if (keyword.Length > 3 && keyword.EndsWith('s') && !keyword.EndsWith("ss", StringComparison.Ordinal))
                keywordWords.Add(keyword[..^1]);

        var score = 0.0;
        var inQuestion = true;
        var ownWords = true;
        var questionHits = new List<string>();
        var answerHits = new List<string>();

        for (var i = 0; i < words.Count; i++)
        {
            var word = words[i];
            var last = i == words.Count - 1;
            var question = Best(word, questionWords, last, questionHits);
            var keywords = Best(word, keywordWords, last, null);
            var heading = Best(word, headingWords, last, null);
            var title = Best(word, topicWords, last, null);
            var answer = Best(word, answerWords, last, answerHits);
            if (question <= 0 && keywords <= 0 && heading <= 0 && title <= 0 && answer <= 0)
                return null;

            score += question * QuestionWeight
                + keywords * KeywordWeight
                + heading * GroupWeight
                + title * TopicWeight
                + answer * AnswerWeight;

            inQuestion &= question > 0;
            // An answer whose own words only hold the start of a word is worth less than one that says it
            ownWords &= Math.Max(question, Math.Max(keywords, answer)) >= BySynonym;
        }

        if (inQuestion)
            score += AllInQuestion;
        if (SideBySide(words, questionWords))
            score += WordsSideBySide;
        if (entry.Essential)
            score += ReadFirst;

        var (snippet, snippetRanges) = TextSnippet.Around(entry.Answer, answerHits);
        var hit = new HelpSearchHit(
            topic.Id,
            topic.Title,
            entry.GroupTitle,
            entry.EntryId,
            entry.Question,
            TextSnippet.Matches(entry.Question, questionHits),
            snippet,
            snippetRanges);

        return new Found(score, ownWords, hit);
    }

    // How well the word matches the best of the words of a field, and the words it matched for the marks
    private static double Best(string query, IReadOnlyList<string> words, bool last, List<string>? matched)
    {
        var best = 0.0;
        foreach (var word in words)
        {
            var score = WordScore(query, word, last);
            if (score <= 0)
                continue;
            if (matched is not null && !matched.Contains(word))
                matched.Add(word);
            if (score > best)
                best = score;
        }
        return best;
    }

    // How well one word of the search matches one word of the page
    private static double WordScore(string query, string word, bool last)
    {
        if (word == query)
            return Exact;
        if (Inflects(query, word))
            return Inflected;
        if (SynonymScore(query, word) > 0)
            return BySynonym;
        return PrefixScore(query, word, last);
    }

    // Whether the start of the word is what was typed, which only counts for the last word and a whole start
    private static double PrefixScore(string query, string word, bool last)
    {
        if (query.Length < ShortestPrefix)
            return 0;
        var stem = Stem(query);
        if (!word.StartsWith(query, StringComparison.Ordinal) && !word.StartsWith(stem, StringComparison.Ordinal))
            return 0;
        return last ? LastWordPrefix : OtherPrefix;
    }

    // Whether a word of the other language means this one
    private static double SynonymScore(string query, string word)
    {
        if (Means(query, word))
            return BySynonym;
        var stem = Stem(query);
        return stem != query && Means(stem, word) ? BySynonym : 0;
    }

    private static bool Means(string word, string other) =>
        SearchSynonyms.WithSynonyms(word).Skip(1).Any(synonym =>
            other == synonym || Inflects(synonym, other) || Inflects(other, synonym));

    // Whether one word is the other with an ending on it, like rum and rummet
    private static bool Inflects(string word, string other) => IsFormOf(word, other) || IsFormOf(other, word);

    // Whether the longer word is the shorter one with an ending on it, doubling its last letter where that is
    // what Danish does: rum takes an m to become rummet and rummene, but rumme is not a form of rum
    private static bool IsFormOf(string longer, string shorter)
    {
        if (longer.Length <= shorter.Length || shorter.Length < ShortestPrefix || longer.Length - shorter.Length > LongestEnding)
            return false;

        foreach (var ending in Endings)
        {
            if (!longer.EndsWith(ending, StringComparison.Ordinal))
                continue;
            var body = longer[..^ending.Length];
            if (body == shorter && DoublingAgrees(shorter, ending))
                return true;
            if (body == shorter + shorter[^1] && DoubledEndings.Contains(ending))
                return true;
        }
        return false;
    }

    // A word that already ends with the same letter twice only takes the endings a doubled letter takes
    private static bool DoublingAgrees(string shorter, string ending)
    {
        var stem = Stem(shorter);
        var doubled = stem.Length > 1 && stem[^1] == stem[^2];
        return !doubled || DoubledEndings.Contains(ending);
    }

    /// <summary>The word without its ending, or the word itself when it has none.</summary>
    private static string Stem(string word)
    {
        foreach (var ending in Endings)
        {
            if (word.Length - ending.Length >= ShortestPrefix && word.EndsWith(ending, StringComparison.Ordinal))
                return word[..^ending.Length];
        }
        return word;
    }

    // Whether the words of the search stand next to each other in the question, in the order they were typed
    private static bool SideBySide(IReadOnlyList<string> words, IReadOnlyList<string> question)
    {
        if (words.Count == 0 || question.Count < words.Count)
            return false;
        for (var start = 0; start + words.Count <= question.Count; start++)
        {
            var at = 0;
            while (at < words.Count && WordScore(words[at], question[start + at], at == words.Count - 1) > 0)
                at++;
            if (at == words.Count)
                return true;
        }
        return false;
    }

    // The words of the search that carry meaning, in the order they were typed, with the short everyday ones
    // left out where there is something else to look for
    private static IReadOnlyList<string> ContentWords(string? query)
    {
        var words = PageMatcher.SplitWords(query);
        var content = words.Where(word => !StopWords.Contains(word)).ToList();
        return content.Count > 0 ? content : words;
    }
}
