using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.Sharing;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Receiving_a_copy_matches_the_records_the_web_stores() =>
        Check("receiving.json",
            "ReceivingService.AddAsync keeps a share link's copy as the friend's own plant or propagation, with the " +
            "arrived entry, the received history and the photos. input holds the copy, the request and now. expected " +
            "holds each record as the web stores it, with every field the model has, createdAt at now and updatedAt " +
            "left out, which the device's own clock sets. No one is signed in, so createdBy is null. Every id is made " +
            "from the copy's own, so the same copy gives the same records on every device. plant or propagation is " +
            "null for the kind the copy isn't, and photos are oldest first.",
            await ReceivingSupport.Cases());

    private static class ReceivingSupport
    {
        // The giver's ids, fixed so the ids made from them come out the same on every run
        private static readonly Guid GiverPlant = Id(50);
        private static readonly Guid GiverFern = Id(51);
        private static readonly Guid GiverBare = Id(52);
        private static readonly Guid GiverCutting = Id(53);
        private static readonly Guid PhotoA = Id(61);
        private static readonly Guid PhotoB = Id(62);
        private static readonly Guid PhotoC = Id(63);
        private static readonly Guid PlaceId = Id(70);

        // Noon on the day, in the giver's zone, two hours ahead of here
        private static DateTimeOffset At(int month, int day) => new(2026, month, day, 12, 0, 0, TimeSpan.FromHours(2));

        /// <summary>
        /// The record as the web stores it: every field the model has, with createdAt the moment of the case,
        /// which is when the browser's store would stamp it, and updatedAt left out, since that clock sets it too.
        /// </summary>
        private static JsonObject? Stored<T>(T? record) where T : Entity
        {
            if (record is null)
                return null;
            var stored = JsonSerializer.SerializeToNode(record, JsonSerializerOptions.Web)!.AsObject();
            stored["createdAt"] = Now;
            stored.Remove("updatedAt");
            return stored;
        }

        public static async Task<List<Case>> Cases()
        {
            var cases = new List<Case>();

            async Task Run(string name, ShareCopy copy, ReceiveRequest request)
            {
                // The fakes of ReceivingServiceTests, with a clock that always reads now
                var plants = new FakePlantRepository();
                var propagations = new FakePropagationRepository();
                var timeline = new FakeTimelineRepository();
                var photos = new FakePhotoRepository();
                var histories = new FakeReceivedHistoryRepository();
                var fetcher = new FakeReceivedPhotos(); // every photo comes across
                var service = new ReceivingService(plants, propagations, timeline, photos, histories, fetcher, Time);

                var result = await service.AddAsync("tok", copy, request);
                Assert.Equal(0, result.Failed);

                var entry = Assert.Single(timeline.Entries);
                var history = histories.Histories[ReceivingService.HistoryIdOf(copy)];
                cases.Add(new Case(name,
                    new { copy, request, now = Now },
                    new
                    {
                        plant = Stored(plants.Plants.GetValueOrDefault(result.SubjectId)),
                        propagation = Stored(propagations.Propagations.GetValueOrDefault(result.SubjectId)),
                        timeline = Stored(entry),
                        history = Stored(history),
                        photos = photos.Photos.Values.OrderBy(p => p.TakenAt).ThenBy(p => p.Id).Select(p => Stored(p)).ToList()
                    }));
            }

            await Run("A plant keeps the copy's names and qualifier, and comes from the giver into the place picked.",
                new ShareCopy(1, SubjectType.Plant, GiverPlant, "Mona", "Monstera", "deliciosa", "Thai Constellation", null, null,
                [
                    new ShareCopyItem(new DateOnly(2026, 9, 1), "first day", ShareItemKind.Photos, null,
                        [new ShareCopyPhoto(PhotoA, 1600, 1200, null, At(9, 1))]),
                    new ShareCopyItem(new DateOnly(2026, 9, 5), "day 4", ShareItemKind.Note, "New leaf on the left",
                        [new ShareCopyPhoto(PhotoB, 1200, 1600, null, At(9, 5))]),
                    new ShareCopyItem(new DateOnly(2026, 9, 8), null, ShareItemKind.Milestone, "First root", [])
                ], NameQualifier.Cf, "Sumatra EPC 123"),
                new ReceiveRequest("  Mona Jr  ", " Anna ", PlaceId));

            // The cover photo is on two items of the copy and keeps the frame it had on the giver's page
            var framed = new ShareCopyPhoto(PhotoB, 1600, 1200, new PhotoFrame(0.3, 0.6, 2.5), At(9, 5), "  A   leaf  ");
            await Run("The framed cover photo is stored once though the copy lists it twice, and becomes the cover.",
                new ShareCopy(1, SubjectType.Plant, GiverFern, "Fern", "Nephrolepis", "exaltata", null, null, PhotoB,
                [
                    new ShareCopyItem(new DateOnly(2026, 9, 1), "first day", ShareItemKind.Photos, null,
                        [new ShareCopyPhoto(PhotoA, 1600, 1200, null, At(9, 1))]),
                    new ShareCopyItem(new DateOnly(2026, 9, 5), "day 4", ShareItemKind.Photos, null, [framed]),
                    new ShareCopyItem(new DateOnly(2026, 9, 8), null, ShareItemKind.Note, "Growing", [framed])
                ]),
                new ReceiveRequest(null, null, null));

            await Run("An empty nickname falls back to the copy's name when the copy has no genus.",
                new ShareCopy(1, SubjectType.Plant, GiverBare, "Mona", null, null, null, null, null,
                [
                    new ShareCopyItem(new DateOnly(2026, 9, 1), null, ShareItemKind.Note, "Still small", [])
                ]),
                new ReceiveRequest("  ", null, null));

            // The giver's zone can be a day ahead, so days ahead of today are capped at today
            await Run("A propagation caps its days ahead of today and keeps the rooted day, the count and the place.",
                new ShareCopy(1, SubjectType.Propagation, GiverCutting, "Mona cutting", "Monstera", "deliciosa", null,
                    new ShareCopyPropagation(PropagationType.Corm, GrowingMedium.Leca, new DateOnly(2026, 10, 1),
                        new DateOnly(2026, 11, 5), new DateOnly(2026, 11, 20), null, new DateOnly(2026, 10, 20)),
                    null,
                [
                    new ShareCopyItem(new DateOnly(2026, 10, 1), "day 0", ShareItemKind.Milestone, "Started in LECA", []),
                    new ShareCopyItem(new DateOnly(2026, 10, 10), null, ShareItemKind.Photos, null,
                        [new ShareCopyPhoto(PhotoC, 900, 1200, null, At(10, 10))]),
                    new ShareCopyItem(new DateOnly(2026, 10, 20), "day 19", ShareItemKind.Milestone, "First root", [])
                ]),
                new ReceiveRequest("Cutting", "Anna", PlaceId, Count: 3));

            return cases;
        }
    }
}
