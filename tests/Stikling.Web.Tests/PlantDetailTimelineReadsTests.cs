using Bunit;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.Propagations;

namespace Stikling.Web.Tests;

public class PlantDetailTimelineReadsTests : PlantPageTestSupport
{
    [Fact]
    public async Task Loading_a_plant_with_many_cuttings_does_not_add_extra_timeline_reads()
    {
        var solo = await AddPlantAsync("Solo");
        var cutSolo = PlantPage(solo.Id);
        cutSolo.WaitForAssertion(() => Assert.Contains("Solo", cutSolo.Markup));
        var soloReads = TimelineStore.Reads;

        var parent = await AddPlantAsync("Monstera");
        var propagations = Services.GetRequiredService<IPropagationRepository>();
        for (var i = 0; i < 6; i++)
        {
            var cutting = new Propagation
            {
                Nickname = $"Cutting {i}",
                ParentPlantId = parent.Id,
                StartedOn = Today.AddDays(-10 - i)
            };
            await propagations.SaveAsync(cutting);
            await TimelineStore.AddAsync(new TimelineEntry
            {
                SubjectType = SubjectType.Propagation,
                SubjectId = cutting.Id,
                Kind = TimelineKind.Note,
                OccurredAt = Clock.GetUtcNow().AddDays(-i),
                Text = "Rooting"
            });
        }

        var readsBefore = TimelineStore.Reads;
        var cutParent = PlantPage(parent.Id);
        cutParent.WaitForAssertion(() => Assert.Contains("Monstera", cutParent.Markup));
        var parentReads = TimelineStore.Reads - readsBefore;

        Assert.Equal(soloReads, parentReads);
    }
}
