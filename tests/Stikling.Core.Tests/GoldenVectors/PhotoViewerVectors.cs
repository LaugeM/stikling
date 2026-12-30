using Stikling.Core.Models;
using Stikling.Core.Photos;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Photo_viewer_choices_and_edits()
    {
        var cases = new List<Case>();
        void Add(string name, string text, double x, double y, double zoom, int viewed)
        {
            Photo At(int number, int day, bool reference = false) => new()
            {
                Id = new Guid(number, 0, 0, new byte[8]),
                TakenAt = DateTimeOffset.UnixEpoch.AddDays(day),
                IsReference = reference
            };
            var photos = new[] { At(4, 3), At(3, 1), At(2, 1), At(1, 4, true) };
            var id = photos[viewed].Id;
            var ordered = PhotoCompare.Comparable(photos);
            var pair = PhotoCompare.StartPair(ordered, id);
            cases.Add(new Case(name, new { text, x, y, zoom, id, photos = photos.Select(p => new { p.Id, p.TakenAt, p.IsReference }) },
                new
                {
                    caption = PhotoText.TidyDescription(text), frame = PhotoFrame.From(x, y, zoom),
                    ghosts = PhotoKinds.GhostChoices(photos).Select(p => p.Id),
                    ordered = ordered.Select(p => p.Id), first = pair?.First, second = pair?.Second
                }));
        }
        Add("The oldest starts with the newest.", "  New\n leaf\t today ", .5001, .4999, 1, 2);
        Add("The viewed photo starts with the oldest.", new string('a', 205), -.1, 1.4, 5, 1);
        Add("A reference cannot start a comparison.", "  ", .12345, .98765, 1.50004, 3);
        Check("photo-viewer.json", "Compare photos, choose a camera overlay, tidy a caption and frame a photo.", cases);
    }
}
