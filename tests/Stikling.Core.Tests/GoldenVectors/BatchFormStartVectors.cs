using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.Pots;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.Settings;
using Stikling.Core.Wishlist;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Starting_a_batch_form_matches_the_web_page_service()
    {
        Check("batch-form-start.json", "PropagationForms.NewAsync chooses the parent, wish or empty start before a save.",
            await BatchFormStart.Cases());
    }

    private static class BatchFormStart
    {
        public static async Task<List<Case>> Cases()
        {
            var plants = new FakePlantRepository();
            var propagations = new FakePropagationRepository();
            var photos = new FakePhotoRepository();
            var wishes = new FakeWishRepository();
            var timeline = new FakeTimelineRepository();
            var forms = new PropagationForms(plants, propagations, new FakeSoilMixRepository(),
                new PropagationService(propagations, plants, timeline, new FakePropagationCareLogRepository(), new FakeCareLogRepository(), photos, Time),
                new WishService(wishes, photos, Time),
                new PlantNameService(new FakePlantNameSource(PlantNameData.Empty), plants, propagations,
                    new SettingsService(new FakeSettingsRepository()), new FakeDeviceLanguages()),
                new RoomService(new FakePlaceRepository(), plants, propagations),
                new SellerService(new FakeSellerRepository(), plants, propagations),
                new PotService(new FakePotRepository(), plants, photos, propagations), Time);
            var parent = new Plant { Id = Id(101), Genus = "Ficta", Nickname = "Big", CollectionNumber = "#15" };
            var wish = new Wish { Id = Id(102), Name = "Small cutting", FoundAt = "Practice fair" };
            await plants.SaveAsync(parent);
            await wishes.SaveAsync(wish);
            var results = new List<Case>();
            foreach (var (name, p, w) in new (string, Guid?, Guid?)[] {
                ("Empty start", null, null), ("Parent before wish",parent.Id,wish.Id),
                ("Wish without genus",null,wish.Id), ("Missing parent falls back to wish",Id(199),wish.Id) })
            {
                var form = await forms.NewAsync(p,w, _ => value => value.ToString());
                var batch = form.Propagation;
                results.Add(new Case(name, new { parentId=p, wishId=w, today=Today, parent=new { parent.Id, parent.Genus, parent.Nickname, parent.CollectionNumber }, wish=new { wish.Id, wish.Name, wish.FoundAt } },
                    new { batch.Genus, batch.Nickname, batch.ParentPlantId, batch.CollectionNumber, batch.Source,
                        batch.InitialCount, batch.Type, batch.Medium, batch.StartedOn, wishHere=form.WishHere?.Id }));
            }
            return results;
        }
    }
}
