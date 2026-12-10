using Microsoft.AspNetCore.Components;
using Microsoft.JSInterop;
using Stikling.Core.Models;
using Stikling.Core.Sharing;
using Strings = Stikling.Web.Resources;

namespace Stikling.Web.Services;

/// <summary>What to draw on a card. The words come from <see cref="ShareCardText"/>, edited or not.</summary>
/// <param name="Format">"square", "portrait", "pin" or "story".</param>
/// <param name="Tone">"plant" or "propagation", which sets the colour of a card without a photo.</param>
/// <param name="PhotoId">The photo to put on the card, or null for the card built around the number.</param>
/// <param name="Pair">Two photos for the before and after card. When set, <paramref name="PhotoId"/> and <paramref name="Frame"/> are not used.</param>
/// <param name="Marks">The circles and arrows to draw on the photo, when the card is asked to have them.</param>
/// <param name="Method">The method card of a cutting: up to three photos and a few rows of words. When set, it is drawn instead of the other cards.</param>
public sealed record ShareCardSpec(
    string Format,
    string Tone,
    string Name,
    string? Latin,
    string? Cultivar,
    string? Line,
    ShareFigure? Figure,
    string? PhotoId,
    PhotoFrame? Frame,
    ShareCardPair? Pair = null,
    IReadOnlyList<ShareCardMark>? Marks = null,
    ShareCardMethod? Method = null);

/// <summary>A circle or an arrow on a photo, as drawn on a card. Shape is "circle" or "arrow"; the points are from 0 to 1 across the photo.</summary>
public sealed record ShareCardMark(string Shape, double X1, double Y1, double X2, double Y2, string? Label)
{
    /// <summary>The marks of a photo that this version can draw. A shape it doesn't know is left out.</summary>
    public static IReadOnlyList<ShareCardMark>? Of(IEnumerable<PhotoMarkup>? marks)
    {
        var list = (marks ?? [])
            .Where(m => m.Shape is not null)
            .Select(m => new ShareCardMark(m.Shape == MarkupShape.Arrow ? "arrow" : "circle", m.X1, m.Y1, m.X2, m.Y2, m.Label))
            .ToList();
        return list.Count == 0 ? null : list;
    }
}

/// <summary>One side of a before and after card. Label is the date, already formatted.</summary>
public sealed record ShareCardSide(string PhotoId, PhotoFrame? Frame, string Label, IReadOnlyList<ShareCardMark>? Marks = null);

/// <summary>The photos of a method card, oldest first, and the rows under them: a label over its value.</summary>
public sealed record ShareCardMethod(IReadOnlyList<ShareCardSide> Photos, IReadOnlyList<ShareCardRow> Rows);

/// <summary>One row of a method card, like "Medium" over "LECA".</summary>
public sealed record ShareCardRow(string Label, string Value);

/// <summary>The older photo is first and is drawn first, whatever order the person picked them in.</summary>
public sealed record ShareCardPair(ShareCardSide Before, ShareCardSide After);

/// <param name="Photo">Whether the photo made it onto the card. False when it is missing from this device.</param>
/// <param name="Small">True when only the small version of the photo is on this device, so it looks soft on the card.</param>
/// <param name="Photos">Before and after card only: the ids of the photos that made it onto the card.</param>
/// <param name="SmallPhotos">Before and after card only: the ids of the photos that are only small on this device.</param>
public sealed record ShareCardDrawn(bool Photo, bool Small, IReadOnlyList<string>? Photos = null, IReadOnlyList<string>? SmallPhotos = null);

/// <summary>What a shared file is, which decides the end of its name.</summary>
public enum ShareFileKind
{
    Photo,
    BeforeAfter,
    Timelapse,
    ExperimentResult,
}

/// <summary>
/// Draws a share card and hands it on, and shares or copies the address of a page. The picture is made and kept in wwwroot/js/sharecard.js;
/// only the words and a photo id cross into JavaScript, and nothing comes back but whether it worked.
/// </summary>
public sealed class ShareCardService(IJSRuntime js, DeviceFiles files) : JsModule(js, ModulePath)
{
    internal const string ModulePath = "./js/sharecard.js";
    internal const string FormatKey = "share-format";

    public static IReadOnlyList<(string Value, string Label)> Formats =>
    [
        ("square", Strings.Shared.ShareFormatSquare),
        ("portrait", "4:5"),
        ("story", "9:16"),
    ];

    /// <summary>The sizes of a card. The time-lapse, the Swap and Year cards and the experiment card keep to <see cref="Formats"/>.</summary>
    public static IReadOnlyList<(string Value, string Label)> CardFormats =>
    [
        .. Formats,
        ("pin", "2:3"),
    ];

    /// <summary>The format used last on this device. A format that doesn't exist any more comes back as square.</summary>
    public async Task<string> GetFormatAsync()
    {
        var saved = await files.GetAsync(FormatKey);
        return CardFormats.Any(f => f.Value == saved) ? saved! : "square";
    }

    /// <summary>
    /// The same remembered size for the cards that have only <see cref="Formats"/> (Swap, the experiment card). Where the last
    /// size was 2:3 they start on square.
    /// </summary>
    public async Task<string> GetPlainFormatAsync()
    {
        var saved = await GetFormatAsync();
        return Formats.Any(f => f.Value == saved) ? saved : "square";
    }

    public Task SetFormatAsync(string format) => files.SetAsync(FormatKey, format);

    /// <summary>True when the browser can share a picture through the phone's share menu.</summary>
    public async Task<bool> CanShareAsync() =>
        await (await Module).InvokeAsync<bool>("canShare");

    /// <summary>True when the browser has a share menu for a link.</summary>
    public async Task<bool> CanShareLinkAsync() =>
        await (await Module).InvokeAsync<bool>("canShareLink");

    /// <summary>"shared", "cancelled" or "failed".</summary>
    public async Task<string> ShareLinkAsync(string title, string url) =>
        await (await Module).InvokeAsync<string>("shareLink", title, url);

    /// <summary>True when the text was copied.</summary>
    public async Task<bool> CopyTextAsync(string text) =>
        await (await Module).InvokeAsync<bool>("copyText", text);

    /// <summary>Draws the card on the canvas. Null when a newer drawing took over before this one finished.</summary>
    public async Task<ShareCardDrawn?> DrawAsync(ElementReference canvas, ShareCardSpec spec) =>
        await (await Module).InvokeAsync<ShareCardDrawn?>("draw", canvas, spec);

    /// <summary>"shared", "cancelled", "saved" (it couldn't share, so it was saved) or "failed".</summary>
    public async Task<string> ShareAsync(ElementReference canvas, string fileName) =>
        await (await Module).InvokeAsync<string>("share", canvas, fileName);

    /// <summary>"saved" or "failed".</summary>
    public async Task<string> SaveAsync(ElementReference canvas, string fileName) =>
        await (await Module).InvokeAsync<string>("save", canvas, fileName);

    /// <summary>
    /// A file name made from the card's name: "stikling-monstera-cutting.jpg", "stikling-monstera-before-after.jpg"
    /// for a before and after card, or "stikling-monstera-timelapse.mp4" for a time-lapse.
    /// </summary>
    public static string FileNameFor(string name, ShareFileKind kind = ShareFileKind.Photo)
    {
        var slug = new string(name.ToLowerInvariant().Select(c => char.IsLetterOrDigit(c) ? c : '-').ToArray());
        slug = string.Join('-', slug.Split('-', StringSplitOptions.RemoveEmptyEntries));
        if (slug.Length > 40)
            slug = slug[..40].TrimEnd('-');
        if (kind == ShareFileKind.Timelapse)
            return slug.Length == 0 ? "stikling-timelapse.mp4" : $"stikling-{slug}-timelapse.mp4";
        if (kind == ShareFileKind.ExperimentResult)
            return slug.Length == 0 ? "stikling-experiment-result.jpg" : $"stikling-{slug}-result.jpg";
        var tail = kind == ShareFileKind.BeforeAfter ? "-before-after" : "";
        return slug.Length == 0 ? $"stikling-card{tail}.jpg" : $"stikling-{slug}{tail}.jpg";
    }
}
