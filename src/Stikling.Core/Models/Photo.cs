using System.Text.Json;
using System.Text.Json.Serialization;

namespace Stikling.Core.Models;

/// <summary>
/// Photo metadata. The image itself (and a thumbnail) is stored separately as binary data,
/// keyed by the photo's id, so lists of photos stay small and fast to load.
/// </summary>
public sealed class Photo : Entity, IHasCreatedBy
{
    /// <summary>
    /// Who added it, when they were signed in. Null when nobody was, and on everything from before this was
    /// kept. A helper can only change what they added themselves.
    /// </summary>
    public Guid? CreatedBy { get; set; }

    public SubjectType SubjectType { get; set; }
    public Guid SubjectId { get; set; }

    /// <summary>When the photo was taken, as far as the device knows.</summary>
    public DateTimeOffset TakenAt { get; set; }

    public int Width { get; set; }
    public int Height { get; set; }

    /// <summary>How the photo sits where it's cropped, on cards and at the top of a page. Null is centred.</summary>
    public PhotoFrame? Frame { get; set; }

    public const int DescriptionMaxLength = 200;

    /// <summary>
    /// A line the person wrote on what the photo shows, like "new leaf on the left, brown tip". It is the photo's alt text
    /// wherever it is drawn. Never made by the app. Null on every photo from before this was kept.
    /// </summary>
    public string? Description { get; set; }

    /// <summary>
    /// Set on a photo copied from the history a plant or propagation had before it was received.
    /// It is an ordinary photo of the subject, but read-only: it can be framed and set as the
    /// cover, not changed or deleted.
    /// </summary>
    public Guid? ReceivedHistoryId { get; set; }

    /// <summary>
    /// A photo that isn't of the plant itself, like the seller's listing or the plant fully grown.
    /// It stays out of the history, the cover, shared pages and the year.
    /// </summary>
    public bool IsReference { get; set; }

    /// <summary>Kept off the public collection page. Everything shows on it unless this is set, and it never stands for anything else.</summary>
    public bool HiddenFromPublicPage { get; set; }
}

/// <summary>
/// How a photo sits where it's cropped. <paramref name="X"/> and <paramref name="Y"/> are the point
/// of the photo that goes in the middle of the crop, from 0 at the left or top edge to 1 at the
/// right or bottom, and <paramref name="Zoom"/> is how far it's zoomed in. A crop shows that point
/// in its middle as far as the photo's edges allow, so one frame suits a square card and the wide
/// top of a page alike. Only these numbers are saved, the image itself is never changed.
/// </summary>
public sealed record PhotoFrame(double X, double Y, double Zoom)
{
    public const double MaxZoom = 4;

    /// <summary>Fields this version of the app doesn't know, kept so saving doesn't erase what a newer version added.</summary>
    [JsonExtensionData]
    public Dictionary<string, JsonElement>? ExtensionData { get; set; }

    /// <summary>
    /// The frame for these numbers, kept in range, or null when it comes out centred and not zoomed,
    /// so a photo put back in the middle is stored the same as one never moved.
    /// </summary>
    public static PhotoFrame? From(double x, double y, double zoom)
    {
        var frame = new PhotoFrame(Tidy(x, 0, 1, 0.5), Tidy(y, 0, 1, 0.5), Tidy(zoom, 1, MaxZoom, 1));
        return frame is { X: 0.5, Y: 0.5, Zoom: 1 } ? null : frame;
    }

    private static double Tidy(double value, double min, double max, double neutral) =>
        double.IsFinite(value) ? Math.Round(Math.Clamp(value, min, max), 3) : neutral;
}
