using Strings = Stikling.Core.Resources;
using Stikling.Core.Care;
using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Rooms;
using Stikling.Core.Timeline;

namespace Stikling.Core.Plants;

/// <summary>
/// Plant operations that also write to the timeline, so every place in the app records
/// history the same way.
/// </summary>
public sealed class PlantService(IPlantRepository plants, ITimelineRepository timeline, TimeProvider time)
{
    /// <summary>
    /// Saves a new plant and records "Added to collection". Photos taken while adding it start
    /// its history on the days they were taken, and the newest one becomes the cover. A create that
    /// failed partway can be run again with the same photos: the plant is saved over itself, and a
    /// history entry that is already there isn't added twice.
    /// </summary>
    public async Task CreateAsync(Plant plant, IReadOnlyList<Photo>? photos = null)
    {
        if (photos is { Count: > 0 })
            plant.CoverPhotoId ??= PhotoEntries.Cover(photos).Id;

        plant.Tags = PlantTags.Normalize(plant.Tags);
        plant.NeedsAHand = NeedsAHand.Normalize(plant.NeedsAHand);
        Normalize(plant);
        // Only a create run again has history to look through, so a first one doesn't read the whole store
        var again = await plants.GetAsync(plant.Id) is not null;
        await plants.SaveAsync(plant);

        List<TimelineEntry> history = again ? [.. (await timeline.GetForAsync(plant.Id)).Where(e => !e.IsDeleted)] : [];
        if (!history.Any(e => e.Kind == TimelineKind.Created))
        {
            var first = new TimelineEntry
            {
                SubjectType = SubjectType.Plant,
                SubjectId = plant.Id,
                Kind = TimelineKind.Created,
                OccurredAt = AddedAt(plant, photos ?? [])
            };
            HistoryText.Set(first, FirstEntryLines(plant));
            await timeline.AddAsync(first);
        }

        var shown = history.SelectMany(e => e.PhotoIds).ToHashSet();
        foreach (var entry in PhotoEntries.For(SubjectType.Plant, plant.Id, photos ?? [], time))
        {
            if (!entry.PhotoIds.All(shown.Contains))
                await timeline.AddAsync(entry);
        }
    }

    /// <summary>
    /// Sets the given needs on each of the other plants to what this plant has, and saves them.
    /// Writes nothing to the timeline.
    /// </summary>
    public async Task ApplyLikesAsync(Plant from, IReadOnlyList<LikesField> fields, IEnumerable<Plant> others)
    {
        foreach (var loaded in others)
        {
            // Read again, so a change that arrived since the page loaded isn't saved over
            await plants.ChangeAsync(loaded, other =>
            {
                CareLikes.Copy(from, other, fields);
                CareLikes.Normalize(other);
                return true;
            });
        }
    }

    /// <summary>
    /// Renames a tag on every plant that has it, and merges it into another tag when the new
    /// name is one already in use. Plants that are gone keep their labels, so they change too.
    /// Returns how many plants changed. An empty new name does nothing.
    /// </summary>
    public async Task<int> RenameTagAsync(string from, string to)
    {
        if (PlantTags.Clean(to) is not { } name || PlantTags.Clean(from) is null)
            return 0;

        var changed = 0;
        foreach (var plant in await plants.GetAllAsync())
        {
            if (plant.IsDeleted || !PlantTags.Has(plant, from))
                continue;

            if (await plants.ChangeAsync(plant, newest =>
            {
                var renamed = PlantTags.Normalize(newest.Tags.Select(t => PlantTags.Same(t, from) ? name : t));
                if (renamed.SequenceEqual(newest.Tags))
                    return false;
                newest.Tags = renamed;
                return true;
            }))
                changed++;
        }

        return changed;
    }

    /// <summary>
    /// The fields as they are stored whatever was typed in them, so a form can tell a value that only looks different
    /// from one that was changed. The number is left alone, since one that wasn't changed is stored as it was.
    /// </summary>
    internal static void Tidy(Plant plant)
    {
        plant.Tags = PlantTags.Normalize(plant.Tags);
        plant.NeedsAHand = NeedsAHand.Normalize(plant.NeedsAHand);
        Normalize(plant, numberChanged: false);
    }

    // What every stored plant follows. Safe to run again. A collection number is only tidied when it
    // was typed now, so an older one like "#117A" stays as it was until someone edits it
    private static void Normalize(Plant plant, bool numberChanged = true)
    {
        if (numberChanged)
            plant.CollectionNumber = CollectionNumbers.Normalize(plant.CollectionNumber);
        CareLikes.Normalize(plant);
        // A guess needs a parent to be a guess about
        if (plant.ParentPlantId is null)
            plant.ParentIsGuess = false;
        // Whose it is only matters while it lives with someone else
        plant.LivesWith = plant.LivesElsewhere ? plant.LivesWithName : null;
        // One is never stored
        if (plant.Count == 1)
            plant.Count = null;
    }

    /// <summary>
    /// Makes a change to the newest version of a plant and records it, and <paramref name="shown"/> gets what was
    /// stored. For a button or a list, where nothing typed could be lost. See <see cref="RecordChanges"/>.
    /// False when the plant is gone or there was nothing to change.
    /// </summary>
    public Task<bool> ChangeAsync(
        Plant shown,
        Func<Plant, bool> change,
        Func<Enum, string> label,
        Func<Guid, string?>? potName = null,
        Func<Guid, string?>? mixName = null,
        Func<Guid, string?>? placeName = null,
        Func<Guid?, Guid?, IReadOnlyList<HistoryLine>>? lampLines = null) =>
        RecordChanges.ChangeAsync(shown, plants.GetWithDeletedAsync,
            (before, after) => UpdateAsync(before, after, label, potName, mixName, placeName, lampLines: lampLines), change);

    /// <summary>
    /// Saves what was typed about a plant in a sheet on its page, or stops to ask when the same was changed somewhere
    /// else meanwhile. The change goes on the history.
    /// </summary>
    public Task<EditOutcome> SaveAsync(SheetEdit<Plant> sheet, Action<Plant> typed, Func<Enum, string> label) =>
        sheet.SaveAsync(typed, plants.GetWithDeletedAsync, (before, after) => UpdateAsync(before, after, label), p => p.Validate(time.Today()));

    /// <summary>
    /// Saves an edited plant and records what changed (status, room, medium, pot). A failure in the
    /// history after the save comes as a <see cref="PartlySavedException"/>, since running it again
    /// would record the change twice. Returns the id of the history entry it wrote, null when it wrote none.
    /// </summary>
    /// <param name="potName">Turns a pot id into its name, so the history can say which pot.</param>
    /// <param name="placeName">The same for the room or spot, so the history can say where it went.</param>
    /// <param name="pot">Finds a pot by id, to see whether a pot waters itself.</param>
    /// <param name="feedName">Turns a feed id into its name, for the feed given with the watering.</param>
    /// <param name="lampLines">For a move to another place: the lines about grow lights to add to its entry, from <see cref="Lights.GrowLightService.MoveLinesAsync"/>.</param>
    public async Task<Guid?> UpdateAsync(
        Plant before,
        Plant after,
        Func<Enum, string> label,
        Func<Guid, string?>? potName = null,
        Func<Guid, string?>? mixName = null,
        Func<Guid, string?>? placeName = null,
        Func<Guid, Pot?>? pot = null,
        Func<Guid, string?>? feedName = null,
        Func<Guid?, Guid?, IReadOnlyList<HistoryLine>>? lampLines = null)
    {
        after.Tags = PlantTags.Normalize(after.Tags);
        after.NeedsAHand = NeedsAHand.Normalize(after.NeedsAHand);
        Normalize(after, numberChanged: after.CollectionNumber != before.CollectionNumber);
        // The day it died, left or came back is what the year in review reads
        if (before.Status != after.Status)
            after.StatusSince = time.Today();
        // What it learned about watering is from the way it was watered, so a new way starts over.
        // Without the pots only the medium and the water in the outer pot are seen.
        if (WateringForms.Of(before, pot) != WateringForms.Of(after, pot))
            after.WateringSince = time.Today();
        // Only a plant that left can take pots, and only the ones it has
        after.PotsTaken = after.HasLeft ? after.Fit(after.PotsTaken) : PotsTaken.None;
        // Only a plant still in the collection can be resting, kept apart or need something done
        // (A plant that is only out because it lives elsewhere keeps them, for when it is ticked back.)
        var onlyElsewhere = after.LivesElsewhere && !after.IsGone && after.PottedWithPlantId is null;
        if (!after.InCollection && !onlyElsewhere)
        {
            after.DormantSince = null;
            after.QuarantinedSince = null;
            after.QuarantineDays = null;
            after.Attention = null;
            after.AttentionLater = null;
        }
        // The reason it left only belongs to a plant that died, however it died
        after.LeftBecause = after.Status == PlantStatus.Died ? after.LeftBecause : null;
        // The cause only belongs to a plant that died or was thrown out for pests, not one culled or lost track of,
        // where the form doesn't show it
        after.CauseOfDeath = after.Status == PlantStatus.Died
            && after.LeftBecause is not (LeftBecause.Culled or LeftBecause.LostTrack)
            && !string.IsNullOrWhiteSpace(after.CauseOfDeath)
            ? after.CauseOfDeath.Trim()
            : null;
        // Would you get it again only belongs to a plant that left, and the why is trimmed like the cause
        // The why goes with the answer, so clearing the answer clears it too
        if (after.IsGone && after.GetAgain is not null)
            after.GetAgainWhy = string.IsNullOrWhiteSpace(after.GetAgainWhy) ? null : after.GetAgainWhy.Trim();
        else
        {
            after.GetAgain = null;
            after.GetAgainWhy = null;
        }
        // Who got it and what it went for only belong to a plant that was given away or sold
        var gone = after.Status is PlantStatus.GivenAway or PlantStatus.Sold;
        after.LeftTo = gone && !string.IsNullOrWhiteSpace(after.LeftTo) ? after.LeftTo.Trim() : null;
        after.LeftFor = gone && !string.IsNullOrWhiteSpace(after.LeftFor) ? after.LeftFor.Trim() : null;
        if (after.SoldPrice < 0)
            throw new InvalidOperationException(Strings.Plants.ErrSoldPriceNegative);
        after.SoldPrice = after.Status == PlantStatus.Sold ? after.SoldPrice : null;
        await plants.SaveAsync(after);

        Guid? entryId = null;
        await PartlySavedException.AfterSaveAsync(async () =>
        {
            var changes = PlantChanges.Lines(before, after, potName, mixName, placeName, feedName);
            if (changes.Count > 0 && before.PlaceId != after.PlaceId && lampLines is not null)
                changes = [.. changes, .. lampLines(before.PlaceId, after.PlaceId)];
            if (changes.Count > 0)
                entryId = await AddChangeAsync(after.Id, changes, label);
            if (PlantNames.WasIdentified(before.NameQualifier, after.NameQualifier))
                entryId = await AddChangeAsync(after.Id, [HistoryText.Line("IdentifiedAs", HistoryArg.Of(after.BotanicalName ?? after.DisplayName))], @event: TimelineEvent.Identified) ?? entryId;
        });
        return entryId;
    }

    /// <summary>Sets the same status on several plants, recording it on each.</summary>
    /// <param name="potsTaken">For plants given away or sold: which of their pots went with them.
    /// Each plant takes as much of that as its own pots allow.</param>
    public async Task SetStatusAsync(
        IEnumerable<Plant> selected,
        PlantStatus status,
        Func<Enum, string> label,
        PotsTaken potsTaken = PotsTaken.None)
    {
        var toChange = selected.Where(p => p.Status != status || notCarried.ContainsKey(p.Id)).ToList();
        if (toChange.Count == 0)
            return;

        // Read the store once for the whole batch and index plants potted with another by host id
        var pottedWith = (await plants.GetAllAsync())
            .Where(p => p.PottedWithPlantId is not null)
            .ToLookup(p => p.PottedWithPlantId!.Value);

        var done = new HashSet<Guid>();
        foreach (var plant in toChange)
        {
            if (!done.Add(plant.Id))
                continue;
            var was = plant.Status;
            await BothAsync(() => ChangeAsync(plant, newest =>
            {
                was = newest.Status;
                if (was == status)
                    return false;
                newest.Status = status;
                newest.PotsTaken = potsTaken;
                return true;
            }, label), async () =>
            {
                if (!plant.IsDeleted && plant.Status == status)
                    await CarryStatusToPottedWithAsync(plant, was, label, done, pottedWith[plant.Id]);
            });
        }
    }

    /// <summary>
    /// Saves the status typed in the sheet on a plant's page, with the reason and who got it, and the plants potted
    /// with it follow.
    /// </summary>
    /// <returns>Not saved and no errors means that <paramref name="sheet"/> asks something first.</returns>
    public Task<EditOutcome> SetStatusAsync(SheetEdit<Plant> sheet, Action<Plant> typed, Func<Enum, string> label,
        Func<Guid, Task<Plant?>>? read = null) =>
        sheet.SaveAsync(typed, read ?? plants.GetWithDeletedAsync, async (before, after) =>
            await BothAsync(() => UpdateAsync(before, after, label), () => CarryStatusToPottedWithAsync(after, before.Status, label)),
            p => p.Validate(time.Today()));

    // The status each plant had before a change that not all the plants potted with it have followed yet, since a save
    // failed. Trying again then finishes the rest, though the plant itself has its new status already
    private readonly Dictionary<Guid, PlantStatus> notCarried = [];

    // A line that couldn't be written on the history doesn't keep the plants potted with it from following
    private static async Task BothAsync(Func<Task> save, Func<Task> carry)
    {
        PartlySavedException? later = null;
        try
        {
            await save();
        }
        catch (PartlySavedException ex)
        {
            later = ex;
        }
        await PartlySavedException.AfterSaveAsync(carry);
        if (later is not null)
            throw later;
    }

    /// <summary>
    /// The plants potted with this one get its status, so they leave and come back with it. They don't
    /// take pots with them. Used after the status of a plant was changed from <paramref name="statusBefore"/>.
    /// Only plants that had that status follow, so one that died on its own stays died when this one
    /// comes back. After a failure, trying again finishes the ones that are left.
    /// </summary>
    public async Task CarryStatusToPottedWithAsync(Plant plant, PlantStatus statusBefore, Func<Enum, string> label, ISet<Guid>? done = null) =>
        await CarryStatusToPottedWithAsync(plant, statusBefore, label, done, await plants.GetAllAsync());

    private async Task CarryStatusToPottedWithAsync(
        Plant plant, PlantStatus statusBefore, Func<Enum, string> label, ISet<Guid>? done, IEnumerable<Plant> candidates)
    {
        if (statusBefore == plant.Status && !notCarried.TryGetValue(plant.Id, out statusBefore))
            return;
        notCarried[plant.Id] = statusBefore;
        PartlySavedException? later = null;
        foreach (var other in candidates)
        {
            if (other.PottedWithPlantId != plant.Id || other.Id == plant.Id || other.Status != statusBefore || other.Status == plant.Status)
                continue;
            if (done is not null && !done.Add(other.Id))
                continue;
            try
            {
                await ChangeAsync(other, newest =>
                {
                    if (newest.PottedWithPlantId != plant.Id || newest.Status != statusBefore)
                        return false;
                    newest.Status = plant.Status;
                    newest.PotsTaken = PotsTaken.None;
                    newest.LeftTo = plant.LeftTo;
                    newest.LeftFor = plant.LeftFor;
                    newest.CauseOfDeath = plant.CauseOfDeath;
                    newest.LeftBecause = plant.LeftBecause;
                    newest.GetAgain = plant.GetAgain;
                    newest.GetAgainWhy = plant.GetAgainWhy;
                    return true;
                }, label);
            }
            catch (PartlySavedException ex)
            {
                // It has the status, and the others still get it
                later = ex;
            }
        }
        notCarried.Remove(plant.Id);
        if (later is not null)
            throw later;
    }

    /// <summary>
    /// Deletes a plant. Plants potted with it are taken out first and get a place in the list of
    /// their own again, and a plant that is potted with another is taken out of that pot, so the
    /// other plant's count goes down.
    /// </summary>
    public async Task DeleteAsync(Plant plant, Func<Enum, string> label)
    {
        var today = time.Today();
        foreach (var other in (await plants.GetAllAsync()).Where(p => p.PottedWithPlantId == plant.Id && p.Id != plant.Id).ToList())
            await TakeOutAsync(other, today, null, label);
        if (await plants.GetAsync(plant.Id) is { PottedWithPlantId: not null } mine)
            await TakeOutAsync(mine, today, null, label);
        await plants.DeleteAsync(plant.Id);
    }

    /// <summary>
    /// Moves several plants to a room or spot, recording it on each like a room change on the
    /// edit form does. Plants that are already there or are deleted are left alone. Returns how
    /// many moved.
    /// </summary>
    /// <param name="placeName">Turns a place id into its name, so the history can say where from and to.</param>
    public async Task<int> MoveAsync(
        IEnumerable<Plant> selected,
        Guid? placeId,
        Func<Enum, string> label,
        Func<Guid, string?>? placeName = null,
        Func<Guid?, Guid?, IReadOnlyList<HistoryLine>>? lampLines = null)
    {
        var moved = 0;
        foreach (var plant in selected.Where(p => !p.IsDeleted && p.PlaceId != placeId))
        {
            if (await ChangeAsync(plant, newest =>
            {
                if (newest.PlaceId == placeId)
                    return false;
                newest.PlaceId = placeId;
                return true;
            }, label, placeName: placeName, lampLines: lampLines))
                moved++;
        }

        return moved;
    }

    /// <summary>Whether a new plant starts in quarantine: the setting is on and it came from outside the home.</summary>
    public static bool StartsInQuarantine(PlantOrigin origin, bool settingOn) =>
        settingOn && origin is PlantOrigin.Purchased or PlantOrigin.Swap or PlantOrigin.Gift;

    /// <summary>True when a plant moved from an outdoor place to an indoor one.</summary>
    public static bool CameInside(Guid? from, Guid? to, Places places) =>
        places.IsOutdoors(from) && to is not null && !places.IsOutdoors(to);

    /// <summary>Puts a plant in quarantine from the given day, or takes it out with null.</summary>
    public Task SetQuarantineAsync(Plant plant, DateOnly? since, Func<Enum, string> label, int? days = null) =>
        ChangeAsync(plant, newest =>
        {
            if (newest.QuarantinedSince == since)
                return false;
            newest.QuarantinedSince = since;
            newest.QuarantineDays = since is null ? null : newest.QuarantineDays ?? days ?? Plant.DefaultQuarantineDays;
            return true;
        }, label);

    /// <summary>True when changing the medium from one to the other is a move to semi-hydro.</summary>
    public static bool OffersTransition(GrowingMedium before, GrowingMedium after) =>
        before is GrowingMedium.Soil or GrowingMedium.Water && after is GrowingMedium.Leca or GrowingMedium.Pon;

    /// <summary>
    /// Starts tracking a move to LECA or PON. The steps start empty, so a second move starts clean.
    /// A check of the default length is stored as null.
    /// </summary>
    /// <param name="wasTracked">Whether a move was tracked when the sheet opened. The plant can have been read again since.</param>
    /// <returns>False when a move was started somewhere else meanwhile, or the plant is gone.</returns>
    public Task<bool> StartTransitionAsync(
        Plant plant, DateOnly since, GrowingMedium to, int? checkWeeks, Func<Enum, string> label, bool? wasTracked = null)
    {
        var wasInTransition = wasTracked ?? plant.InTransition;
        return ChangeAsync(plant, newest =>
        {
            // Started somewhere else already, and its steps can have days
            if (newest.InTransition && !wasInTransition)
                return false;
            newest.TransitionSince = since;
            newest.TransitionTo = to;
            newest.TransitionCheckWeeks = checkWeeks == Plant.DefaultTransitionCheckWeeks ? null : checkWeeks;
            newest.RootsWashedOn = null;
            newest.FirstWaterRootOn = null;
            newest.FirstNewLeafOn = null;
            return true;
        }, label);
    }

    /// <summary>Sets the day of one step of the move, or clears it with null.</summary>
    /// <param name="picked">The day the sheet opened with, so one set somewhere else meanwhile isn't replaced.</param>
    public Task SetTransitionStepAsync(Plant plant, TransitionStep step, DateOnly? on, Func<Enum, string> label, PickedDay? picked = null)
    {
        var wasTracked = plant.TransitionSince is not null;
        return ChangeAsync(plant, newest =>
        {
            // The move was stopped somewhere else, which cleared its days
            if (wasTracked && newest.TransitionSince is null)
                return false;
            var before = (newest.RootsWashedOn, newest.FirstWaterRootOn, newest.FirstNewLeafOn);
            var stored = step switch
            {
                TransitionStep.RootsWashed => newest.RootsWashedOn,
                TransitionStep.FirstWaterRoot => newest.FirstWaterRootOn,
                _ => newest.FirstNewLeafOn
            };
            if (picked?.MayReplace(stored, on) == false)
                return false;
            switch (step)
            {
                case TransitionStep.RootsWashed: newest.RootsWashedOn = on; break;
                case TransitionStep.FirstWaterRoot: newest.FirstWaterRootOn = on; break;
                case TransitionStep.FirstNewLeaf: newest.FirstNewLeafOn = on; break;
            }
            return before != (newest.RootsWashedOn, newest.FirstWaterRootOn, newest.FirstNewLeafOn);
        }, label);
    }

    /// <summary>Stops tracking a move that isn't settled, and clears its dates.</summary>
    public Task StopTransitionAsync(Plant plant, Func<Enum, string> label) =>
        ChangeAsync(plant, newest =>
        {
            if (!newest.InTransition)
                return false;
            newest.TransitionSince = null;
            newest.TransitionTo = null;
            newest.TransitionCheckWeeks = null;
            newest.RootsWashedOn = null;
            newest.FirstWaterRootOn = null;
            newest.FirstNewLeafOn = null;
            return true;
        }, label);

    /// <summary>Marks a plant dormant from the given day, or woken up again with null.</summary>
    /// <param name="picked">The day the sheet opened with, so one set somewhere else meanwhile isn't replaced.</param>
    public Task SetDormantAsync(Plant plant, DateOnly? since, Func<Enum, string> label, PickedDay? picked = null) =>
        ChangeAsync(plant, newest =>
        {
            if (newest.DormantSince == since || picked?.MayReplace(newest.DormantSince, since) == false)
                return false;
            newest.DormantSince = since;
            return true;
        }, label);

    /// <summary>
    /// Keeps, passes on or leaves undecided, with a short reason and a rating from 1 to 5. Null for
    /// the verdict clears all three. The change goes on the history, so earlier verdicts stay readable.
    /// </summary>
    /// <returns>Not saved and no errors means that <paramref name="sheet"/> asks something first.</returns>
    public async Task<EditOutcome> SetVerdictAsync(
        SheetEdit<Plant> sheet, KeepVerdict? verdict, string? reason, int? rating, Func<Enum, string> label)
    {
        var (v, why, stars) = Verdicts.Normalize(verdict, reason, rating);
        if (sheet.Opened is var opened && opened.Verdict == v && opened.VerdictReason == why && opened.VerdictRating == stars && !sheet.Edit.IsAsking)
            return EditOutcome.Done;

        return await SaveAsync(sheet, plant =>
        {
            plant.Verdict = v;
            plant.VerdictReason = why;
            plant.VerdictRating = stars;
        }, label);
    }

    /// <summary>The same for a verdict given where nothing about the plant is open.</summary>
    public Task SetVerdictAsync(Plant plant, KeepVerdict? verdict, string? reason, int? rating, Func<Enum, string> label)
    {
        var (v, why, stars) = Verdicts.Normalize(verdict, reason, rating);
        return ChangeAsync(plant, newest =>
        {
            if (newest.Verdict == v && newest.VerdictReason == why && newest.VerdictRating == stars)
                return false;
            newest.Verdict = v;
            newest.VerdictReason = why;
            newest.VerdictRating = stars;
            return true;
        }, label);
    }

    /// <summary>
    /// Flags a plant as needing something, e.g. "Repot soon", or clears the flag with null. It's
    /// only a reminder for Today, so nothing goes on the history. With <paramref name="from"/> (a
    /// month or a day) it stays off Today until then.
    /// </summary>
    public Task SetAttentionAsync(Plant plant, string? reason, LooseDate? from = null) =>
        plants.ChangeAsync(plant, newest =>
        {
            // Done is for the flag that was shown, not for another one put there since
            if (reason is null && newest.Attention?.Reason != plant.Attention?.Reason)
                return false;
            Flag(newest, reason, from);
            return true;
        });

    /// <summary>The same for a reason typed on the plant's page. It asks first when another device changed the flag.</summary>
    public Task<EditOutcome> SetAttentionAsync(SheetEdit<Plant> sheet, string? reason, LooseDate? from) =>
        sheet.SaveAsync(plant => Flag(plant, reason, from), plants.GetWithDeletedAsync, (_, plant) => plants.SaveAsync(plant), p => p.Validate(time.Today()));

    private void Flag(Plant plant, string? reason, LooseDate? from)
    {
        plant.Attention = Attention.Change(plant.Attention, reason, time.Today());
        plant.AttentionLater = AttentionLater.For(plant.Attention, from);
    }

    /// <summary>
    /// "I lost track of watering": from today on, watering counts from today for the plants, so the gap isn't
    /// learned as how long they go without water. The earlier entries stay in the history, and nothing goes on it.
    /// </summary>
    /// <returns>How many plants were changed. Plants that already count from today are left as they are.</returns>
    public async Task<int> LostTrackAsync(IEnumerable<Plant> selected)
    {
        var today = time.Today();
        var changed = 0;
        foreach (var plant in selected.Where(p => !p.IsDeleted && p.WateringSince != today))
        {
            if (await plants.ChangeAsync(plant, newest =>
            {
                if (newest.WateringSince == today)
                    return false;
                newest.WateringSince = today;
                return true;
            }))
                changed++;
        }

        return changed;
    }

    /// <summary>
    /// "I lost track of watering" with a day it started: the days from <paramref name="from"/> to today are a
    /// stretch not logged on each plant, so the gaps across it are left out of what the reminder learns while
    /// everything before still counts. With no day, each plant's stretch starts on the last watering logged for
    /// it. A plant with no watering to start from, or with the same stretch already, is left as it is. Nothing
    /// goes on the history.
    /// </summary>
    /// <param name="logs">Care entries for any plants. Only needed without a day.</param>
    /// <returns>How many plants were changed.</returns>
    public async Task<int> NotLoggedAsync(IEnumerable<Plant> selected, IEnumerable<CareLog> logs, DateOnly? from)
    {
        var today = time.Today();
        if (from > today)
            throw new ArgumentOutOfRangeException(nameof(from), "A stretch not logged can't start after today.");

        var byPlant = from is null ? logs.Where(l => !l.IsDeleted).ToLookup(l => l.PlantId) : null;
        var changed = 0;
        foreach (var plant in selected.Where(p => !p.IsDeleted))
        {
            var start = from ?? WateringGuess.Waterings(plant, byPlant![plant.Id]).Cast<DateOnly?>().LastOrDefault();
            if (start is not { } day || day >= today)
                continue;

            var stretch = new NotLoggedStretch(day, today);
            if (await plants.ChangeAsync(plant, newest =>
            {
                if (newest.NotLogged.Contains(stretch))
                    return false;
                newest.NotLogged = [.. newest.NotLogged.Append(stretch).OrderBy(s => s.From).ThenBy(s => s.To)];
                return true;
            }))
                changed++;
        }

        return changed;
    }

    /// <summary>
    /// Changes the days of a stretch not logged on a plant. <paramref name="from"/> has to come before
    /// <paramref name="to"/>, and <paramref name="to"/> can't be after today.
    /// </summary>
    public async Task ChangeNotLoggedAsync(Plant plant, NotLoggedStretch stretch, DateOnly from, DateOnly to)
    {
        if (from >= to || to > time.Today())
            throw new ArgumentOutOfRangeException(nameof(to), "A stretch not logged runs forward and ends by today.");
        await plants.ChangeAsync(plant, newest =>
        {
            if (newest.NotLogged.Find(s => s == stretch) is not { } stored)
                return false;
            var changed = stored with { From = from, To = to };
            newest.NotLogged = [.. newest.NotLogged.Where(s => s != stretch && s != changed).Append(changed).OrderBy(s => s.From).ThenBy(s => s.To)];
            return true;
        });
    }

    /// <summary>Removes a stretch not logged from a plant, so the gaps across it count again.</summary>
    public Task RemoveNotLoggedAsync(Plant plant, NotLoggedStretch stretch) =>
        plants.ChangeAsync(plant, newest =>
        {
            if (!newest.NotLogged.Contains(stretch))
                return false;
            newest.NotLogged = [.. newest.NotLogged.Where(s => s != stretch)];
            return true;
        });

    /// <summary>Pins a plant to the top of the list, or unpins it. Nothing goes on the history.</summary>
    public Task SetFavouriteAsync(Plant plant, bool favourite) =>
        plants.ChangeAsync(plant, newest =>
        {
            if (newest.Favourite == favourite)
                return false;
            newest.Favourite = favourite;
            return true;
        });

    /// <summary>
    /// Writes a locality or code into the plant's own name note, but only when it has none. Never overwrites.
    /// The plant is read again first, since a sync may have changed it after the page loaded it.
    /// </summary>
    public async Task SetNameNoteAsync(Guid id, string note)
    {
        var cleaned = PlantNames.Note(note);
        if (cleaned is null || await plants.GetAsync(id) is not { IsDeleted: false } plant || PlantNames.Note(plant.NameNote) is not null)
            return;
        await plants.ChangeAsync(plant, newest =>
        {
            if (PlantNames.Note(newest.NameNote) is not null)
                return false;
            newest.NameNote = cleaned;
            return true;
        });
    }

    /// <summary>Keeps a plant off the public collection page, or lets it show again. Nothing goes on the history.</summary>
    public Task SetHiddenFromPublicPageAsync(Plant plant, bool hidden) =>
        plants.ChangeAsync(plant, newest =>
        {
            if (newest.HiddenFromPublicPage == hidden)
                return false;
            newest.HiddenFromPublicPage = hidden;
            return true;
        });

    /// <summary>
    /// Adds the same tags to several plants, e.g. "For swap" before a plant swap, and records
    /// it on each plant's history. Returns how many plants got something new.
    /// </summary>
    public async Task<int> AddTagsAsync(IEnumerable<Plant> selected, IEnumerable<string> tags)
    {
        var adding = PlantTags.Normalize(tags);
        var changed = 0;

        foreach (var plant in selected)
        {
            List<HistoryLine> added = [];
            if (!await plants.ChangeAsync(plant, newest =>
            {
                var updated = PlantTags.Normalize([.. newest.Tags, .. adding]);
                if (updated.Count == PlantTags.Normalize(newest.Tags).Count)
                    return false;
                added = [];
                PlantChanges.AddTags(added, newest.Tags, updated);
                newest.Tags = updated;
                return true;
            }))
                continue;
            await AddChangeAsync(plant.Id, added);
            changed++;
        }

        return changed;
    }

    /// <summary>
    /// Marks several plants as offered for swap, or clears the mark with null. Returns how many
    /// changed. Plants that aren't in the collection on their own (gone, potted in with another, or
    /// living elsewhere) are left alone.
    /// </summary>
    public async Task<int> SetSpareAsync(IEnumerable<Plant> selected, SpareMark? mark)
    {
        var changed = 0;
        foreach (var plant in selected)
        {
            if (await plants.ChangeAsync(plant, newest =>
            {
                if (!newest.InCollection || newest.Spare == mark)
                    return false;
                newest.Spare = mark;
                return true;
            }))
                changed++;
        }

        return changed;
    }

    /// <summary>
    /// Sets how several plants were raised, or clears it with null. Plants grown from seed or
    /// propagated here are left as they are, since how they were raised follows from that, and so are
    /// plants that aren't in the collection on their own. Returns how many changed.
    /// </summary>
    public async Task<int> SetRaisedAsync(IEnumerable<Plant> selected, RaisedAs? raised)
    {
        var changed = 0;
        foreach (var plant in selected)
        {
            if (await plants.ChangeAsync(plant, newest =>
            {
                if (!newest.InCollection || !newest.AsksHowRaised || newest.RaisedAs == raised)
                    return false;
                newest.RaisedAs = raised;
                return true;
            }))
                changed++;
        }

        return changed;
    }

    /// <summary>Plants tagged "For swap" (in any case) that have no spare mark yet, still here.</summary>
    public static IReadOnlyList<Plant> TaggedForSwap(IEnumerable<Plant> all) =>
        [.. all.Where(p => !p.IsDeleted && p.InCollection && p.Spare is null && PlantTags.Has(p, PlantTags.ForSwap))];

    /// <summary>Adds the same note to several plants, e.g. "Sprayed for thrips".</summary>
    public async Task AddNoteAsync(IEnumerable<Plant> selected, string text, DateTimeOffset? occurredAt = null)
    {
        if (string.IsNullOrWhiteSpace(text))
            throw new ArgumentException("A note needs some text.", nameof(text));

        foreach (var plant in selected)
        {
            await timeline.AddAsync(new TimelineEntry
            {
                SubjectType = SubjectType.Plant,
                SubjectId = plant.Id,
                Kind = TimelineKind.Note,
                OccurredAt = occurredAt ?? time.GetUtcNow(),
                Text = text.Trim()
            });
        }
    }

    /// <summary>The count to store: one is never stored.</summary>
    internal static int? Stored(int howMany) => howMany <= 1 ? null : howMany;

    private void CheckDate(DateOnly date)
    {
        if (date > time.Today())
            throw new InvalidOperationException(Strings.Plants.DateNotFuture);
    }

    private static void CheckSome(Plant plant, int count)
    {
        if (count < 1 || count >= plant.HowMany)
            throw new InvalidOperationException(Strings.Plants.SomeFewer);
    }

    // The count goes down from what it is now, which another device can have changed since the page loaded
    private Task TakeSomeAsync(Plant plant, int count) => CheckedAsync(plants.ChangeAsync(plant, newest =>
    {
        CheckSome(newest, count);
        newest.Count = Stored(newest.HowMany - count);
        return true;
    }));

    // For a change that always has something to do, so nothing written means the plant is gone
    private static async Task CheckedAsync(Task<bool> change)
    {
        if (!await change)
            throw new InvalidOperationException(Strings.Plants.PlantGone);
    }

    /// <summary>
    /// Plant <paramref name="plant"/> goes into the pot of <paramref name="into"/>. It stays a record of its
    /// own with its history and lineage, but is no longer in the collection, and the other plant's count
    /// grows by its count. It takes the other plant's pot, medium, mix and room. Plants already potted with
    /// it are potted with the other plant now.
    /// </summary>
    public async Task PotTogetherAsync(
        Plant plant,
        Plant into,
        DateOnly date,
        Func<Enum, string> label,
        Func<Guid, string?>? potName = null,
        Func<Guid, string?>? mixName = null,
        Func<Guid, string?>? placeName = null)
    {
        CheckDate(date);
        if (plant.Id == into.Id)
            throw new InvalidOperationException(Strings.Plants.PotSelf);
        if (!into.InCollection)
            throw new InvalidOperationException(Strings.Plants.PotTargetNotInCollection);
        if (!plant.InCollection)
            throw new InvalidOperationException(Strings.Plants.PotSourceNotInCollection);

        await CheckedAsync(ChangeAsync(plant, newest =>
        {
            if (!newest.InCollection)
                throw new InvalidOperationException(Strings.Plants.PotSourceNotInCollection);
            newest.PottedWithPlantId = into.Id;
            newest.PottedWithSince = date;
            newest.Medium = into.Medium;
            newest.InnerPotId = into.InnerPotId;
            newest.OuterPotId = into.OuterPotId;
            newest.WaterInOuterPot = into.WaterInOuterPot;
            newest.OuterPotWatering = into.OuterPotWatering;
            newest.ReservoirFillCm = into.ReservoirFillCm ?? newest.ReservoirFillCm;
            newest.SoilMixId = into.SoilMixId;
            newest.SoilBatchId = into.SoilBatchId;
            newest.PlaceId = into.PlaceId;
            return true;
        }, label, potName, mixName, placeName));

        // Plants already potted with it are with the other plant now. Their count is inside its count.
        foreach (var other in await plants.GetAllAsync())
        {
            if (other.PottedWithPlantId != plant.Id || other.Id == plant.Id || other.Id == into.Id)
                continue;
            await plants.ChangeAsync(other, newest =>
            {
                if (newest.PottedWithPlantId != plant.Id)
                    return false;
                newest.PottedWithPlantId = into.Id;
                return true;
            });
        }

        await plants.ChangeAsync(into, newest =>
        {
            newest.Count = Stored(newest.HowMany + plant.HowMany);
            return true;
        });

        var at = time.MomentOn(date);
        await AddChangeAsync(plant.Id, [HistoryText.Line("PottedTogetherWith", HistoryArg.Of(into.DisplayName))], occurredAt: at, relatedPlantId: into.Id);
        await AddChangeAsync(into.Id, [HistoryText.Line("PottedInWithIt", HistoryArg.Of(plant.DisplayName), HistoryArg.Of(into.HowMany))], occurredAt: at, relatedPlantId: plant.Id);
    }

    /// <summary>
    /// Undoes <see cref="PotTogetherAsync"/>: the plant has its own pot again (<paramref name="innerPotId"/>,
    /// or none) and counts as a plant of its own. The other plant's count goes down by this one's, unless
    /// that plant is gone.
    /// </summary>
    public async Task TakeOutAsync(
        Plant plant,
        DateOnly date,
        Guid? innerPotId,
        Func<Enum, string> label,
        Func<Guid, string?>? potName = null)
    {
        CheckDate(date);
        if (plant.PottedWithPlantId is not { } otherId)
            throw new InvalidOperationException(Strings.Plants.NotPottedWith);
        if (plant.PottedWithSince is { } since && date < since)
            throw new InvalidOperationException(Strings.Plants.DateBeforePotted);

        // Only one step: a merge can leave two plants potted with each other
        var other = otherId == plant.Id ? null : await plants.GetAsync(otherId);

        var takenOut = await ChangeAsync(plant, newest =>
        {
            // Taken out somewhere else already, which brought the other plant's count down
            if (newest.PottedWithPlantId != otherId)
                return false;
            newest.PottedWithPlantId = null;
            newest.PottedWithSince = null;
            newest.InnerPotId = innerPotId;
            newest.OuterPotId = null;
            newest.WaterInOuterPot = false;
            newest.OuterPotWatering = null;
            return true;
        }, label, potName);
        if (!takenOut)
            return;

        var at = time.MomentOn(date);
        if (other is null)
        {
            await AddChangeAsync(plant.Id, [HistoryText.Line("TakenOutOfSharedPot")], occurredAt: at);
            return;
        }

        await plants.ChangeAsync(other, newest =>
        {
            newest.Count = Stored(Math.Max(1, newest.HowMany - plant.HowMany));
            return true;
        });
        await AddChangeAsync(plant.Id, [HistoryText.Line("TakenOutOfPotOf", HistoryArg.Of(other.DisplayName))], occurredAt: at, relatedPlantId: other.Id);
        await AddChangeAsync(other.Id, [HistoryText.Line("PlantTakenOut", HistoryArg.Of(plant.DisplayName), HistoryArg.Of(other.HowMany))], occurredAt: at, relatedPlantId: plant.Id);
    }

    /// <summary>Some of the plants in the pot died. At least one is left.</summary>
    public async Task SomeDiedAsync(Plant plant, int count, DateOnly date)
    {
        CheckDate(date);
        await TakeSomeAsync(plant, count);
        await AddChangeAsync(plant.Id, [HistoryText.Line("SomeDied", HistoryArg.Of(count), HistoryArg.Of(plant.HowMany))], occurredAt: time.MomentOn(date));
    }

    /// <summary>Some of the plants in the pot were given away. At least one is left.</summary>
    public async Task GaveSomeAwayAsync(Plant plant, int count, string? to, DateOnly date)
    {
        CheckDate(date);
        await TakeSomeAsync(plant, count);
        var line = string.IsNullOrWhiteSpace(to)
            ? HistoryText.Line("GaveSomeAway", HistoryArg.Of(count), HistoryArg.Of(plant.HowMany))
            : HistoryText.Line("GaveSomeTo", HistoryArg.Of(count), HistoryArg.Of(to.Trim()), HistoryArg.Of(plant.HowMany));
        await AddChangeAsync(plant.Id, [line], occurredAt: time.MomentOn(date));
    }

    /// <summary>
    /// Some of the plants in the pot got pots of their own. Each becomes a plant, with this one as its
    /// parent. At least one is left. Returns the new plants.
    /// </summary>
    public async Task<IReadOnlyList<Plant>> SplitOffAsync(Plant plant, int count, string? nickname, DateOnly date)
    {
        CheckDate(date);
        // Read again, so the plants that get their own pot start from the newest version of this one
        if (!await plants.RefreshAsync(plant))
            throw new InvalidOperationException(Strings.Plants.PlantGone);
        CheckSome(plant, count);

        var names = Propagations.PropagationService.PotUpNames(nickname, count, 0);
        var newPlants = names.Select(name =>
        {
            var split = plant.Duplicate();
            split.Nickname = name;
            split.AcquiredOn = LooseDate.Of(date);
            // It came from this plant, not from where this plant was bought, so what was paid stays
            // with this plant and isn't counted again in what was spent
            split.ParentPlantId = plant.Id;
            split.ParentIsGuess = false;
            split.Origin = PlantOrigin.Propagated;
            split.RaisedAs = null;
            split.Source = null;
            split.SellerId = null;
            split.PricePaid = null;
            return split;
        }).ToList();
        if (newPlants.SelectMany(p => p.Validate(time.Today())).FirstOrDefault() is { } error)
            throw new InvalidOperationException(error);

        var at = time.MomentOn(date);
        foreach (var split in newPlants)
        {
            await plants.SaveAsync(split);
            var created = new TimelineEntry
            {
                SubjectType = SubjectType.Plant,
                SubjectId = split.Id,
                Kind = TimelineKind.Created,
                OccurredAt = at,
                RelatedType = SubjectType.Plant,
                RelatedId = plant.Id
            };
            HistoryText.Set(created, [HistoryText.Line("SplitOffFrom", HistoryArg.Of(plant.DisplayName))]);
            await timeline.AddAsync(created);
        }

        await TakeSomeAsync(plant, count);
        await AddChangeAsync(plant.Id,
            [HistoryText.Line("PottedUpOnTheirOwn", HistoryArg.Of(count), HistoryArg.Of(string.Join(", ", newPlants.Select(p => p.DisplayName))))],
            occurredAt: at, relatedPlantId: newPlants.Count == 1 ? newPlants[0].Id : null);
        return newPlants;
    }

    // The label turns the enums in the lines into the English words that are saved in Text
    private async Task<Guid?> AddChangeAsync(Guid plantId, IReadOnlyList<HistoryLine> lines, Func<Enum, string>? label = null, TimelineEvent? @event = null,
        DateTimeOffset? occurredAt = null, Guid? relatedPlantId = null)
    {
        var entry = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plantId,
            Kind = TimelineKind.Change,
            OccurredAt = occurredAt ?? time.GetUtcNow(),
            Event = @event,
            RelatedType = relatedPlantId is null ? null : SubjectType.Plant,
            RelatedId = relatedPlantId
        };
        HistoryText.Set(entry, lines, label ?? (e => e.ToString()));
        await timeline.AddAsync(entry);
        return entry.Id;
    }

    // A day without a time is recorded at noon, or now for today, so a photo from earlier that
    // day would come before the plant was added. The plant comes in just before its first photo
    // then, but never on the day before
    private DateTimeOffset AddedAt(Plant plant, IReadOnlyList<Photo> photos) =>
        PhotoEntries.StartedAt(plant.AcquiredOn is { } acquired ? time.MomentOn(acquired.Start) : time.GetUtcNow(), photos, time);

    // A date that is only a month or a year cannot be read off the timeline's day headings,
    // so it is said in the text instead.
    private static IReadOnlyList<HistoryLine> FirstEntryLines(Plant plant)
    {
        if (plant.LivesElsewhere)
            return [HistoryText.Line("AddedLivesElsewhere")];
        var key = plant.Origin == PlantOrigin.Propagated ? "AddedPropagated" : "AddedToCollection";
        var first = plant.AcquiredOn switch
        {
            { Precision: DatePrecision.Year } year => HistoryText.Line(key + "Year", HistoryArg.Of(year.Year)),
            { Precision: DatePrecision.Month } month => HistoryText.Line(key + "Month", HistoryArg.Of(month.Start)),
            _ => HistoryText.Line(key)
        };
        return plant.InQuarantine ? [first, HistoryText.Line("PutInQuarantine")] : [first];
    }
}
