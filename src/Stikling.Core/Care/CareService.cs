using System.Globalization;
using Stikling.Core.Feeds;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Products;
using Stikling.Core.Text;
using Stikling.Core.Timeline;
using Strings = Stikling.Core.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Care;

/// <summary>One plant watered, or topped up, on the watering screen, with the feed picked for it (or none) and a note (or none).</summary>
public sealed record PassWatering(Guid PlantId, CareKind Kind, Feed? Feed, string? Notes = null);

/// <summary>
/// Writing to the care log. The entry is always saved; the plant's history only gets a line
/// for the notable kinds, so a weekly watering doesn't bury the photos and notes.
/// </summary>
public sealed class CareService(
    ICareLogRepository logs,
    ITimelineRepository timeline,
    IPlantRepository plants,
    IFeedRepository feeds,
    IProductRepository products,
    IOwnCareKindRepository ownKinds,
    TimeProvider time)
{
    private DateOnly Today => time.Today();

    /// <summary>
    /// Whether a repot, flush or prune also gets a line on the plant's history. The app turns it off for a
    /// helper in a shared collection: a helper can't send history lines of that kind, so one would only
    /// show on their own device.
    /// </summary>
    public bool WritesHistory { get; set; } = true;

    /// <summary>A blank entry for one plant, dated today.</summary>
    public CareLog Start(Guid plantId, CareKind kind = CareKind.Watered) =>
        new() { PlantId = plantId, Kind = kind, OccurredOn = Today };

    /// <summary>
    /// Saves one care entry and, for the notable kinds, records it on the plant's history. A
    /// watering of a plant set to get a feed with the water also logs the feed, when it is due.
    /// </summary>
    public async Task LogAsync(CareLog entry, Func<Enum, string> label)
    {
        // The watering is what was done, so a feed entry that doesn't pass is left out rather than stopping it
        var extra = await PlanFeedAsync(entry, null);
        if (extra is not null && extra.Validate(Today).Count > 0)
            extra = null;

        await logs.SaveAsync(entry);
        await RecordAsync(entry, label);
        if (extra is not null)
        {
            await logs.SaveAsync(extra);
            await RecordAsync(extra, label);
        }
    }

    /// <summary>
    /// Logs a note of how full a plant's reservoir is, 0 to 100, for a day. It counts as neither
    /// watering nor feeding, so it is stored as Rotated with the fixed reservoir reading own kind,
    /// which an older version shows as an entry named like the one stored on it.
    /// </summary>
    public async Task<CareLog> LogReservoirAsync(Guid plantId, int level, Func<Enum, string> label, DateOnly? on = null, string? notes = null)
    {
        var entry = Start(plantId, CareKind.Rotated);
        entry.OwnKindId = CareKinds.ReservoirReadingId;
        entry.OwnKindName = Strings.Care.ReservoirReadingName;
        entry.ReservoirLevel = level;
        entry.Notes = Clean(notes);
        if (on is { } day)
            entry.OccurredOn = day;
        if (entry.Validate(Today).FirstOrDefault() is { } error)
            throw new InvalidOperationException(error);
        await LogAsync(entry, label);
        return entry;
    }

    /// <summary>
    /// The same thing done to several plants at once, e.g. "fertilised all the semi-hydro
    /// plants". Each plant gets its own entry so its own history stays right.
    /// </summary>
    public async Task<int> LogManyAsync(
        IEnumerable<Guid> plantIds,
        CareKind kind,
        DateOnly occurredOn,
        string? notes,
        Func<Enum, string> label,
        int? moisture = null,
        IReadOnlyList<ProductDose>? products = null,
        Feed? feed = null,
        decimal? waterLitres = null,
        decimal? ec = null,
        decimal? ph = null,
        Guid? ownKindId = null,
        string? ownKindName = null,
        decimal? harvestAmount = null,
        HarvestUnit? harvestUnit = null)
    {
        var used = Tidy(products);
        var entries = plantIds
            .Distinct()
            .Select(id => new CareLog
            {
                PlantId = id,
                Kind = kind,
                OccurredOn = occurredOn,
                Moisture = moisture,
                // Each entry gets its own copy, so changing one later can't change the others
                Products = [.. used.Select(p => p.Copy())],
                FeedId = feed?.Id,
                FeedName = Clean(feed?.Name),
                WaterLitres = waterLitres,
                Ec = ec,
                Ph = ph,
                OwnKindId = ownKindId,
                OwnKindName = ownKindId is null ? null : Clean(ownKindName),
                HarvestAmount = harvestAmount,
                HarvestUnit = harvestAmount is null ? null : harvestUnit,
                Notes = Clean(notes)
            })
            .ToList();

        if (entries.Count == 0)
            return 0;

        // A plant set to get a feed with the watering gets it as well, by its own setting.
        // For a multi-plant batch, preload plants, feeds and logs once rather than querying per plant.
        var batchContext = IsWatering(kind) ? await BatchFeedContext.CreateAsync(entries, plants, feeds, logs) : null;
        // The product and own-kind lists are read once for the whole batch, not once per entry
        var productsOnce = new Lazy<Task<IReadOnlyList<Product>>>(AllProductsAsync);
        var ownKindsOnce = new Lazy<Task<IReadOnlyDictionary<Guid, OwnCareKind>>>(OwnKindLookupAsync);
        var extras = new List<CareLog>();
        Dictionary<Guid, CareLog>? extraByPlant = null;
        if (batchContext is not null)
        {
            foreach (var entry in entries)
            {
                if (await PlanFeedAsync(entry, null, productsOnce, batchContext) is { } extra && extra.Validate(Today).Count == 0)
                {
                    extras.Add(extra);
                    extraByPlant ??= [];
                    extraByPlant[extra.PlantId] = extra;
                }
            }
        }

        // Check everything before saving anything, the way potting up does
        if (entries.Concat(extras).SelectMany(e => e.Validate(Today)).FirstOrDefault() is { } error)
            throw new InvalidOperationException(error);

        foreach (var entry in entries)
        {
            await logs.SaveAsync(entry);
            await RecordAsync(entry, label, ownKindsOnce);
            if (extraByPlant is not null && extraByPlant.TryGetValue(entry.PlantId, out var extra))
            {
                await logs.SaveAsync(extra);
                await RecordAsync(extra, label, ownKindsOnce);
            }
        }

        return entries.Count;
    }

    /// <summary>
    /// The waterings from the watering screen, one entry per plant dated today. The feed is the
    /// one picked on the screen, and no feed means none, even for a plant set to get its feed with
    /// the watering, so this doesn't plan a feed of its own. With a feed, a watering gets a separate
    /// Fertilised entry and a topping up takes the products itself. Everything is checked before
    /// anything is saved. Returns how many plants were logged.
    /// </summary>
    public async Task<int> LogWateringsAsync(IReadOnlyList<PassWatering> items, Func<Enum, string> label) =>
        (await SaveWateringsAsync(items, label)).Count;

    /// <summary>
    /// One watering, the way <see cref="LogWateringsAsync"/> logs it. Returns the entries that were saved, so the
    /// watering screen can add them to what it has read.
    /// </summary>
    public async Task<IReadOnlyList<CareLog>> LogWateringAsync(PassWatering item, Func<Enum, string> label) =>
        [.. (await SaveWateringsAsync([item], label)).SelectMany(p => p.Extra is null ? [p.Entry] : new[] { p.Entry, p.Extra })];

    private async Task<List<(CareLog Entry, CareLog? Extra)>> SaveWateringsAsync(IReadOnlyList<PassWatering> items, Func<Enum, string> label)
    {
        var allProducts = items.Any(i => i.Feed is { Products.Count: > 0 }) ? await products.GetAllAsync() : [];
        var ownKindsOnce = new Lazy<Task<IReadOnlyDictionary<Guid, OwnCareKind>>>(OwnKindLookupAsync);

        var planned = new List<(CareLog Entry, CareLog? Extra)>();
        foreach (var item in items)
        {
            var entry = Start(item.PlantId, item.Kind);
            entry.Notes = Clean(item.Notes);
            CareLog? extra = null;

            if (item.Feed is { Products.Count: > 0 } feed)
            {
                var doses = feed.Doses(allProducts);
                if (item.Kind == CareKind.ToppedUp)
                {
                    entry.Products = doses;
                    entry.FeedId = feed.Id;
                    entry.FeedName = Clean(feed.Name);
                }
                else if (item.Kind == CareKind.Watered)
                {
                    extra = new CareLog
                    {
                        PlantId = item.PlantId,
                        Kind = CareKind.Fertilised,
                        OccurredOn = entry.OccurredOn,
                        Products = doses,
                        FeedId = feed.Id,
                        FeedName = Clean(feed.Name)
                    };
                }
            }

            planned.Add((entry, extra));
        }

        var errors = planned
            .SelectMany(p => p.Entry.Validate(Today).Concat(p.Extra?.Validate(Today) ?? []))
            .ToList();
        if (items.Any(i => !IsWatering(i.Kind)))
            errors.Insert(0, Strings.Care.OnlyWateringHere);
        if (errors.FirstOrDefault() is { } error)
            throw new InvalidOperationException(error);

        foreach (var (entry, extra) in planned)
        {
            await logs.SaveAsync(entry);
            await RecordAsync(entry, label, ownKindsOnce);
            if (extra is not null)
            {
                await logs.SaveAsync(extra);
                await RecordAsync(extra, label, ownKindsOnce);
            }
        }

        return planned;
    }

    public Task DeleteAsync(Guid id) => logs.DeleteAsync(id);

    /// <summary>
    /// Fixes an entry typed in wrong. Only the date, reading, reservoir level, water, EC, pH and note change; what was
    /// done, the plant, the products and the feed stay as stored. The plant's history is left alone.
    /// </summary>
    public async Task UpdateAsync(CareLog entry, DateOnly today)
    {
        if (await logs.GetAsync(entry.Id) is not { IsDeleted: false } stored)
            throw new InvalidOperationException(Strings.Care.EntryGone);

        // Work on a copy, so an entry that doesn't pass leaves the stored one as it was
        var changed = stored.Copy();
        changed.OccurredOn = entry.OccurredOn;
        changed.Moisture = entry.Moisture;
        changed.ReservoirLevel = entry.ReservoirLevel;
        changed.WaterLitres = entry.WaterLitres;
        changed.Ec = entry.Ec;
        changed.Ph = entry.Ph;
        changed.HarvestAmount = entry.HarvestAmount;
        changed.HarvestUnit = entry.HarvestAmount is null ? null : entry.HarvestUnit;
        changed.Notes = Clean(entry.Notes);

        if (changed.Validate(today).FirstOrDefault() is { } error)
            throw new InvalidOperationException(error);

        await logs.SaveAsync(changed);
    }

    /// <summary>
    /// Ticks off the "empty the outer pot" reminder on these waterings. Nothing goes on the plant's
    /// history. Entries that are gone or already ticked are left as they are.
    /// </summary>
    public async Task MarkOuterPotEmptiedAsync(IEnumerable<Guid> careLogIds)
    {
        var now = time.GetUtcNow();
        foreach (var id in careLogIds.Distinct())
        {
            if (await logs.GetAsync(id) is not { IsDeleted: false, OuterPotEmptiedAt: null } stored)
                continue;
            var changed = stored.Copy();
            changed.OuterPotEmptiedAt = now;
            await logs.SaveAsync(changed);
        }
    }

    /// <summary>
    /// Takes back a watering or topping up from the watering screen: deletes that entry and the
    /// Fertilised entry logged with it, the one for the same plant and day with a feed that was
    /// saved within 5 seconds of the watering, either side. A feeding logged by hand at another
    /// time the same day is kept. Returns the ids of the entries it deleted.
    /// </summary>
    public async Task<IReadOnlyList<Guid>> UndoWateringAsync(Guid wateringId)
    {
        if (await logs.GetAsync(wateringId) is not { IsDeleted: false } watering || !IsWatering(watering.Kind))
            return [];

        var withIt = watering.Kind == CareKind.Watered
            ? (await logs.GetAllAsync())
                .Where(l => l.PlantId == watering.PlantId
                    && l.Kind == CareKind.Fertilised
                    && l.FeedId is not null
                    && l.OccurredOn == watering.OccurredOn
                    && (l.CreatedAt - watering.CreatedAt).Duration() <= TimeSpan.FromSeconds(5))
                .ToList()
            : [];

        await logs.DeleteAsync(wateringId);
        foreach (var fed in withIt)
            await logs.DeleteAsync(fed.Id);
        return [wateringId, .. withIt.Select(l => l.Id)];
    }

    private static bool IsWatering(CareKind kind) => kind is CareKind.Watered or CareKind.ToppedUp;

    /// <summary>
    /// For a new watering or topping up of a plant that gets a feed with the water, when the feed
    /// is due. A ToppedUp entry without products of its own gets the feed's products itself and
    /// null is returned. For Watered the separate Fertilised entry to save is returned.
    /// </summary>
    // All products, named so a method with its own products parameter can still share one load
    private Task<IReadOnlyList<Product>> AllProductsAsync() => products.GetAllAsync();

    private async Task<IReadOnlyDictionary<Guid, OwnCareKind>> OwnKindLookupAsync() =>
        CareLabels.Lookup(await ownKinds.GetAllAsync());

    private async Task<CareLog?> PlanFeedAsync(
        CareLog entry,
        IReadOnlyList<CareLog>? all,
        Lazy<Task<IReadOnlyList<Product>>>? productsOnce = null,
        BatchFeedContext? batch = null)
    {
        if (!IsWatering(entry.Kind))
            return null;

        if (await FeedDueForAsync(entry, all, batch) is not { } due)
            return null;
        var feed = due.Feed;

        // The products are read once for the caller's whole batch when it passes a shared loader
        Task<IReadOnlyList<Product>> AllProducts() => productsOnce is not null ? productsOnce.Value : AllProductsAsync();

        if (entry.Kind == CareKind.ToppedUp)
        {
            if (entry.Products.Count == 0)
            {
                entry.Products = feed.Doses(await AllProducts());
                entry.FeedId = feed.Id;
                entry.FeedName = Clean(feed.Name);
            }
            return null;
        }

        return new CareLog
        {
            PlantId = entry.PlantId,
            Kind = CareKind.Fertilised,
            OccurredOn = entry.OccurredOn,
            Products = feed.Doses(await AllProducts()),
            FeedId = feed.Id,
            FeedName = Clean(feed.Name)
        };
    }

    /// <summary>
    /// The feed a watering of this plant today would normally bring with it, or null when there
    /// isn't one due. It saves nothing.
    /// </summary>
    public async Task<Feed?> FeedDueWithWateringAsync(Guid plantId)
    {
        var entry = Start(plantId, CareKind.Watered);
        return (await FeedDueForAsync(entry, null))?.Feed;
    }

    /// <summary>
    /// The plant and its watering feed when this entry is a new watering that would bring the feed
    /// with it: the plant has a feed, the feed is live and has products, and the feed is due.
    /// </summary>
    private async Task<(Plant Plant, Feed Feed)?> FeedDueForAsync(CareLog entry, IReadOnlyList<CareLog>? all, BatchFeedContext? batch = null)
    {
        if (batch is not null)
            return await batch.FeedDueForAsync(entry);

        if (await plants.GetAsync(entry.PlantId) is not { WateringFeedId: { } feedId } plant)
            return null;
        if (await feeds.GetAsync(feedId) is not { IsDeleted: false } feed || feed.Products.Count == 0)
            return null;

        all ??= await logs.GetAllAsync();

        // Saving an entry that was already logged isn't a new watering
        if (all.Any(l => l.Id == entry.Id))
            return null;
        if (!FeedWithWatering.IsDue(all.Where(l => l.PlantId == entry.PlantId), entry, plant.WateringFeedEvery))
            return null;

        return (plant, feed);
    }

    private sealed class BatchFeedContext
    {
        private readonly IReadOnlyList<CareLog> entries;
        private readonly IPlantRepository plantRepo;
        private readonly IFeedRepository feedRepo;
        private readonly ICareLogRepository logRepo;
        private readonly Dictionary<Guid, Plant>? plantsById;
        private readonly Dictionary<Guid, Feed?> feedCache = [];
        private Dictionary<Guid, Feed>? allFeedsById;
        private HashSet<Guid>? existingEntryIds;
        private Dictionary<Guid, List<CareLog>>? logsByPlant;
        private bool logsLoaded;

        private BatchFeedContext(
            IReadOnlyList<CareLog> entries,
            IPlantRepository plantRepo,
            IFeedRepository feedRepo,
            ICareLogRepository logRepo,
            Dictionary<Guid, Plant>? plantsById)
        {
            this.entries = entries;
            this.plantRepo = plantRepo;
            this.feedRepo = feedRepo;
            this.logRepo = logRepo;
            this.plantsById = plantsById;
        }

        public static async Task<BatchFeedContext> CreateAsync(
            IReadOnlyList<CareLog> entries,
            IPlantRepository plantRepo,
            IFeedRepository feedRepo,
            ICareLogRepository logRepo)
        {
            Dictionary<Guid, Plant>? plantsById = null;
            if (entries.Count > 1)
            {
                plantsById = [];
                foreach (var p in await plantRepo.GetAllAsync())
                    if (!p.IsDeleted)
                        plantsById[p.Id] = p;
            }
            return new BatchFeedContext(entries, plantRepo, feedRepo, logRepo, plantsById);
        }

        public async Task<(Plant Plant, Feed Feed)?> FeedDueForAsync(CareLog entry)
        {
            Plant? plant = plantsById is not null
                ? plantsById.GetValueOrDefault(entry.PlantId)
                : await plantRepo.GetAsync(entry.PlantId);
            if (plant is not { WateringFeedId: { } feedId })
                return null;

            Feed? feed;
            if (entries.Count > 1)
            {
                if (allFeedsById is null)
                {
                    allFeedsById = [];
                    foreach (var f in await feedRepo.GetAllAsync())
                        if (!f.IsDeleted)
                            allFeedsById[f.Id] = f;
                }
                feed = allFeedsById.GetValueOrDefault(feedId);
            }
            else
            {
                if (!feedCache.TryGetValue(feedId, out feed))
                    feedCache[feedId] = feed = await feedRepo.GetAsync(feedId);
            }

            if (feed is not { IsDeleted: false } || feed.Products.Count == 0)
                return null;

            await EnsureLogsIndexedAsync();

            if (existingEntryIds!.Contains(entry.Id))
                return null;

            IReadOnlyList<CareLog> plantLogs = logsByPlant!.TryGetValue(entry.PlantId, out var list) ? list : [];
            if (!FeedWithWatering.IsDue(plantLogs, entry, plant.WateringFeedEvery))
                return null;

            return (plant, feed);
        }

        private async Task EnsureLogsIndexedAsync()
        {
            if (logsLoaded)
                return;

            logsLoaded = true;
            var entryIds = new HashSet<Guid>(entries.Count);
            var plantIds = new HashSet<Guid>(entries.Count);
            for (var i = 0; i < entries.Count; i++)
            {
                entryIds.Add(entries[i].Id);
                plantIds.Add(entries[i].PlantId);
            }

            existingEntryIds = [];
            logsByPlant = [];
            foreach (var log in await logRepo.GetAllAsync())
            {
                if (entryIds.Contains(log.Id))
                    existingEntryIds.Add(log.Id);
                if (log.IsDeleted || !plantIds.Contains(log.PlantId))
                    continue;
                if (!logsByPlant.TryGetValue(log.PlantId, out var bucket))
                    logsByPlant[log.PlantId] = bucket = [];
                bucket.Add(log);
            }
        }
    }

    /// <summary>
    /// "Repotted", "Watered: rainwater", "Fertilised: Hydro fertiliser, 2 ml/L · half strength"
    /// or "Fertilised with Aroid feed (2 L): Silica, 0.5 ml/L + Hydro fertiliser, 2 ml/L".
    /// </summary>
    public static string Describe(CareLog entry, Func<Enum, string> label,
        IReadOnlyDictionary<Guid, OwnCareKind>? ownKinds = null) =>
        HistoryText.Render(
            HistoryText.CareLine(entry, CareLabels.OwnName(entry, ownKinds) ?? HarvestName(entry, label), entry.Products.Count == 0 ? null : string.Join(" + ", entry.Products)),
            label, CultureInfo.CurrentUICulture);

    // "Harvested 40 g" as the name of the kind, so the line reads as it does for the other kinds
    private static string? HarvestName(CareLog entry, Func<Enum, string> label) =>
        Harvests.AmountOf(entry) is { } amount
            ? Format.F(Strings.Weighing.HarvestedAmount, label(CareKind.Harvested), amount)
            : null;

    /// <summary>The unit the plant's last harvest was counted in, for the care form to start on. Grams when it has none.</summary>
    public async Task<HarvestUnit> LastHarvestUnitAsync(Guid plantId) =>
        Harvests.LastUnit(await logs.GetAllAsync(), plantId);

    private async Task RecordAsync(CareLog entry, Func<Enum, string> label, Lazy<Task<IReadOnlyDictionary<Guid, OwnCareKind>>>? ownKindsOnce = null)
    {
        IReadOnlyDictionary<Guid, OwnCareKind>? own = null;
        var onHistory = false;
        if (entry.OwnKindId is { } ownId)
        {
            own = ownKindsOnce is not null ? await ownKindsOnce.Value : CareLabels.Lookup(await ownKinds.GetAllAsync());
            onHistory = own.TryGetValue(ownId, out var kind) && kind.OnHistory;
        }

        if (!WritesHistory || (!CareKinds.IsNotable(entry.Kind) && !onHistory))
            return;

        // Saved in English, so the words in the product doses and the name of a built-in kind are the English ones
        var line = SavedText.InEnglish(() => HistoryText.CareLine(
            entry, CareLabels.OwnName(entry, own), entry.Products.Count == 0 ? null : string.Join(" + ", entry.Products)));
        var recorded = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = entry.PlantId,
            Kind = TimelineKind.Change,
            OccurredAt = time.MomentOn(entry.OccurredOn)
        };
        HistoryText.Set(recorded, [line], label);
        await timeline.AddAsync(recorded);
    }

    // Rows without a name are dropped rather than refused, the way a blank soil mix row is
    private static List<ProductDose> Tidy(IReadOnlyList<ProductDose>? products) =>
        [.. (products ?? []).Where(p => !string.IsNullOrWhiteSpace(p.Name)).Select(p =>
        {
            var copy = p.Copy();
            copy.Name = p.Name.Trim();
            return copy;
        })];
}
