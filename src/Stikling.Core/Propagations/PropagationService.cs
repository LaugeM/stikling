using Stikling.Core.Care;
using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Text;
using Stikling.Core.Timeline;
using Strings = Stikling.Core.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Propagations;

/// <summary>What to do when potting up units of a propagation as plants.</summary>
/// <param name="PlantIds">Ids for the new plants, in order. Given again on a retry, the plants are saved over themselves
/// instead of made twice. There has to be one for each plant the request makes.</param>
public sealed record PotUpRequest(
    int Count,
    DateOnly Date,
    string? Nickname = null,
    Guid? PlaceId = null,
    GrowingMedium Medium = GrowingMedium.Soil,
    Guid? PotId = null,
    Guid? SoilMixId = null,
    bool OnePot = false,
    Guid? IntoPlantId = null,
    IReadOnlyList<Guid>? PlantIds = null,
    Guid? SoilBatchId = null);

/// <summary>
/// Propagation operations that keep the counts, the new plants and the history of both in step.
/// </summary>
public sealed class PropagationService(
    IPropagationRepository propagations,
    IPlantRepository plants,
    ITimelineRepository timeline,
    IPropagationCareLogRepository propagationCare,
    ICareLogRepository plantCare,
    IPhotoRepository photos,
    TimeProvider time)
{
    private DateOnly Today => time.Today();

    /// <summary>A new propagation from a plant, with its names and room filled in.</summary>
    public Propagation StartFrom(Plant parent) => new()
    {
        ParentPlantId = parent.Id,
        // Keep the nickname only when there's no genus, so the propagation still has a name
        Nickname = string.IsNullOrWhiteSpace(parent.Genus) ? parent.Nickname : null,
        Genus = parent.Genus,
        Species = parent.Species,
        Cultivar = parent.Cultivar,
        NameQualifier = parent.NameQualifier,
        NameNote = parent.NameNote,
        PlaceId = parent.PlaceId,
        StartedOn = Today
    };

    /// <summary>
    /// Saves a new propagation and records it on its own history and the parent's. Photos taken
    /// while starting it go on its history on the days they were taken, and the newest one
    /// becomes the cover. A create that failed partway can be run again: the record is saved over
    /// itself, and a history entry that is already there isn't added twice.
    /// Run again with the same photos, so the ones whose entries are missing get them.
    /// </summary>
    public async Task CreateAsync(Propagation propagation, Func<Enum, string> label, IReadOnlyList<Photo>? photos = null)
    {
        propagation.ClearMixUnlessSoil();
        if (propagation.ParentPlantId is null)
            propagation.ParentIsGuess = false;
        if (photos is { Count: > 0 })
            propagation.CoverPhotoId ??= PhotoEntries.Cover(photos).Id;
        // Only a create run again has history to look through, so a first one doesn't read the whole store
        var again = await propagations.GetAsync(propagation.Id) is not null;
        await propagations.SaveAsync(propagation);

        IReadOnlyList<TimelineEntry> history = again ? await timeline.GetForAsync(propagation.Id) : [];
        var batch = BatchLine(propagation);
        var occurredAt = time.MomentOn(propagation.StartedOn);
        if (!history.Any(e => !e.IsDeleted && e.Kind == TimelineKind.Created))
        {
            var started = new TimelineEntry
            {
                SubjectType = SubjectType.Propagation,
                SubjectId = propagation.Id,
                Kind = TimelineKind.Created,
                OccurredAt = PhotoEntries.StartedAt(occurredAt, photos ?? [], time)
            };
            HistoryText.Set(started, [HistoryText.Line("Started", [.. batch.Args])], label);
            await timeline.AddAsync(started);
        }

        var shown = history.Where(e => !e.IsDeleted).SelectMany(e => e.PhotoIds).ToHashSet();
        foreach (var entry in PhotoEntries.For(SubjectType.Propagation, propagation.Id, photos ?? [], time))
        {
            if (!entry.PhotoIds.All(shown.Contains))
                await timeline.AddAsync(entry);
        }

        if (propagation.ParentPlantId is { } parentId && await plants.GetAsync(parentId) is not null
            && !(again && (await timeline.GetForAsync(parentId)).Any(e => !e.IsDeleted && e.Kind == TimelineKind.Propagated && e.RelatedId == propagation.Id)))
        {
            var taken = new TimelineEntry
            {
                SubjectType = SubjectType.Plant,
                SubjectId = parentId,
                Kind = TimelineKind.Propagated,
                OccurredAt = occurredAt,
                RelatedType = SubjectType.Propagation,
                RelatedId = propagation.Id
            };
            HistoryText.Set(taken, [batch], label);
            await timeline.AddAsync(taken);
        }
    }

    /// <summary>
    /// Makes a change to the newest version of a propagation and records it, and <paramref name="shown"/> gets what was
    /// stored. For a button or a list, where nothing typed could be lost. See <see cref="RecordChanges"/>.
    /// False when the propagation is gone or there was nothing to change.
    /// </summary>
    public Task<bool> ChangeAsync(
        Propagation shown,
        Func<Propagation, bool> change,
        Func<Enum, string> label,
        Func<Guid, string?>? placeName = null,
        Func<Guid?, Guid?, IReadOnlyList<HistoryLine>>? lampLines = null) =>
        RecordChanges.ChangeAsync(shown, propagations.GetWithDeletedAsync,
            (before, after) => UpdateAsync(before, after, label, placeName, lampLines), change);

    /// <summary>
    /// Saves an edited propagation and records what changed. A failure in the history after the
    /// save comes as a <see cref="PartlySavedException"/>, since running it again would record the
    /// change twice. Returns the id of the history entry it wrote, null when it wrote none.
    /// </summary>
    /// <param name="placeName">Turns a room or spot id into its name, so the history can say where it went.</param>
    /// <param name="lampLines">For a move to another place: the lines about grow lights to add to its entry.</param>
    public async Task<Guid?> UpdateAsync(
        Propagation before,
        Propagation after,
        Func<Enum, string> label,
        Func<Guid, string?>? placeName = null,
        Func<Guid?, Guid?, IReadOnlyList<HistoryLine>>? lampLines = null)
    {
        after.ClearMixUnlessSoil();
        if (after.ParentPlantId is null)
            after.ParentIsGuess = false;
        after.SyncStageWithCounts(Today);
        after.NoteFirstRoot();
        after.NoteRooted(Today);
        await propagations.SaveAsync(after);

        Guid? entryId = null;
        await PartlySavedException.AfterSaveAsync(async () =>
        {
            var changes = PropagationChanges.Lines(before, after, placeName);
            if (changes.Count > 0 && before.PlaceId != after.PlaceId && lampLines is not null)
                changes = [.. changes, .. lampLines(before.PlaceId, after.PlaceId)];
            if (changes.Count > 0)
                entryId = await AddChangeAsync(after, changes, label: label);
            if (PlantNames.WasIdentified(before.NameQualifier, after.NameQualifier))
                entryId = await AddChangeAsync(after, [HistoryText.Line("IdentifiedAs", HistoryArg.Of(after.BotanicalName ?? after.DisplayName))], @event: TimelineEvent.Identified) ?? entryId;
        });
        return entryId;
    }

    /// <summary>Marks a propagation dormant from the given day, or woken up again with null.</summary>
    /// <param name="picked">The day the sheet opened with, so one set somewhere else meanwhile isn't replaced.</param>
    public Task SetDormantAsync(Propagation propagation, DateOnly? since, Func<Enum, string> label, PickedDay? picked = null) =>
        ChangeAsync(propagation, newest =>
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
        SheetEdit<Propagation> sheet, KeepVerdict? verdict, string? reason, int? rating, Func<Enum, string> label)
    {
        var (v, why, stars) = Verdicts.Normalize(verdict, reason, rating);
        if (sheet.Opened is var opened && opened.Verdict == v && opened.VerdictReason == why && opened.VerdictRating == stars && !sheet.Edit.IsAsking)
            return EditOutcome.Done;

        return await sheet.SaveAsync(propagation =>
        {
            propagation.Verdict = v;
            propagation.VerdictReason = why;
            propagation.VerdictRating = stars;
        }, propagations.GetWithDeletedAsync, (before, after) => UpdateAsync(before, after, label), p => p.Validate(Today));
    }

    /// <summary>The same for a verdict given where nothing about the propagation is open.</summary>
    public Task SetVerdictAsync(Propagation propagation, KeepVerdict? verdict, string? reason, int? rating, Func<Enum, string> label)
    {
        var (v, why, stars) = Verdicts.Normalize(verdict, reason, rating);
        return ChangeAsync(propagation, newest =>
        {
            if (newest.Verdict == v && newest.VerdictReason == why && newest.VerdictRating == stars)
                return false;
            newest.Verdict = v;
            newest.VerdictReason = why;
            newest.VerdictRating = stars;
            return true;
        }, label);
    }

    /// <summary>Records that the first root or leaf showed on a day, today when none is given.</summary>
    /// <param name="picked">The day the field opened with, so one set somewhere else meanwhile isn't replaced.</param>
    /// <returns>False when <paramref name="picked"/> stopped it.</returns>
    public async Task<bool> RecordMilestoneAsync(
        Propagation propagation, Milestone milestone, Func<Enum, string> label, DateOnly? on = null, PickedDay? picked = null)
    {
        var day = on ?? Today;
        if (day < propagation.StartedOn)
            throw new InvalidOperationException(Strings.Propagations.ErrSignBeforeStart);
        if (day > Today)
            throw new InvalidOperationException(Strings.Propagations.ErrSignFuture);
        return await CheckedAsync(ChangeAsync(propagation, newest =>
        {
            if (picked?.MayReplace(milestone == Milestone.FirstRoot ? newest.FirstRootOn : newest.FirstLeafOn, day) == false)
                return false;
            newest.RecordMilestone(milestone, day);
            return true;
        }, label), picked);
    }

    /// <summary>
    /// The first root and first leaf dates that go when this history entry is deleted: the ones its
    /// "First root on day N" or "First leaf on day N" line noted, if the date still stands at day N.
    /// A date changed or cleared since is left alone.
    /// </summary>
    public async Task<IReadOnlyList<Milestone>> UndoneByDeleteAsync(TimelineEntry entry)
    {
        if (entry.SubjectType != SubjectType.Propagation || entry.IsDeleted
            || await propagations.GetAsync(entry.SubjectId) is not { } propagation
            || await CurrentEntryAsync(entry) is not { } stored)
            return [];
        return Undone(stored, propagation);
    }

    private async Task<TimelineEntry?> CurrentEntryAsync(TimelineEntry shown)
    {
        var stored = await timeline.GetWithDeletedAsync(shown.Id);
        return stored is { IsDeleted: false, SubjectType: SubjectType.Propagation } && stored.SubjectId == shown.SubjectId
            ? stored : null;
    }

    /// <summary>
    /// Deletes a history entry of a propagation. The dates its lines noted are cleared first (see
    /// <see cref="UndoneByDeleteAsync"/>), so a failed save deletes nothing. The clearing adds no line of its own.
    /// </summary>
    /// <returns>The milestones that were cleared.</returns>
    public async Task<IReadOnlyList<Milestone>> DeleteEntryAsync(TimelineEntry entry)
    {
        if (entry.SubjectType != SubjectType.Propagation || entry.IsDeleted)
            return [];

        TimelineEntry? stored = null;
        IReadOnlyList<Milestone> cleared = [];

        // Read the entry after the propagation on every attempt. If another tab deletes the entry
        // and records the same day again, the propagation's version check makes us read both again.
        async Task<Propagation?> ReadAsync(Guid id)
        {
            var propagation = await propagations.GetWithDeletedAsync(id);
            stored = await CurrentEntryAsync(entry);
            return propagation;
        }

        bool ClearDates(Propagation newest)
        {
            cleared = stored is null ? [] : Undone(stored, newest);
            if (cleared.Contains(Milestone.FirstRoot))
                newest.FirstRootOn = null;
            if (cleared.Contains(Milestone.FirstLeaf))
                newest.FirstLeafOn = null;
            return cleared.Count > 0;
        }

        var saved = await RecordChanges.ChangeAsync(new Propagation { Id = entry.SubjectId }, ReadAsync,
            (_, propagation) => propagations.SaveAsync(propagation), ClearDates);
        if (stored is not null)
            await timeline.DeleteAsync(stored.Id);
        return saved ? cleared : [];
    }

    /// <summary>Which milestones the lines of an entry noted, by the day number in the line.</summary>
    public static IReadOnlyList<Milestone> Undone(TimelineEntry entry, Propagation propagation)
    {
        // Only a change written by the propagation owns these dates. A correction can bring back
        // a note, photo or measurement, so even stray lines on those must leave the dates alone.
        if (entry.IsDeleted || entry.Kind != TimelineKind.Change || entry.Event == TimelineEvent.Measured)
            return [];

        // The two lines hold only a number, so any label does for reading an older entry's text
        IEnumerable<HistoryLine?> lines = entry.Lines
            ?? HistoryText.Parse(entry.Text ?? "", e => e.ToString());
        var result = new List<Milestone>();
        foreach (var line in lines)
        {
            if (line is not { Args: [{ Number: { } number }] })
                continue;
            if (line.Key == "FirstRootOnDay" && propagation.DaysToFirstRoot == number && !result.Contains(Milestone.FirstRoot))
                result.Add(Milestone.FirstRoot);
            else if (line.Key == "FirstLeafOnDay" && propagation.DaysToFirstLeaf == number && !result.Contains(Milestone.FirstLeaf))
                result.Add(Milestone.FirstLeaf);
        }
        return result;
    }

    /// <summary>
    /// Flags a propagation as needing something, e.g. "Change the water", or clears the flag
    /// with null. It's only a reminder for Today, so nothing goes on the history. With
    /// <paramref name="from"/> (a month or a day) it stays off Today until then.
    /// </summary>
    public Task SetAttentionAsync(Propagation propagation, string? reason, LooseDate? from = null) =>
        propagations.ChangeAsync(propagation, newest =>
        {
            // Done is for the flag that was shown, not for another one put there since
            if (reason is null && newest.Attention?.Reason != propagation.Attention?.Reason)
                return false;
            Flag(newest, reason, from);
            return true;
        });

    /// <summary>The same for a reason typed on the propagation's page. It asks first when another device changed the flag.</summary>
    public Task<EditOutcome> SetAttentionAsync(SheetEdit<Propagation> sheet, string? reason, LooseDate? from) =>
        sheet.SaveAsync(p => Flag(p, reason, from), propagations.GetWithDeletedAsync, (_, p) => propagations.SaveAsync(p), p => p.Validate(Today));

    private void Flag(Propagation propagation, string? reason, LooseDate? from)
    {
        propagation.Attention = Attention.Change(propagation.Attention, reason, Today);
        propagation.AttentionLater = AttentionLater.For(propagation.Attention, from);
    }

    /// <summary>Sets the day a first sign was seen, or clears it with null. Nothing goes on the history.</summary>
    /// <param name="day">Reads the day that <paramref name="set"/> changes.</param>
    /// <param name="picked">The day the field opened with, so one set somewhere else meanwhile isn't replaced.</param>
    /// <returns>False when <paramref name="picked"/> stopped it.</returns>
    public Task<bool> SetSignAsync(Propagation propagation, Func<Propagation, DateOnly?> day, Action<Propagation> set, PickedDay picked) =>
        CheckedAsync(propagations.ChangeAsync(propagation, newest =>
        {
            var stored = day(newest);
            set(newest);
            return picked.MayReplace(stored, day(newest));
        }), picked);

    // For a change that always has something to do, so nothing written means the propagation is gone, unless the day stopped it
    private static async Task<bool> CheckedAsync(Task<bool> change, PickedDay? picked = null)
    {
        var saved = await change;
        if (!saved && picked is not { WasChangedElsewhere: true })
            throw new InvalidOperationException(Strings.Propagations.PropagationGone);
        return saved;
    }

    /// <param name="seenToday">Set when the stage was picked on the propagation's page: reaching
    /// Rooting there also records the first root (or seedling) as today. See <see cref="Propagation.NoteFirstSign"/>.</param>
    /// <returns>Whether it is at the stage now. False when it was finished or deleted somewhere else.</returns>
    public async Task<bool> SetStageAsync(Propagation propagation, PropagationStage stage, Func<Enum, string> label, bool seenToday = false)
    {
        if (propagation.Stage == stage)
            return true;
        var wasActive = propagation.IsActive;
        await ChangeAsync(propagation, newest =>
        {
            // Finished somewhere else, so there is nothing left to be at a stage
            if (newest.Stage == stage || wasActive && !newest.IsActive)
                return false;
            var before = newest.Stage;
            newest.SetStage(stage);
            // Stepping back from Rooted is a correction, not something seen today
            if (seenToday && stage > before)
                newest.NoteFirstSign(Today);
            return true;
        }, label);
        return !propagation.IsDeleted && propagation.Stage == stage;
    }

    /// <summary>
    /// Turns units of the propagation into plants. The plants keep the lineage (parent plant and
    /// propagation) and the propagation finishes when nothing is left. The count is recorded on a copy
    /// and the caller's propagation only changes once that is saved. With <see cref="PotUpRequest.PlantIds"/> it can be
    /// run again after a failure before the count was stored: the plants are saved over themselves and each
    /// gets one Created entry. A failure in the steps after the count (watering, potting together, the
    /// history line) comes as a <see cref="PartlySavedException"/>: the pot up is done and isn't run again.
    /// </summary>
    public async Task<IReadOnlyList<Plant>> PotUpAsync(Propagation propagation, PotUpRequest request, Func<Enum, string>? label = null)
    {
        label ??= e => e.ToString();
        await RefreshAsync(propagation);
        Plant? into = null;
        if (request.IntoPlantId is { } intoId)
        {
            into = await plants.GetAsync(intoId);
            if (into is not { InCollection: true })
                throw new InvalidOperationException(Strings.Propagations.ErrPotWithMissing);
            if (request.Date > Today)
                throw new InvalidOperationException(Strings.Propagations.ErrDateCantBeFuture);
        }
        // One plant with several in the pot, or all of them in with another plant
        var oneRecord = (request.OnePot || into is not null) && request.Count > 1;
        var oneAny = request.OnePot || into is not null;
        // The day it was potted up also finishes the propagation when nothing is left
        if (request.Date < propagation.StartedOn)
            throw new InvalidOperationException(Strings.Propagations.ErrDateBeforeStart);
        IReadOnlyList<string?> names = oneAny
            ? [Clean(request.Nickname)]
            : PotUpNames(request.Nickname, request.Count, propagation.PottedUpCount);
        // Worked out from the count as it is now, so a retry gives the same ones
        var codes = CollectionNumbers.PottedUpCodes(propagation, request.Count);
        if (request.PlantIds is { } ids && ids.Count < names.Count)
            throw new ArgumentException(Strings.Propagations.ErrIdForEachPlant, nameof(request));
        var newPlants = names.Select((name, i) => new Plant
        {
            Id = request.PlantIds is { } given ? given[i] : Guid.NewGuid(),
            Nickname = name,
            CollectionNumber = codes[i],
            Genus = propagation.Genus,
            Species = propagation.Species,
            Cultivar = propagation.Cultivar,
            NameQualifier = propagation.NameQualifier,
            NameNote = propagation.NameNote,
            Origin = propagation.Type == PropagationType.Seed ? PlantOrigin.GrownFromSeed : PlantOrigin.Propagated,
            AcquiredOn = LooseDate.Of(request.Date),
            Source = propagation.Source,
            SellerId = propagation.SellerId,
            PlaceId = request.PlaceId,
            Medium = request.Medium,
            InnerPotId = request.PotId,
            SoilMixId = request.Medium == GrowingMedium.Soil ? request.SoilMixId : null,
            SoilBatchId = request.Medium == GrowingMedium.Soil ? request.SoilBatchId : null,
            ParentPlantId = propagation.ParentPlantId,
            ParentIsGuess = propagation.ParentIsGuess,
            FromPropagationId = propagation.Id,
            Verdict = propagation.Verdict,
            VerdictReason = propagation.VerdictReason,
            VerdictRating = propagation.VerdictRating,
            Count = oneRecord ? request.Count : null
        }).ToList();

        // They start with what the plant they came from likes
        if (propagation.ParentPlantId is { } parentId && await plants.GetAsync(parentId) is { } parentPlant)
        {
            foreach (var plant in newPlants)
            {
                CareLikes.Copy(parentPlant, plant, Enum.GetValues<LikesField>());
                plant.EatsIt = parentPlant.EatsIt;
            }
        }

        // Check everything before saving anything
        if (newPlants.SelectMany(p => p.Validate(Today)).FirstOrDefault() is { } error)
            throw new InvalidOperationException(error);
        // They start with the cutting's cover, so its photos don't vanish from view
        var carried = CarriedPhotos.Cover(propagation, await photos.GetForAsync(propagation.Id), request.Date, time);
        foreach (var plant in newPlants)
            plant.CoverPhotoId = carried;
        // Fails here, before anything is saved, when the count doesn't fit
        propagation.Copy().RecordPottedUp(request.Count, request.Date);

        var occurredAt = time.MomentOn(request.Date);
        foreach (var plant in newPlants)
        {
            // Only a plant a retry already saved can have the entry, so a new one doesn't read the whole history
            var again = await plants.GetAsync(plant.Id) is not null;
            await plants.SaveAsync(plant);
            if (again && (await timeline.GetForAsync(plant.Id)).Any(e => !e.IsDeleted && e.Kind == TimelineKind.Created))
                continue;
            var created = new TimelineEntry
            {
                SubjectType = SubjectType.Plant,
                SubjectId = plant.Id,
                Kind = TimelineKind.Created,
                OccurredAt = occurredAt,
                RelatedType = SubjectType.Propagation,
                RelatedId = propagation.Id
            };
            HistoryText.Set(created, [HistoryText.Line("PottedUpFromPropagation")]);
            await timeline.AddAsync(created);
        }

        await CountAsync(propagation, p => p.RecordPottedUp(request.Count, request.Date));

        await PartlySavedException.AfterSaveAsync(async () =>
        {
            await CarryWateringOverAsync(propagation, newPlants);

            if (into is not null)
                await new PlantService(plants, timeline, time).PotTogetherAsync(newPlants[0], into, request.Date, label);

            var line = HistoryText.Line("PottedUp", HistoryArg.Of(request.Count), HistoryArg.Of(string.Join(", ", newPlants.Select(p => p.DisplayName))));
            await AddChangeAsync(propagation, WithOutcome(line, propagation), occurredAt,
                newPlants.Count == 1 ? newPlants[0].Id : null, TimelineEvent.PottedUp);
        });

        return newPlants;
    }

    /// <summary>
    /// Gives plants that were potted up before covers were carried over the cover of the cutting
    /// they came from. It only sets a cover where there is none, and every device reaches the same
    /// value. It is meant to run once per device: a cover someone removes later would come back.
    /// A deleted cutting gives nothing. Returns how many plants changed.
    /// </summary>
    public async Task<int> CarryCoversAsync()
    {
        var changed = 0;
        foreach (var plant in await plants.GetAllAsync())
        {
            if (plant.IsDeleted || plant.CoverPhotoId is not null || plant.FromPropagationId is not { } fromId)
                continue;
            if (await propagations.GetAsync(fromId) is not { IsDeleted: false } propagation)
                continue;

            var day = CarriedPhotos.PotUpDay(plant, await timeline.GetForAsync(plant.Id), time);
            if (CarriedPhotos.Cover(propagation, await photos.GetForAsync(propagation.Id), day, time) is not { } cover)
                continue;
            if (await plants.ChangeAsync(plant, newest =>
            {
                if (newest.CoverPhotoId is not null)
                    return false;
                newest.CoverPhotoId = cover;
                return true;
            }))
                changed++;
        }
        return changed;
    }

    /// <summary>
    /// The newest watering or water change on the propagation goes with the new plants, so they
    /// don't start with no watering at all. Only a watering counts: a plant in soil wasn't watered
    /// by a change of water.
    /// </summary>
    private async Task CarryWateringOverAsync(Propagation propagation, IReadOnlyList<Plant> newPlants)
    {
        var newest = PropagationCareService.For(await propagationCare.GetAllAsync(), propagation.Id)
            .FirstOrDefault(l => l.Kind is PropagationCareKind.Watered or PropagationCareKind.ChangedWater);
        if (newest is not { Kind: PropagationCareKind.Watered })
            return;

        foreach (var plant in newPlants)
        {
            await plantCare.SaveAsync(new CareLog
            {
                PlantId = plant.Id,
                Kind = CareKind.Watered,
                OccurredOn = newest.OccurredOn
            });
        }
    }

    /// <summary>
    /// Records units that didn't make it, with an optional reason and note ("2 failed: rotted, left too wet"). They failed on
    /// <paramref name="date"/>, today unless given, which can't be in the future or before the start.
    /// The caller's propagation only gets the new counts once they are saved, and a failed history line
    /// after that comes as a <see cref="PartlySavedException"/>.
    /// </summary>
    public async Task MarkFailedAsync(Propagation propagation, int count, FailReason? reason = null, string? note = null, DateOnly? date = null)
    {
        var day = date ?? Today;
        if (day > Today)
            throw new InvalidOperationException(Strings.Propagations.ErrDateCantBeFuture);
        if (day < propagation.StartedOn)
            throw new InvalidOperationException(Strings.Propagations.ErrDateBeforeStart);
        await CountAsync(propagation, p => p.RecordFailed(count, day));

        var line = (reason, Clean(note)) switch
        {
            ({ } picked, { } said) => HistoryText.Line("FailedWithReasonNote", HistoryArg.Of(count), HistoryArg.Of(picked), HistoryArg.Of(said)),
            ({ } picked, null) => HistoryText.Line("FailedWithReason", HistoryArg.Of(count), HistoryArg.Of(picked)),
            (null, { } said) => HistoryText.Line("FailedWithNote", HistoryArg.Of(count), HistoryArg.Of(said)),
            _ => HistoryText.Line("Failed", HistoryArg.Of(count))
        };
        await PartlySavedException.AfterSaveAsync(() => AddChangeAsync(propagation, WithOutcome(line, propagation), time.MomentOn(day), null,
            TimelineEvent.Failed, failReason: reason, count: count));
    }

    /// <summary>
    /// Records units given to someone, with an optional name for who got them. They went on
    /// <paramref name="date"/>, today unless given, which can't be in the future or before the start.
    /// The caller's propagation only gets the new counts once they are saved, and a failed history line
    /// after that comes as a <see cref="PartlySavedException"/>.
    /// </summary>
    public async Task GiveAwayAsync(Propagation propagation, int count, string? to = null, DateOnly? date = null, decimal? soldFor = null)
    {
        if (soldFor < 0)
            throw new InvalidOperationException(Strings.Propagations.ErrSoldPriceNegative);
        var day = date ?? Today;
        if (day > Today)
            throw new InvalidOperationException(Strings.Propagations.ErrDateCantBeFuture);
        if (day < propagation.StartedOn)
            throw new InvalidOperationException(Strings.Propagations.ErrDateBeforeStart);
        await CountAsync(propagation, p => p.RecordGivenAway(count, day));

        var line = (Clean(to), soldFor) switch
        {
            ({ } who, { } price) => HistoryText.Line("SoldToWho", HistoryArg.Of(count), HistoryArg.Of(who), HistoryArg.Of(price)),
            (null, { } price) => HistoryText.Line("SoldCuttings", HistoryArg.Of(count), HistoryArg.Of(price)),
            ({ } who, null) => HistoryText.Line("GaveToWho", HistoryArg.Of(count), HistoryArg.Of(who)),
            _ => HistoryText.Line("GaveAway", HistoryArg.Of(count))
        };
        await PartlySavedException.AfterSaveAsync(() =>
            AddChangeAsync(propagation, WithOutcome(line, propagation), time.MomentOn(day), null, TimelineEvent.GaveAway, count: count, price: soldFor));
    }

    /// <summary>
    /// Moves <paramref name="count"/> units out of a batch into a propagation of their own, at <paramref name="stage"/>
    /// (Started, Rooting or Rooted), because they got ahead of the rest. At least one unit stays in the batch, so
    /// this never finishes it. The new one is saved first, then the batch's count, then a history line on both.
    /// <paramref name="newId"/> is for running it again after a failure, so the same propagation is saved over itself.
    /// After the count is stored, a failure comes as a <see cref="PartlySavedException"/>.
    /// </summary>
    public async Task<Propagation> SplitOffAsync(Propagation source, int count, PropagationStage stage, DateOnly? date = null, Guid? newId = null)
    {
        var day = date ?? Today;
        await RefreshAsync(source);
        if (!source.IsActive)
            throw new InvalidOperationException(Strings.Propagations.ErrFinished);
        if (count < 1 || count > source.RemainingCount - 1)
            throw new ArgumentOutOfRangeException(nameof(count), count, F(Strings.Propagations.ErrChooseBetween, Math.Max(0, source.RemainingCount - 1)));
        if (stage is not (PropagationStage.Started or PropagationStage.Rooting or PropagationStage.Rooted))
            throw new ArgumentOutOfRangeException(nameof(stage), stage, null);
        if (day > Today)
            throw new InvalidOperationException(Strings.Propagations.ErrDateCantBeFuture);
        if (day < source.StartedOn)
            throw new InvalidOperationException(Strings.Propagations.ErrDateBeforeStart);

        var split = new Propagation
        {
            Nickname = source.Nickname,
            CollectionNumber = source.CollectionNumber,
            Genus = source.Genus,
            Species = source.Species,
            Cultivar = source.Cultivar,
            NameQualifier = source.NameQualifier,
            NameNote = source.NameNote,
            ParentPlantId = source.ParentPlantId,
            ParentIsGuess = source.ParentIsGuess,
            SeedLotId = source.SeedLotId,
            Source = source.Source,
            SellerId = source.SellerId,
            Type = source.Type,
            Medium = source.Medium,
            SoilMixId = source.SoilMixId,
            SoilBatchId = source.SoilBatchId,
            Container = source.Container,
            ContainerPotId = source.ContainerPotId,
            PlaceId = source.PlaceId,
            Experiment = source.Experiment,
            StartedOn = source.StartedOn,
            CormSizeMm = source.CormSizeMm,
            RootingAids = [.. source.RootingAids],
            DriedForHours = source.DriedForHours,
            WaterChangeDays = source.WaterChangeDays,
            // The batch's milestones only carry over as far as the stage the units split off are at:
            // units that haven't rooted have no first root, and ones still rooting aren't rooted yet
            FirstRootOn = stage == PropagationStage.Started ? null : source.FirstRootOn,
            FirstGerminatedOn = stage == PropagationStage.Started ? null : source.FirstGerminatedOn,
            FirstLeafOn = source.FirstLeafOn,
            RootedOn = stage == PropagationStage.Rooted ? source.RootedOn : null,
            InitialCount = count,
            SplitFromId = source.Id,
            Verdict = source.Verdict,
            VerdictReason = source.VerdictReason,
            VerdictRating = source.VerdictRating,
            Stage = stage
        };
        if (newId is { } id)
            split.Id = id;
        if (stage == PropagationStage.Rooted)
            split.RootedOn ??= day;
        else if (stage == PropagationStage.Rooting)
            split.NoteFirstSign(day);
        await propagations.SaveAsync(split);

        await CountAsync(source, p =>
        {
            if (count > p.RemainingCount - 1)
                throw new ArgumentOutOfRangeException(nameof(count), count, F(Strings.Propagations.ErrChooseBetween, Math.Max(0, p.RemainingCount - 1)));
            p.SplitOffCount += count;
        });

        await PartlySavedException.AfterSaveAsync(async () =>
        {
            var moment = time.MomentOn(day);
            await AddChangeAsync(source, [HistoryText.Line("SplitOff", HistoryArg.Of(count))], moment);
            await AddChangeAsync(split, [HistoryText.Line("SplitOffFrom", HistoryArg.Of(source.DisplayName))], moment);
        });
        return split;
    }

    // Another device can have counted some since the page loaded, so it counts from the newest version. The
    // caller's propagation only changes once the count is stored
    private Task CountAsync(Propagation propagation, Action<Propagation> record) =>
        CheckedAsync(propagations.ChangeAsync(propagation, newest =>
        {
            record(newest);
            return true;
        }));

    private async Task RefreshAsync(Propagation propagation)
    {
        if (!await propagations.RefreshAsync(propagation))
            throw new InvalidOperationException(Strings.Propagations.PropagationGone);
    }

    /// <summary>
    /// Sets how many units are offered for swap, never more than what is left. Zero or null clears it.
    /// </summary>
    public Task SetSpareAsync(Propagation propagation, int? count) =>
        propagations.ChangeAsync(propagation, newest =>
        {
            int? value = count is > 0 ? Math.Min(count.Value, Math.Max(0, newest.RemainingCount)) : null;
            if (value == 0)
                value = null;
            if (newest.SpareCount == value)
                return false;
            newest.SpareCount = value;
            return true;
        });

    /// <summary>
    /// Writes a locality or code into the propagation's own name note, but only when it has none. Never overwrites.
    /// The propagation is read again first, since a sync may have changed it after the page loaded it.
    /// </summary>
    public async Task SetNameNoteAsync(Guid id, string note)
    {
        var cleaned = PlantNames.Note(note);
        if (cleaned is null || await propagations.GetAsync(id) is not { IsDeleted: false } propagation || PlantNames.Note(propagation.NameNote) is not null)
            return;
        await propagations.ChangeAsync(propagation, newest =>
        {
            if (PlantNames.Note(newest.NameNote) is not null)
                return false;
            newest.NameNote = cleaned;
            return true;
        });
    }

    /// <summary>Keeps a propagation off the public collection page, or lets it show again. Nothing goes on the history.</summary>
    public Task SetHiddenFromPublicPageAsync(Propagation propagation, bool hidden) =>
        propagations.ChangeAsync(propagation, newest =>
        {
            if (newest.HiddenFromPublicPage == hidden)
                return false;
            newest.HiddenFromPublicPage = hidden;
            return true;
        });

    public Task DeleteAsync(Guid id) => propagations.DeleteAsync(id);

    /// <summary>
    /// Nicknames for potted-up plants. Several plants from one batch are numbered so they can be
    /// told apart ("Coleus 2", "Coleus 3"), continuing after any potted up earlier.
    /// </summary>
    public static IReadOnlyList<string?> PotUpNames(string? nickname, int count, int alreadyPottedUp)
    {
        if (Clean(nickname) is not { } name)
            return Enumerable.Repeat<string?>(null, count).ToList();
        if (count == 1 && alreadyPottedUp == 0)
            return [name];
        return Enumerable.Range(alreadyPottedUp + 1, count).Select(n => (string?)$"{name} {n}").ToList();
    }

    /// <summary>"3× corm in LECA".</summary>
    public static string Describe(Propagation propagation, Func<Enum, string> label) =>
        $"{propagation.InitialCount}× {label(propagation.Type).ToLowerInvariant()} in {label(propagation.Medium)}";

    /// <summary>"2 potted up, 1 given away, 1 failed", for showing.</summary>
    public static string Outcome(Propagation propagation)
    {
        var parts = new List<string>(3);
        if (propagation.PottedUpCount > 0)
            parts.Add(F(Strings.Propagations.OutcomePottedUp, propagation.PottedUpCount));
        if (propagation.GivenAwayCount > 0)
            parts.Add(F(Strings.Propagations.OutcomeGivenAway, propagation.GivenAwayCount));
        if (propagation.FailedCount > 0)
            parts.Add(F(Strings.Propagations.OutcomeFailed, propagation.FailedCount));
        return parts.Count == 0 ? Strings.Propagations.OutcomeNothingYet : string.Join(", ", parts);
    }

    /// <summary>The batch as a history line: "3× corm in LECA".</summary>
    private static HistoryLine BatchLine(Propagation propagation) =>
        HistoryText.Line("BatchOf", HistoryArg.Of(propagation.InitialCount), HistoryArg.Of(propagation.Type), HistoryArg.Of(propagation.Medium));

    // A finished propagation adds a line with what became of the units
    private static IReadOnlyList<HistoryLine> WithOutcome(HistoryLine line, Propagation propagation)
    {
        if (propagation.IsActive)
            return [line];

        var (potted, given, failed) = (propagation.PottedUpCount, propagation.GivenAwayCount, propagation.FailedCount);
        HistoryArg[] Counts(params int[] counts) => [.. counts.Select(c => HistoryArg.Of(c))];
        var finished = (potted > 0, given > 0, failed > 0) switch
        {
            (true, true, true) => HistoryText.Line("FinishedAll", Counts(potted, given, failed)),
            (true, true, false) => HistoryText.Line("FinishedPottedGiven", Counts(potted, given)),
            (true, false, true) => HistoryText.Line("FinishedPottedFailed", Counts(potted, failed)),
            (false, true, true) => HistoryText.Line("FinishedGivenFailed", Counts(given, failed)),
            (true, false, false) => HistoryText.Line("FinishedPotted", Counts(potted)),
            (false, true, false) => HistoryText.Line("FinishedGiven", Counts(given)),
            (false, false, true) => HistoryText.Line("FinishedFailed", Counts(failed)),
            _ => HistoryText.Line("FinishedNothing")
        };
        return [line, finished];
    }

    // The label turns the enums in the lines into the English words that are saved in Text
    private async Task<Guid?> AddChangeAsync(Propagation propagation, IReadOnlyList<HistoryLine> lines, DateTimeOffset? occurredAt = null, Guid? plantId = null, TimelineEvent? @event = null,
        FailReason? failReason = null, int? count = null, Func<Enum, string>? label = null, decimal? price = null)
    {
        var entry = new TimelineEntry
        {
            SubjectType = SubjectType.Propagation,
            SubjectId = propagation.Id,
            Kind = TimelineKind.Change,
            OccurredAt = occurredAt ?? time.GetUtcNow(),
            Event = @event,
            FailReason = failReason,
            Count = count,
            Price = price,
            RelatedType = plantId is null ? null : SubjectType.Plant,
            RelatedId = plantId
        };
        HistoryText.Set(entry, lines, label ?? (e => e.ToString()));
        await timeline.AddAsync(entry);
        return entry.Id;
    }
}
