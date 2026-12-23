using Stikling.Core.Crosses;
using Stikling.Core.Models;
using Stikling.Core.Pots;
using Stikling.Core.Propagations;
using Stikling.Core.Sellers;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Batch_screen_review_compares_the_wire_values_as_the_web_reads_them() =>
        Check("batch-form-review.json", "The form reads enum wire values for ready-by, previous setups and seeds, and recognizes a typed name.", BatchScreenReview.Cases());

    private static class BatchScreenReview
    {
        public static List<Case> Cases()
        {
            var cases = new List<Case>();
            foreach (var (name,type,medium,aid) in new (string,object,object,object)[] {
                ("Numbers",3,0,4), ("Quoted numbers","3","0","4"), ("Mixed case","sEeD","sOiL","humidityDome") })
            {
                var raw = Json(new { type, medium, rootingAids = new[] {aid}, startedOn = "2026-01-01", rootedOn = "2026-01-03" });
                var batch = Read<Propagation>(raw);
                var collection = new [] { batch, batch, batch };
                var subject = new Propagation { Type = PropagationType.Seed, Medium = GrowingMedium.Soil, RootingAids = [RootingAid.HumidityDome] };
                var target = new DateOnly(2026, 2, 1);
                var seed = ReadyBy.For(PropagationType.Seed, GrowingMedium.Soil, target, collection);
                var cutting = ReadyBy.For(PropagationType.Cutting, GrowingMedium.Water, target, collection);
                cases.Add(new Case(name,new { action="ready", raw },new { seeds=seed.Compared, cuttings=cutting.Compared,
                    seed.StartBy, same=LastTime.SameSetup(batch,subject) }));
            }
            foreach (object? unit in new object?[] { "Seeds","Grams","0","1","unknown","grams",0,1,7,null })
            {
                var raw = Json(new { amount=5, amountUnit=unit });
                var lot = Read<SeedLot>(raw);
                cases.Add(new Case("Unit " + raw.GetProperty("amountUnit").GetRawText(),new { action="unit", raw },SeedAmounts.SeedCount(lot.Amount,lot.AmountUnit) ?? 1));
            }
            foreach (var typed in new[] { "Glass\u00a0Jar", "  Glass\u0085\u2003Jar  ", "Glass Jar" })
                cases.Add(new Case("Whitespace " + string.Join("-",typed.Select(c => (int)c)), new { action="name", typed },
                    new { pot=ContainerName.Same(typed,"Glass Jar"), seller=SellerName.Same(typed,"Glass Jar") }));
            return cases;
        }
    }
}
