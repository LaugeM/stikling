using System.Globalization;
using System.Text.Json;
using Stikling.Core.Backup;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Photo_folders_match_the_ZIP_the_web_plans() =>
        Check("photo-folders.json", "Plan the folders of a ZIP of the photos in `language`, with each file named by the time at `offsetMinutes` from UTC. Compare the ids and paths in order.", PhotoFolderExamples.Cases());

    private static class PhotoFolderExamples
    {
        private const string Created = "2026-01-01T00:00:00.0000000+00:00";
        private const string Deleted = "2026-05-05T12:00:00.0000000+00:00";

        private sealed record Collection(
            string Name, JsonElement[] Plants, JsonElement[] Propagations, JsonElement[] Pots, JsonElement[] Photos,
            JsonElement[] Places, bool IncludeGone = true, bool IncludeReferences = true, int OffsetMinutes = 60);

        public static List<Case> Cases()
        {
            var collections = new List<Collection>
            {
                new("an empty collection", [], [], [], [], []),
                EverySubjectType(),
                Pots(),
                UnsafeNames(),
                SameFolderNames(),
                SameMinute(),
                ShelfPhotos(),
            };
            var gone = GoneAndReferences();
            foreach (var includeGone in new[] { false, true })
                foreach (var includeReferences in new[] { false, true })
                    collections.Add(gone with
                    {
                        Name = $"gone {(includeGone ? "included" : "left out")} and references {(includeReferences ? "kept" : "left out")}",
                        IncludeGone = includeGone,
                        IncludeReferences = includeReferences,
                    });
            var midnight = AroundMidnight();
            foreach (var offset in new[] { 0, 120, -300, 330 })
                collections.Add(midnight with { Name = $"photos taken near midnight at {offset} minutes", OffsetMinutes = offset });

            var cases = new List<Case>();
            foreach (var language in new[] { "en", "da" })
            {
                CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                foreach (var c in collections)
                    cases.Add(Run(c, language));
            }
            return cases;
        }

        private static Case Run(Collection c, string language)
        {
            var zone = new FixedTime(Now, TimeSpan.FromMinutes(c.OffsetMinutes)).LocalTimeZone;
            var plan = PhotoFolders.Plan(
                c.Plants.Select(Read<Plant>), c.Propagations.Select(Read<Propagation>), c.Pots.Select(Read<Pot>),
                c.Photos.Select(Read<Photo>), new PhotoFolderOptions(c.IncludeGone, c.IncludeReferences), zone,
                new Places(c.Places.Select(Read<Place>)));

            return new Case($"{c.Name} {language}",
                new
                {
                    language, offsetMinutes = c.OffsetMinutes, includeGone = c.IncludeGone, includeReferences = c.IncludeReferences,
                    plants = c.Plants, propagations = c.Propagations, pots = c.Pots, photos = c.Photos, places = c.Places,
                },
                plan.Select(p => new { id = p.PhotoId, path = p.Path }).ToArray());
        }

        private static string At(int hour, int minute, int second = 0) =>
            $"2026-10-15T{hour:00}:{minute:00}:{second:00}.0000000+00:00";

        private static string CreatedOn(int day) => $"2026-02-{day:00}T00:00:00.0000000+00:00";

        private static JsonElement Photo(int n, string subjectType, int subject, string takenAt, string createdAt = Created) =>
            Json(new { id = Id(n), createdAt, subjectType, subjectId = Id(subject), takenAt });

        private static JsonElement Reference(int n, string subjectType, int subject, string takenAt) =>
            Json(new { id = Id(n), createdAt = Created, subjectType, subjectId = Id(subject), takenAt, isReference = true });

        private static Collection EverySubjectType() => new("every subject type",
            [
                Json(new { id = Id(1), createdAt = Created, nickname = "Big Monstera", collectionNumber = "117" }),
                Json(new { id = Id(2), createdAt = Created, nickname = "Ficus" }),
                Json(new { id = Id(3), createdAt = Created, genus = "hoya", species = "CARNOSA", collectionNumber = "  7 A  " }),
                Json(new { id = Id(4), createdAt = Created }),
                Json(new { id = Id(5), createdAt = Created, collectionNumber = "   " }),
                Json(new { id = Id(6), createdAt = Created, nameQualifier = "Unknown", collectionNumber = "9" }),
                Json(new { id = Id(7), createdAt = Created, genus = "Hoya", species = "carnosa", nameQualifier = "Sp", nameNote = "EPC 123" }),
                Json(new { id = Id(8), createdAt = Created, genus = "Hoya", species = "carnosa", nameQualifier = "Cf", cultivar = "'Gold'" }),
                Json(new { id = Id(9), createdAt = Created, genus = "İRİS", species = "ΟΔΟΣ" }),
                Json(new { id = Id(10), createdAt = Created, genus = "ıRIS", species = "SıRA" }),
                // .NET trims U+0085, which Kotlin's own trim leaves
                Json(new { id = Id(11), createdAt = Created, genus = "Hoya\u0085", species = "\u0085kerrii" }),
                Json(new { id = Id(12), createdAt = Created, genus = "\u0085" }),
            ],
            [
                Json(new { id = Id(21), createdAt = Created, nickname = "Coleus", startedOn = "2026-09-03" }),
                Json(new { id = Id(22), createdAt = Created, startedOn = "2025-01-31" }),
                Json(new { id = Id(23), createdAt = Created, nameQualifier = "Unknown", startedOn = "2026-12-01" }),
                Json(new { id = Id(24), createdAt = Created, genus = "Pothos" }),
            ],
            [Json(new { id = Id(41), createdAt = Created, name = "  Clear nursery pot  " })],
            [
                Photo(101, "Plant", 1, At(10, 0)), Photo(102, "Plant", 2, At(10, 1)), Photo(103, "Plant", 3, At(10, 2)),
                Photo(104, "Plant", 4, At(10, 3)), Photo(105, "Plant", 5, At(10, 4)), Photo(106, "Plant", 6, At(10, 5)),
                Photo(107, "Plant", 7, At(10, 6)), Photo(108, "Plant", 8, At(10, 7)), Photo(109, "Plant", 9, At(10, 8)),
                Photo(110, "Plant", 10, At(10, 9)), Photo(111, "Plant", 11, At(10, 10)), Photo(112, "Plant", 12, At(10, 11)),
                Photo(121, "Propagation", 21, At(11, 0)), Photo(122, "Propagation", 22, At(11, 1)),
                Photo(123, "Propagation", 23, At(11, 2)), Photo(124, "Propagation", 24, At(11, 3)),
                Photo(141, "Pot", 41, At(12, 0)), Photo(151, "Place", 51, At(13, 0)),
                Photo(161, "Wish", 61, At(14, 0)),
                Json(new { id = Id(162), createdAt = Created, subjectId = Id(1), takenAt = At(15, 0) }),
            ],
            [Json(new { id = Id(51), createdAt = Created, name = "Stue" })]);

        private static Collection Pots()
        {
            var pots = new List<JsonElement>();
            var n = 1000;
            void Add(object pot) => pots.Add(pot is JsonElement row ? row : Json(pot));
            foreach (var colour in Enum.GetNames<PotColour>())
                Add(new { id = Id(n++), createdAt = Created, colour, material = "Ceramic", group = "Outer" });
            foreach (var group in Enum.GetNames<PotGroup>())
                foreach (var material in Enum.GetNames<PotMaterial>())
                {
                    Add(new { id = Id(n++), createdAt = Created, material, group });
                    Add(new { id = Id(n++), createdAt = Created, material, group, colour = "Grey" });
                }
            Add(new { id = Id(n++), createdAt = Created });
            Add(new { id = Id(n++), createdAt = Created, name = "Named", colour = "White", material = "Metal", group = "Outer" });
            Add(new { id = Id(n++), createdAt = Created, name = "   ", colour = "Blue" });
            Add(new { id = Id(n++), createdAt = Created, name = "Deleted pot", deletedAt = Deleted });
            var photos = Enumerable.Range(1000, n - 1000).Select(pot => Photo(pot + 1000, "Pot", pot, At(8, pot % 60))).ToArray();
            return new("pots with and without a name, with each colour, material and group", [], [], pots.ToArray(), photos, []);
        }

        private static Collection UnsafeNames()
        {
            string[] names =
            [
                "a/b\\c:d*e?f\"g<h>i|j", "  too   many   spaces  ", "Ends with dots...", "Ends with dot and space. . ", "Tab\there\u0001",
                "line\nbreak", "C1\u0085control", "", "???", "...", "CON", "prn", "Aux", "NUL", "COM1", "com9.old", "LPT1", "lpt9.txt",
                "CON.", "con .txt", "COM0", "LPT10", "Console", ".hidden", "a.b.c", "non\u00a0breaking\u00a0\u00a0space",
                new string('x', 100), new string('a', 79) + " bbb", new string('b', 79) + ". more", new string('c', 80),
                new string('d', 78) + "..ee", new string('e', 78) + "🌿 leaf", "🌿 Monstera 🌿", "Æblerødgrød med fløde",
            ];
            var plants = names.Select((name, i) => Json(new { id = Id(1 + i), createdAt = CreatedOn(1), nickname = name })).ToList();
            plants.Add(Json(new { id = Id(90), createdAt = CreatedOn(1), nickname = "Number/slash", collectionNumber = "1/2:3" }));
            plants.Add(Json(new { id = Id(91), createdAt = CreatedOn(1), nickname = "CON", collectionNumber = "5" }));
            var photos = plants.Select((_, i) => Photo(101 + i, "Plant", i < names.Length ? 1 + i : 90 + i - names.Length, At(9, i % 60))).ToArray();
            return new("names with characters, device names, dots and lengths that aren't allowed", plants.ToArray(),
                [Json(new { id = Id(200), createdAt = CreatedOn(1), nickname = new string('p', 90), startedOn = "2026-03-03" })],
                [Json(new { id = Id(300), createdAt = CreatedOn(1), name = "NUL" })],
                [.. photos, Photo(300, "Propagation", 200, At(10, 0)), Photo(301, "Pot", 300, At(10, 1)), Photo(302, "Place", 400, At(10, 2))],
                [Json(new { id = Id(400), createdAt = CreatedOn(1), name = "A: very <odd> room?" })]);
        }

        private static Collection SameFolderNames()
        {
            // The id decides the order when two are as old, and the ids here are out of order on purpose
            (int N, string Name, int Day)[] plants =
            [
                (1, "Pothos", 5), (2, "pothos", 2), (3, "POTHOS", 1), (5, "Twin", 3), (4, "twin", 3), (6, "Twin", 3),
                (7, "Æble", 4), (8, "æble", 4), (9, "Pothos (2)", 6), (10, "a/b", 7), (11, "a?b", 7), (12, "Same.", 8), (13, "Same", 8),
            ];
            var photos = plants.Select(p => Photo(100 + p.N, "Plant", p.N, At(1, p.N))).ToList();
            photos.Add(Photo(201, "Propagation", 201, At(2, 0)));
            photos.Add(Photo(202, "Propagation", 202, At(2, 1)));
            photos.Add(Photo(203, "Propagation", 203, At(2, 2)));
            photos.Add(Photo(301, "Pot", 301, At(3, 0)));
            photos.Add(Photo(302, "Pot", 302, At(3, 1)));
            photos.Add(Photo(401, "Place", 401, At(4, 0)));
            photos.Add(Photo(402, "Place", 402, At(4, 1)));
            return new("subjects with the same folder name",
                plants.Select(p => Json(new { id = Id(p.N), createdAt = CreatedOn(p.Day), nickname = p.Name })).ToArray(),
                [
                    Json(new { id = Id(201), createdAt = CreatedOn(2), nickname = "Pothos", startedOn = "2026-03-01" }),
                    Json(new { id = Id(202), createdAt = CreatedOn(1), nickname = "pothos", startedOn = "2026-03-31" }),
                    Json(new { id = Id(203), createdAt = CreatedOn(3), nickname = "Pothos", startedOn = "2026-04-01" }),
                ],
                [
                    Json(new { id = Id(301), createdAt = CreatedOn(2), name = "Pothos" }),
                    Json(new { id = Id(302), createdAt = CreatedOn(1), name = "POTHOS" }),
                ],
                photos.ToArray(),
                [
                    Json(new { id = Id(401), createdAt = CreatedOn(2), name = "Shelf" }),
                    Json(new { id = Id(402), createdAt = CreatedOn(1), name = "shelf" }),
                ]);
        }

        private static Collection SameMinute() => new("photos in the same minute",
            [
                Json(new { id = Id(1), createdAt = Created, nickname = "Ficus" }),
                Json(new { id = Id(2), createdAt = Created, nickname = "Hoya" }),
                Json(new { id = Id(3), createdAt = Created, nickname = "Equal times" }),
            ],
            [], [],
            [
                Photo(101, "Plant", 1, At(10, 5, 40)),
                Photo(102, "Plant", 1, At(10, 5, 10)),
                Photo(103, "Plant", 1, At(10, 5, 50)),
                Photo(104, "Plant", 2, At(10, 5, 20)),
                Photo(105, "Plant", 2, At(10, 5, 30)),
                Reference(106, "Plant", 1, At(10, 5, 0)),
                // The same moment written with another offset
                Photo(107, "Plant", 2, "2026-10-15T12:05:25.0000000+02:00"),
                // The same times, so the id decides, whatever order they come in
                Photo(112, "Plant", 3, At(11, 0)),
                Photo(111, "Plant", 3, At(11, 0)),
                Photo(113, "Plant", 3, At(11, 0), "2025-01-01T00:00:00.0000000+00:00"),
                Photo(110, "Plant", 3, "2026-10-15T11:00:00.0000001+00:00"),
            ],
            []);

        private static Collection GoneAndReferences()
        {
            var plants = new List<JsonElement>
            {
                Json(new { id = Id(1), createdAt = Created, nickname = "Active" }),
                Json(new { id = Id(2), createdAt = Created, nickname = "Died", status = "Died" }),
                Json(new { id = Id(3), createdAt = Created, nickname = "Given away", status = "GivenAway" }),
                Json(new { id = Id(4), createdAt = Created, nickname = "Sold", status = "Sold" }),
                Json(new { id = Id(5), createdAt = Created, nickname = "Potted in with another", pottedWithPlantId = Id(1) }),
                Json(new { id = Id(6), createdAt = Created, nickname = "Lives elsewhere", livesElsewhere = true }),
                Json(new { id = Id(7), createdAt = Created, nickname = "Deleted", deletedAt = Deleted }),
                // An older gone plant with the name of one still here takes the plain folder name when it is included
                Json(new { id = Id(8), createdAt = "2025-01-01T00:00:00.0000000+00:00", nickname = "Active", status = "Died" }),
            };
            var propagations = Enum.GetNames<PropagationStage>()
                .Select((stage, i) => Json(new { id = Id(21 + i), createdAt = Created, nickname = stage, stage, startedOn = "2026-01-01" }))
                .Append(Json(new { id = Id(30), createdAt = Created, nickname = "Deleted batch", startedOn = "2026-01-01", deletedAt = Deleted }))
                .ToArray();
            var photos = new List<JsonElement>();
            for (var i = 1; i <= 8; i++)
                photos.Add(Photo(100 + i, "Plant", i, At(1, i)));
            for (var i = 0; i < 5; i++)
                photos.Add(Photo(121 + i, "Propagation", 21 + i, At(2, i)));
            photos.Add(Photo(130, "Propagation", 30, At(2, 30)));
            photos.Add(Photo(131, "Plant", 99, At(3, 0)));
            photos.Add(Photo(132, "Propagation", 99, At(3, 1)));
            photos.Add(Photo(133, "Pot", 99, At(3, 2)));
            photos.Add(Reference(140, "Plant", 1, At(1, 1)));
            photos.Add(Reference(141, "Plant", 1, At(1, 1, 30)));
            photos.Add(Reference(142, "Propagation", 21, At(4, 0)));
            photos.Add(Reference(143, "Pot", 41, At(4, 1)));
            photos.Add(Reference(144, "Place", 51, At(4, 2)));
            photos.Add(Json(new { id = Id(150), createdAt = Created, subjectType = "Plant", subjectId = Id(1), takenAt = At(5, 0), deletedAt = Deleted }));
            photos.Add(Photo(151, "Pot", 41, At(5, 1)));
            return new("gone and references", plants.ToArray(), propagations,
                [Json(new { id = Id(41), createdAt = Created, name = "Pot" })], photos.ToArray(),
                [Json(new { id = Id(51), createdAt = Created, name = "Shelf" })]);
        }

        private static Collection ShelfPhotos()
        {
            JsonElement[] places =
            [
                Json(new { id = Id(501), createdAt = CreatedOn(1), name = "Living room" }),
                Json(new { id = Id(502), createdAt = CreatedOn(2), name = "On top of the PC", roomId = Id(501) }),
                Json(new { id = Id(503), createdAt = CreatedOn(3), name = "Lounge", mergedIntoId = Id(501), deletedAt = Deleted }),
                Json(new { id = Id(504), createdAt = CreatedOn(4), name = "Removed", deletedAt = Deleted }),
                Json(new { id = Id(505), createdAt = CreatedOn(5), name = "Spot of a removed room", roomId = Id(504) }),
                Json(new { id = Id(506), createdAt = CreatedOn(6), name = "Merged twice", mergedIntoId = Id(503), deletedAt = Deleted }),
                Json(new { id = Id(507), createdAt = CreatedOn(7), name = "Merged into a removed one", mergedIntoId = Id(504), deletedAt = Deleted }),
                Json(new { id = Id(508), createdAt = CreatedOn(8), name = "Living room / On top of the PC" }),
                Json(new { id = Id(509), createdAt = CreatedOn(9), name = "Place removed" }),
                Json(new { id = Id(510), createdAt = CreatedOn(10), name = "Nothing here" }),
            ];
            var photos = new[] { 502, 501, 503, 504, 505, 506, 507, 508, 509, 599 }
                .Select((place, i) => Photo(101 + i, "Place", place, At(10, i)))
                .Append(Json(new { id = Id(120), createdAt = Created, subjectType = "Place", subjectId = Id(510), takenAt = At(11, 0), deletedAt = Deleted }))
                .Append(Photo(121, "Place", 501, At(10, 1, 30)))
                .Append(Reference(122, "Place", 502, At(12, 0)))
                .ToArray();
            return new("shelf photos of rooms, spots and merged and removed places", [], [], [], photos, places);
        }

        private static Collection AroundMidnight()
        {
            string[] times =
            [
                "2026-03-31T23:30:00.0000000+00:00", "2026-04-01T00:30:00.0000000+00:00", "2026-12-31T22:00:00.0000000+00:00",
                "2027-01-01T04:59:59.9999999+00:00", "2026-06-01T00:15:00.0000000+02:00", "2026-06-01T23:45:00.0000000-03:00",
            ];
            return new("photos taken near midnight",
                [Json(new { id = Id(1), createdAt = Created, nickname = "Ficus" })], [], [],
                times.Select((takenAt, i) => Photo(101 + i, "Plant", 1, takenAt)).ToArray(), []);
        }
    }
}
