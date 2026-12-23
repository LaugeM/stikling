using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Names;
using Stikling.Core.Wishlist;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Wish_screen_rules_match_the_collection()
    {
        var wishes = new[]
        {
            new Wish { Id = Id(101), Genus = "Ficta", Species = "nova", Cultivar = "Moon", Name = "Frost leaf", Priority = WishPriority.MustHave, MostToPay = 9.995m, Notes = " Side A\r\nSide B " },
            new Wish { Id = Id(102), Genus = "Ficta", Species = "nova", Cultivar = "Cloud", Priority = WishPriority.Maybe },
            new Wish { Id = Id(103), Name = "Night bell", GotOn = Today },
            new Wish { Id = Id(104), Genus = "Ficta", NameQualifier = NameQualifier.Sp, Species = "hidden" },
            new Wish { Id = Id(105), Name = "Night bell", DeletedAt = Now }
        };
        var plants = new[]
        {
            new Plant {Id = Id(201), Genus = "ficta", Species = "NOVA", Cultivar = "'Moon'"},
            new Plant {Id = Id(202), Nickname = "Night bell"},
            new Plant {Id = Id(203), Nickname = "Night bell", Status = PlantStatus.Died, GetAgain = GetAgain.No, GetAgainWhy = "No room"},
            new Plant {Id = Id(204), Nickname = "Night bell", LivesElsewhere = true}
        };
        var batches = new[]
        {
            new Propagation { Id = Id(301), Nickname = "Night bell" },
            new Propagation { Id = Id(302), Nickname = "Night bell", Stage = PropagationStage.Done }
        };
        var cases = new List<Case>();
        foreach (var query in new[] { "nova ficta", "Moon fRosT", "night bell", "hidden", " " })
        {
            var draft = new Plant { Id = Id(900), Nickname = "Night bell" };
            cases.Add(new Case($"Search [{query}] and compare the plants and wishes.", new { wishes, plants, batches, query },
                new {
                    matches = WishSearch.Wishes(wishes, query).Select(w => w.Id),
                    plants = WishSearch.Plants(plants, query).Select(p => p.Id),
                    batches = WishSearch.Propagations(batches, query).Select(p => p.Id),
                    have = wishes.Select(w => WishMatches.Have(w, plants)),
                    rank = wishes.Select(WishOrder.Rank), warnings = PlantMatches.WouldNotGetAgain(draft, plants).Select(p => p.Id),
                    basic = WishlistText.Write(wishes, null, new()), full = WishlistText.Write(wishes, null, new(true, true, false, true))
                }));
        }
        var book = new PlantNameData { Genera = [
            new GenusNames {Name="Ficta", Species=["nova","alba"], Cultivars=[new CultivarName("nova","Moon")]},
            new GenusNames {Name="Before", Now="Ficta", Synonyms=new Dictionary<string,string>{{"old","Ficta nova"}}}
        ]};
        var da = new EverydayNameData { Language="da", Plants=[new("Ficta","nova",null,["Ficta", "Lille stjerne"],true)]};
        var en = new EverydayNameData { Language="en", Plants=[new("Ficta","nova",null,["Star leaf","Night star"],true)]};
        var dict = new PlantDictionary(book,[da,en],"da");
        var suggester = new NameSuggester(dict,plants,batches);
        cases.Add(new Case("Read the same catalog as the plant name fields.",new {book,languages=new[]{da,en},plants,batches},
            new { called=dict.EverydayNames.For("Ficta","nova","Moon"), current=dict.Current("Before","old").Item2,
                genus=suggester.Suggest(NameField.Genus,"fi",null,null), species=suggester.Suggest(NameField.Species,"Ficta","n",null),
                cultivar=suggester.Suggest(NameField.Cultivar,"Ficta","nova",null), search=suggester.Search("star") }));
        Check("wish-screen.json", "Read the wishlist and its name matches, share options and optional past-plant warning.", cases);
    }
}
