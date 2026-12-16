using Microsoft.AspNetCore.Components;
using Stikling.Core.People;

namespace Stikling.Web.Components.Help;

/// <summary>
/// What every question and answer on the Help page needs from the page around it, handed down as one cascading
/// value so the parts don't each take the same handful of parameters.
/// </summary>
/// <param name="Interactive">False when the page is rendered to plain HTML for search engines, which leaves out
/// everything that needs the app: the buttons that open a page, and Write to me.</param>
/// <param name="Access">What the reader may do in the open collection, so a button never opens a page they can't use.</param>
/// <param name="From">Where Help was opened from, kept in the links between topics so Back still goes there.</param>
/// <param name="TopicId">The topic on screen, or null on the hub and the plain HTML page, where every link is a jump on the page.</param>
/// <param name="HasPane">True on topic and search views, where wide screens show the selected answer in a pane beside the list.</param>
/// <param name="Toggle">Opens or closes a question on phone and medium screens.</param>
/// <param name="Select">Selects a question into the wide reading pane without folding it shut.</param>
/// <param name="Show">Opens a question and brings it into view with focus, for a link to another question of the topic on screen.</param>
/// <param name="WriteToMe">Opens the Write to me sheet with the question filled in, or empty.</param>
public sealed record HelpContext(
    bool Interactive,
    bool HasPane,
    MemberAccess Access,
    string? From,
    string? TopicId,
    EventCallback<string> Toggle,
    EventCallback<string> Select,
    EventCallback<string> Show,
    EventCallback<string?> WriteToMe)
{
    /// <summary>The ?from= to add to a link inside Help, or nothing when Help wasn't opened from a known place.</summary>
    public string FromQuery => BackLink.Known(From) is null ? "" : $"?from={Uri.EscapeDataString(From!)}";

    /// <summary>The address of the list of topics.</summary>
    public string HubHref => $"help{FromQuery}";

    /// <summary>The address of a topic.</summary>
    public string TopicHref(string topicId) => Interactive ? $"help/{topicId}{FromQuery}" : $"help#{topicId}";

    /// <summary>The address of one question: its topic's page, or the question itself on the plain HTML page.</summary>
    public string EntryHref(string topicId, string entryId) =>
        Interactive ? $"help/{topicId}{FromQuery}#{entryId}" : $"help#{entryId}";
}
