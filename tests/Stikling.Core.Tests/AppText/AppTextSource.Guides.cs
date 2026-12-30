using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Stikling.Core.Guides;

namespace Stikling.Core.Tests.AppText;

internal sealed partial class AppTextSource
{
    /// <summary>The guides of the app in both languages, and the pages on other sites that stand under them.</summary>
    public (JsonObject En, JsonObject Da) Guides()
    {
        var decisions = Decisions("guides.json")["texts"]!.AsObject();
        var keys = GuideBook.All.SelectMany(Shown).Append("TrackFromList").Distinct().ToList();
        var texts = new Dictionary<string, Both?>();
        foreach (var key in keys)
        {
            var web = Text("Guides", key);
            // A text that says how something is done in the app can be true on the web and not in the Android app
            texts[key] = decisions.ContainsKey(key) || AboutTheApp().IsMatch(web.En) || key.EndsWith("_InApp", StringComparison.Ordinal)
                ? Decided($"guides.json {key}", decisions[key], web)
                : web;
        }
        CheckUnused("guides.json ", decisions, keys);

        return (Build("en"), Build("da"));

        JsonObject Build(string language)
        {
            return new()
            {
                ["groups"] = Array(GuideBook.All.GroupBy(g => g.Group).Select(group => new JsonObject
                {
                    ["title"] = Text("Guides", "Group" + group.Key).In(language),
                    ["guides"] = Array(group.Select(Json))
                })),
                ["outside"] = Array(OutsideGroups.Select(group => new JsonObject
                {
                    ["title"] = Text("OutsidePages", group.Heading).In(language),
                    ["pages"] = Array(OutsidePages.All.Where(p => p.Kind == group.Kind).Select(Outside))
                }))
            };

            string? T(string key) => texts[key]?.In(language);

            JsonObject Json(Guide guide)
            {
                var json = new JsonObject { ["id"] = guide.Id, ["title"] = T(guide.TitleKey), ["row"] = T(guide.RowKey), ["lead"] = T(guide.LeadKey) };
                if (guide.WhereKey is { } where)
                    json["where"] = T(where);
                json["blocks"] = Blocks(guide.Blocks);
                json["sources"] = Array(guide.Sources.Select(s => new JsonObject { ["title"] = s.Title, ["publisher"] = s.Publisher, ["url"] = s.Url }));
                return json;
            }

            JsonArray Blocks(IEnumerable<GuideBlock> blocks) => Array(blocks.Select(Block).Where(b => b is not null));

            JsonObject? Block(GuideBlock block)
            {
                switch (block)
                {
                    case GuideText text:
                        return T(text.Key) is { } said ? new() { ["type"] = "text", ["text"] = said } : null;
                    case GuideSection section:
                        var inside = Blocks(section.Blocks);
                        return inside.Count == 0 ? null : new() { ["type"] = "section", ["title"] = T(section.TitleKey), ["blocks"] = inside };
                    case GuideTrack:
                        return T("TrackFromList") is { } track
                            ? new()
                            {
                                ["type"] = "section",
                                ["title"] = Text("Guides", "TrackHeading").In(language),
                                ["blocks"] = Array([new JsonObject { ["type"] = "text", ["text"] = track }])
                            }
                            : null;
                    case GuideList list:
                        return new() { ["type"] = "list", ["numbered"] = list.Numbered, ["items"] = Array(list.Keys.Select(T).OfType<string>().Select(t => JsonValue.Create(t))) };
                    case GuideField field:
                        return new() { ["type"] = "field", ["label"] = T(field.LabelKey), ["text"] = T(field.TextKey) };
                    case GuideTable table:
                        return new() { ["type"] = "table", ["rows"] = Array(table.Rows.Select(r => new JsonObject { ["name"] = T(r.NameKey), ["text"] = T(r.DoesKey) })) };
                    case GuideLinkTable links:
                        return new() { ["type"] = "links", ["rows"] = Array(links.Rows.Select(r => new JsonObject { ["guide"] = r.GuideId, ["text"] = T(r.TextKey) })) };
                    case GuidePhotos photos:
                        return new() { ["type"] = "photos", ["photos"] = Array(photos.Photos.Select(Photo)) };
                    case GuideSeeAlso also:
                        return new() { ["type"] = "links", ["text"] = T(also.TextKey), ["rows"] = Array([new JsonObject { ["guide"] = also.GuideId }]) };
                    case GuidePestLinks pests:
                        return new() { ["type"] = "links", ["text"] = T(pests.TextKey), ["rows"] = Array(pests.GuideIds.Select(id => new JsonObject { ["guide"] = id })) };
                    case GuideMethods methods:
                        var json = new JsonObject { ["type"] = "methods", ["label"] = T(methods.LabelKey) };
                        if (methods.NoteKey is { } note)
                            json["note"] = T(note);
                        json["methods"] = Array(methods.Methods.Select(m =>
                        {
                            var method = new JsonObject { ["id"] = m.Id, ["title"] = T(m.TitleKey) };
                            if (m.DetailKey is { } detail)
                                method["detail"] = T(detail);
                            method["blocks"] = Blocks(m.Blocks);
                            return method;
                        }));
                        return json;
                    default:
                        throw new InvalidOperationException($"The app can't show a {block.GetType().Name} in a guide yet.");
                }
            }

            JsonObject Photo(GuidePhoto photo) => new()
            {
                ["file"] = photo.File,
                ["caption"] = T(photo.CaptionKey),
                ["width"] = photo.Width,
                ["height"] = photo.Height,
                ["author"] = photo.Author,
                ["source"] = photo.SourceUrl,
                ["licence"] = photo.Cropped ? Fill(Text("Guides", "PhotoCropped").In(language), photo.Licence) : photo.Licence,
                ["licenceUrl"] = photo.LicenceUrl
            };

            JsonObject Outside(OutsidePage page) => new()
            {
                ["title"] = Text("OutsidePages", page.TitleKey).In(language),
                ["text"] = Text("OutsidePages", page.LineKey).In(language),
                ["site"] = language == "en" || page.IsDanishPage(language)
                    ? page.SiteFor(language)
                    : $"{page.SiteFor(language)}, {Text("OutsidePages", "InEnglish").In(language)}",
                ["url"] = page.UrlFor(language)
            };
        }
    }

    // The texts a guide shows, without the ones of its page for search engines and the links that open it
    private static IEnumerable<string> Shown(Guide guide) =>
        guide.Keys.Where(k => k != guide.StaticTitleKey && k != guide.StaticDescriptionKey && k != guide.LinkKey);

    private static readonly (string Heading, OutsideKind Kind)[] OutsideGroups =
    [
        ("GroupPests", OutsideKind.Pest),
        ("GroupPlantGroups", OutsideKind.PlantGroup),
        ("GroupPropagating", OutsideKind.Cuttings),
        ("GroupGrowingMedia", OutsideKind.Soil)
    ];

    [GeneratedRegex(@"\b(?:Stikling|[Aa]pp|[Mm]enu|Today|Settings|Supplies|Pots|Propagate|Plants page)\b|\b(?:under|in|on|[Oo]pen|[Tt]ap) More\b")]
    private static partial Regex AboutTheApp();
}
