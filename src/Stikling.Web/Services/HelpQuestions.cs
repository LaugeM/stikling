using System.Collections;
using System.Collections.Concurrent;
using System.Globalization;
using System.Net;
using System.Text.RegularExpressions;
using Stikling.Core.Search;
using Strings = Stikling.Web.Resources;

namespace Stikling.Web.Services;

/// <summary>
/// The Help questions, listed once per language so Search can show the ones that match without reading
/// the page. The ranking lives in Core (<see cref="HelpRanking"/>), where it is tested.
/// </summary>
public static class HelpQuestions
{
    private static readonly ConcurrentDictionary<string, IReadOnlyList<(string Question, string Answer)>> byCulture = new();

    private static readonly Regex Tag = new("<[^>]+>", RegexOptions.Compiled);

    /// <summary>Every question with its answers, in the language of the app, without the HTML.</summary>
    public static IReadOnlyList<(string Question, string Answer)> All() =>
        byCulture.GetOrAdd(CultureInfo.CurrentUICulture.Name, static _ => Load());

    /// <summary>The indexes of the questions that match the query, best first.</summary>
    public static IReadOnlyList<int> Ranked(string? query) => HelpRanking.Rank(query, All());

    private static IReadOnlyList<(string Question, string Answer)> Load()
    {
        var manager = Strings.Help.ResourceManager;
        var keys = new List<string>();
        // The set stays open: GetString below reads through the same one
        var set = manager.GetResourceSet(CultureInfo.InvariantCulture, true, true);
        foreach (DictionaryEntry entry in set!)
            keys.Add((string)entry.Key);

        var questions = new List<(string Question, string Answer)>();
        foreach (var key in keys.Where(k => k.EndsWith('Q')).Order(StringComparer.Ordinal))
        {
            var prefix = key[..^1];
            var answerKeys = keys
                .Where(k => k.Length > prefix.Length + 1
                    && k.StartsWith(prefix + "A", StringComparison.Ordinal)
                    && char.IsDigit(k[prefix.Length + 1]))
                .OrderBy(k => AnswerOrder(k, prefix.Length + 1))
                .ToList();
            var answer = string.Join(' ', answerKeys.Select(k => Plain(manager.GetString(k))));
            questions.Add((Plain(manager.GetString(key)), answer));
        }
        return questions;
    }

    // A1, then its variants, then A2, so the answers read in order
    private static (int, string) AnswerOrder(string key, int at)
    {
        var digits = key[at..].TakeWhile(char.IsDigit).ToArray();
        return (int.Parse(digits), key[(at + digits.Length)..]);
    }

    private static string Plain(string? text) =>
        WebUtility.HtmlDecode(Tag.Replace(text ?? "", "")).Trim();
}
