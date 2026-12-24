using System.Globalization;
using System.Text.Json;
using Stikling.Core.Crosses;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Problems;
using Stikling.Core.Timeline;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void The_story_family_and_spot_pages_read_the_same_history_in_both_languages()
    {
        var old = CultureInfo.CurrentCulture;
        var ui = CultureInfo.CurrentUICulture;
        var cases = new List<Case>();
        try
        {
            foreach (var language in new[] { "en", "da" })
            {
                CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                cases.Add(StoryPageExamples.Make(language));
            }
        }
        finally { CultureInfo.CurrentCulture = old; CultureInfo.CurrentUICulture = ui; }
        Check("plant-story-pages.json", "Read a printable story, a family and the history of rooms and spots at UTC+01:00.", cases);
    }

    private static class StoryPageExamples
    {
        private static string At(int day, int hour = 12) => $"2026-03-{day:00}T{hour:00}:15:00Z";
        // A structured move closes a stay without needing any later alias inference. Check
        // current room/spot names and merged ones using the actual Core service.
        private static (object Input, object Expected) NameReview(string language, FixedTime time)
        {
            var input = new Dictionary<string, object>();
            var expected = new Dictionary<string, object>();
            foreach (var (label, room, from, spot, old) in new (string, string, string, string?, string?)[] {
                ("control", "Atrium", "Atrium", null, null),
                ("whitespace", "Atrium", "\u0085Atrium\u0085", null, null),
                ("whitespace-spot", "Atrium", "\u0085Atrium\u0085/\u0085Shelf\u0085", "\u0085Shelf\u0085", null),
                ("whitespace-not-dotnet", "Atrium", "\u001cAtrium\u001c", null, null),
                ("ordinal", "İstanbul", "İstanbul", null, null),
                ("ordinal-merged-room", "Atrium", "İstanbul", null, "İstanbul"),
                ("ordinal-merged-room-spot", "Atrium", "İstanbul / Shelf", "Shelf", "İstanbul"),
                ("ordinal-distinct", "İstanbul", "istanbul", null, null),
            })
            {
                var places = new List<JsonElement> {
                    Json(new { id = Id(201), name = room }),
                    Json(new { id = Id(202), name = "Kitchen" })
                };
                if (old is not null)
                    places.Add(Json(new { id = Id(203), name = old, mergedIntoId = Id(201), deletedAt = At(2) }));
                if (spot is not null)
                    places.Add(Json(new { id = Id(204), name = spot, roomId = Id(old is null ? 201 : 203) }));
                var plants = new[] { Json(new { id = Id(210), nickname = "Test leaf", placeId = Id(202), createdAt = At(1) }) };
                var timeline = new[] { Json(new { id = Id(211), subjectId = Id(210), subjectType = "Plant", kind = "Change",
                    occurredAt = At(3), lines = new[] { new { key = "MovedFromTo", args = new[] { new { text = from }, new { text = "Kitchen" } } } }
                }) };
                input[label] = new { language, plants, places, timeline };
                var map = new Places(places.Select(Read<Place>));
                expected[label] = places.Select(p => p.GetProperty("id").GetGuid()).Select(target => new {
                    target, rows = SpotHistory.Of(target,map,plants.Select(Read<Plant>).ToList(),timeline.Select(Read<TimelineEntry>).ToList(),time.LocalDay)
                        .Select(r => new { r.Plant.Id, stays = r.Stays.Select(s => new { s.From,s.FromLogged,s.To,ending=s.Ending.ToString(),s.Spots }) }).ToList()
                }).ToList();
            }
            return (input,expected);
        }
        public static Case Make(string language)
        {
            var time = new FixedTime(Now, TimeSpan.FromHours(1));
            var plants = new List<JsonElement> {
                Json(new { id = Id(1), nickname = "Fern", parentPlantId = Id(2), parentIsGuess = true, fromPropagationId = Id(40),
                    placeId = Id(30), acquiredOn = "2024-06", origin = "Gift", notes = "  Small leaf.  ", source = "Old shop", sellerId = Id(82),
                    pricePaid = 700, collectionNumber = "F-7", favourite = true, quarantinedSince = "2026-03-01", count = 3, createdAt = At(3), coverPhotoId = Id(60) }),
                Json(new { id = Id(2), nickname = "Parent", parentPlantId = Id(3) }),
                Json(new { id = Id(3), nickname = "Older", parentPlantId = Id(4) }),
                Json(new { id = Id(4), nickname = "Older again", parentPlantId = Id(5) }),
                Json(new { id = Id(5), nickname = "Oldest" }),
                Json(new { id = Id(6), nickname = "a-b", parentPlantId = Id(2) }),
                Json(new { id = Id(7), nickname = "ab", parentPlantId = Id(2) }),
                Json(new { id = Id(8), nickname = "Aal", parentPlantId = Id(1), status = "Sold", leftTo = "Private recipient",
                    soldPrice = 800, placeId = Id(31), createdAt = At(2), statusSince = "2026-03-16" }),
                Json(new { id = Id(9), nickname = "Ål", parentPlantId = Id(1), placeId = Id(32), createdAt = At(2) }),
                Json(new { id = Id(10), nickname = "Fern Jr", parentPlantId = Id(8), fromPropagationId = Id(41) }),
                Json(new { id = Id(11), nickname = "Elsewhere", livesElsewhere = true, placeId = Id(30) }),
                Json(new { id = Id(12), nickname = "Old", deletedAt = At(3), parentPlantId = Id(1), placeId = Id(30) }),
                Json(new { id = Id(13), nickname = "Cycle A", parentPlantId = Id(14) }),
                Json(new { id = Id(14), nickname = "Cycle B", parentPlantId = Id(13) }),
                Json(new { id = Id(15), nickname = "Orphan", parentPlantId = Id(95) }),
                Json(new { id = Id(16), nickname = "Other orphan", parentPlantId = Id(95) })
            };
            var batches = new[] {
                Json(new { id = Id(40), type = "Seed", stage = "Done", parentPlantId = Id(2), startedOn = "2025-02-01" }),
                Json(new { id = Id(41), type = "Seed", stage = "Rooted", seedLotId = Id(85), parentPlantId = Id(3),
                    initialCount = 8, pottedUpCount = 1, startedOn = "2026-01-03" }),
                Json(new { id = Id(42), type = "Leaf", parentPlantId = Id(1), initialCount = 5, stage = "Rooted",
                    pottedUpCount = 1, failedCount = 1, splitOffCount = 1, rootedOn = "2026-01-04", medium = "Soil", startedOn = "2026-01-01" }),
                Json(new { id = Id(43), type = "Corm", stage = "Done", parentPlantId = Id(1), initialCount = 2,
                    pottedUpCount = 2, startedOn = "2026-01-02" })
            };
            var places = new[] {
                Json(new { id = Id(30), name = "Window" }),
                Json(new { id = Id(31), name = "Shelf", roomId = Id(30) }),
                Json(new { id = Id(32), name = "Next to the door" }),
                Json(new { id = Id(33), name = "Old shelf", roomId = Id(30), mergedIntoId = Id(31), deletedAt = At(3) })
            };
            JsonElement Entry(int id, int subject, string type, string kind, string text, string at, object? relatedType = null, string? logged = null) =>
                Json(new { id = Id(id), subjectId = Id(subject), subjectType = type, kind, text, occurredAt = at, createdAt = logged ?? at, relatedType });
            var timeline = new List<JsonElement> {
                Entry(100, 1, "Plant", "Created", "", At(6,23), "Propagation"),
                Entry(101, 40, "Propagation", "Photo", "Cutting caption", At(7)),
                Entry(102, 40, "Propagation", "Note", "Not carried", At(7,23)),
                Entry(103, 1, "Plant", "Change", "Placed in Previous", At(4)),
                Entry(104, 1, "Plant", "Change", "Moved from Next to the door to Window / Old shelf", At(5)),
                Entry(105, 1, "Plant", "Change", "Moved from Window / Shelf to Window", At(9)),
                Entry(106, 8, "Plant", "Change", "Placed in Window / Old shelf", At(6)),
                Entry(107, 9, "Plant", "Change", "Moved from Window to Next to the door", At(10)),
                Entry(108, 1, "Plant", "Note", "   ", At(2)),
                Entry(121,1,"Plant","Note","Later recording, same moment",At(2),logged:At(8)) };
            for (int i = 0; i < 10; i++) timeline.Add(Entry(110+i,1,"Plant","Note",$" Leaf {i} ",At(i+1)));
            var photos = Enumerable.Range(0,9).Select(i => Json(new { id = Id(60+i), subjectId = Id(1),
                subjectType = "Plant", takenAt = At(1+i/2), isReference = i == 0 })).ToList();
            photos.Add(Json(new { id = Id(71), subjectId = Id(40), takenAt = At(7), subjectType = "Propagation" }));
            photos.Add(Json(new { id = Id(72), subjectId = Id(40), takenAt = At(7,23), subjectType = "Propagation" }));
            photos.Add(Json(new { id = Id(73), subjectId = Id(1), takenAt = At(1), deletedAt = At(20) }));
            var received = new[] { Json(new { id = Id(90), subjectId = Id(1), updatedAt = At(9), items = new[] {
                new { day = "2026-03-02", kind = "Photos", text = "" },
                new { day = "2026-03-02", kind = "Note", text = " Before " } } }) };
            var lots = new[] { Json(new { id = Id(85), crossId = Id(86) }) };
            var crosses = new[] { Json(new { id = Id(86), pollenParentPlantId = Id(1), podParentPlantId = Id(3), name = "Trial" }) };
            var sellers = new[] { Json(new { id = Id(82), name = "Old shop", mergedIntoId = Id(83), deletedAt = At(1) }),
                Json(new { id = Id(83), name = "New shop" }) };
            var all = plants.Select(Read<Plant>).Where(p => !p.IsDeleted).ToList();
            var ps = batches.Select(Read<Propagation>).ToList();
            var photoRows = photos.Select(Read<Photo>).ToList();
            var es = timeline.Select(Read<TimelineEntry>).ToList();
            var book = new CrossBook(crosses.Select(Read<Cross>), lots.Select(Read<SeedLot>), ps, all);
            var map = new Places(places.Select(Read<Place>));
            var family = all.Select(p => {
                var t = PlantLineage.Tree(p, all, ps);
                var (pp, pg) = book.PollenChildrenOf(p);
                return new { p.Id, gen = PlantLineage.GenerationOf(p,all)?.Number, above = t.Ancestors.Select(a=>a.Id), t.MoreAbove,
                    siblings=t.Siblings.Select(a=>a.Id), children=t.Children.Select(c=>new { c.Plant.Id,c.Below }),
                    growing = t.Growing.Select(b=>b.Id), pollenPlants=pp.Select(q=>q.Id), pollenGrowing=pg.Select(q=>q.Id),
                    cross=book.OriginOf(p)?.FullName };
            }).ToList();
            var spots = places.Select(p => p.GetProperty("id").GetGuid()).Append(Id(99)).Select(id => {
                var target = map.Find(id);
                return new { id, found=target?.Id, name=map.NameOf(id),
                    rows=target is null ? [] : SpotHistory.Of(target.Id,map,all,es,time.LocalDay).Select(r=>new {r.Plant.Id,
                        stays=r.Stays.Select(s=>new {s.From,s.FromLogged,s.To,ending=s.Ending.ToString(),s.Spots}) }).ToList() };
            }).ToList();
            var plant = all[0];
            var cut = CarriedPhotos.PotUpDay(plant,es.Where(e=>e.SubjectId==plant.Id),time);
            var pics = PlantStory.Photos(photoRows.Where(p=>p.SubjectId==plant.Id),photoRows.Where(p=>p.SubjectId==Id(40)),cut,time);
            var notes=PlantStory.Notes(TimelineOrder.NewestFirst(es.Where(e=>e.SubjectId==plant.Id)),TimelineOrder.NewestFirst(es.Where(e=>e.SubjectId==Id(40))),cut,Read<ReceivedHistory>(received[0]),time);
            var given=PlantLineage.Given(plant,all,ps);
            var review = NameReview(language,time);
            return new Case(language, new { language, review=review.Input, plants, propagations=batches, places, timeline, photos,
                receivedHistories=received,seedLots=lots,crosses,sellers },new { family, spots, review=review.Expected, durations = new[] { -1, 0, 1, 13, 14, 59, 60, 729, 730, 1095 }.Select(d => new { days=d, text=ProblemText.Duration(d) }).ToArray(),
                    story=new { cut,photos=pics,notes=notes.Select(n=>new { pickId=n.Key,n.Day,n.Text }),
                        pickedPhotos=PlantStory.Spread(pics,6).Select(p=>p.Id),pickedNotes=PlantStory.Spread(notes,5).Select(n=>n.Key),
                        given.Rooted,given.GivenAway,given.Sold,given.FromThoseInTurn,
                        taken=given.TakenByType.Select(t=>new { type=t.Key.ToString(), count=t.Value }) } });
        }
    }
}
