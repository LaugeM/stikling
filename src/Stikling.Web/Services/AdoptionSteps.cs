using Microsoft.Extensions.Logging;
using Stikling.Core.Pots;
using Stikling.Core.Propagations;
using Stikling.Core.Sellers;
using Stikling.Core.Sync;

namespace Stikling.Web.Services;

/// <summary>What <see cref="Adoption"/> does in the app.</summary>
public static class AdoptionSteps
{
    private const string CoversCarriedKey = "covers-carried";

    public static Adoption Create(
        SellerService sellers, PotService pots, PropagationService propagations, DeviceFiles files, ILogger<Adoption> logger) =>
        new(
            [
                new("Turning Source text into sellers", sellers.AdoptSourcesAsync),
                new("Turning Container text into containers", pots.AdoptContainersAsync),
                // Plants potted up before their cutting's cover was carried over take it, once per device.
                // Run again, it would put back a cover someone has since removed
                new("Giving potted-up plants their cutting's cover", async () =>
                {
                    if (await files.GetAsync(CoversCarriedKey) is not null)
                        return 0;
                    var changed = await propagations.CarryCoversAsync();
                    await files.SetAsync(CoversCarriedKey, "yes");
                    return changed;
                }),
            ],
            (step, e) => logger.LogWarning(e, "{What} failed", step.What));
}
