using Stikling.Core.Care;
using Stikling.Core.Crosses;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Settings;
using Stikling.Core.Text;
using Stikling.Core.Timeline;
using Strings = Stikling.Core.Resources;

namespace Stikling.Core.Promises;

/// <summary>
/// Promises to someone, and keeping them apart from what it does to the plant or the cuttings underneath.
/// Saving never touches what the promise is of: handing over goes through Gave some away or the plant's
/// status, the same way the pages do it, so the history and what Money counts stay in one place.
/// </summary>
/// <remarks>
/// A promise is read again before it changes, so a copy an older page or another device kept is turned down
/// rather than written over, and one that was handed over, sold or dropped is never changed again. A
/// reservation and a handover are checked against what is left after the other reservations, so two people
/// can't be promised the same cutting.
/// </remarks>
public sealed class PromiseService(
    IPromiseRepository promises,
    IPropagationRepository propagations,
    IPlantRepository plants,
    ISeedLotRepository seedLots,
    IPollenRepository pollen,
    ITimelineRepository timeline,
    IPropagationCareLogRepository propagationCare,
    ICareLogRepository plantCare,
    IPhotoRepository photos,
    SettingsService settings,
    TimeProvider time)
{
    private DateOnly Today => time.Today();

    public Task<IReadOnlyList<Promise>> GetAllAsync() => promises.GetAllAsync();

    /// <summary>The promises of one plant, batch, seed lot or pollen, open ones first.</summary>
    public async Task<IReadOnlyList<Promise>> GetForAsync(PromiseOf of, Guid subjectId) =>
        PromiseRules.For(await promises.GetAllAsync(), of, subjectId);

    /// <summary>
    /// Handed over, sold or dropped: what was agreed is over, so the promise is never edited or opened again.
    /// </summary>
    public static bool IsSettled(PromiseState? state) =>
        state is PromiseState.HandedOver or PromiseState.Sold or PromiseState.Dropped;

    /// <summary>
    /// Saves a promise with who it is for and the note trimmed. A state that changed since it was stored is
    /// dated today, so the page can say how long it has stood like that. The first promise ever saved turns
    /// promises on for Today, unless that was already turned off.
    /// </summary>
    /// <exception cref="ArgumentException">The state is handed over or sold, which only <see cref="HandOverAsync"/> sets.</exception>
    /// <exception cref="InvalidOperationException">
    /// The promise changed somewhere else since it was read, it is already settled, what it is of is gone, or
    /// a reservation asks for more than is left.
    /// </exception>
    public async Task SaveAsync(Promise promise)
    {
        if (promise.State is PromiseState.HandedOver or PromiseState.Sold)
            throw new ArgumentException(Strings.Promises.ErrHandOverItself, nameof(promise));

        var stored = await promises.GetAsync(promise.Id);
        if (stored is not null)
        {
            CheckCurrent(stored, promise.UpdatedAt);
            if (stored.Of != promise.Of || stored.SubjectId != promise.SubjectId)
                throw new InvalidOperationException(Strings.Promises.ErrStale);
        }

        promise.To = Format.Clean(promise.To);
        promise.Note = Format.Clean(promise.Note);

        // Only what changes how much is held back is checked, so a note can still be written on a promise of
        // something that has since been used up
        if (stored is null || stored.State != promise.State || stored.Count != promise.Count)
            await CheckSubjectAsync(promise, handover: false);

        await WriteAsync(promise, stored);
    }

    /// <summary>
    /// Puts a promise to another state by hand, like asking instead of holding something back, or dropping it,
    /// and dates the change today. Handed over and sold go through <see cref="HandOverAsync"/>, since what the
    /// promise is of changes with them.
    /// </summary>
    public async Task SetStateAsync(Promise promise, PromiseState state)
    {
        if (state is PromiseState.HandedOver or PromiseState.Sold)
            throw new ArgumentException(Strings.Promises.ErrHandOverItself, nameof(state));

        var stored = await promises.GetAsync(promise.Id) ?? throw new InvalidOperationException(Strings.Promises.ErrStale);
        CheckCurrent(stored, promise.UpdatedAt);
        if (stored.State != promise.State)
            throw new InvalidOperationException(Strings.Promises.ErrStale);
        if (stored.State == state)
            return;

        var entry = stored.Copy();
        entry.State = state;
        if (state is PromiseState.Asked or PromiseState.Reserved)
            await CheckSubjectAsync(entry, handover: false);
        await WriteAsync(entry, stored);

        // The caller's copy follows the record, so the page shows what was kept
        Follow(promise, entry);
    }

    /// <summary>
    /// Hands the promise over to whoever it is for, given or sold for the price it was made with. The promise
    /// is saved as handed over first, so a step that fails after it can never hand the same thing over twice.
    /// Then cuttings come off what is left of their batch through Gave some away, which Money counts as a
    /// sale, and a whole plant takes the status the plant's page gives it, so its history says who it went to
    /// and the plants potted with it follow. A seed lot or pollen only moves the promise, since what is left of
    /// it is kept on the lot.
    /// </summary>
    /// <exception cref="InvalidOperationException">
    /// The promise isn't open, changed somewhere else since it was read, or asks for more than is left after
    /// what is reserved for others.
    /// </exception>
    /// <exception cref="PartlySavedException">The promise is handed over, but changing the batch or the plant failed.</exception>
    public async Task HandOverAsync(Promise promise, bool sold, Func<Enum, string> label)
    {
        var stored = await promises.GetAsync(promise.Id) ?? throw new InvalidOperationException(Strings.Promises.ErrStale);
        if (!stored.IsOpen)
            throw new InvalidOperationException(Strings.Promises.ErrNotOpen);
        CheckCurrent(stored, promise.UpdatedAt);
        if (stored.State != promise.State)
            throw new InvalidOperationException(Strings.Promises.ErrStale);
        // A kind a later version of the app wrote isn't one this one can hand anything over for
        if (stored.Of is null)
            throw new InvalidOperationException(Strings.Promises.ErrNeedsSubject);

        var entry = stored.Copy();
        await CheckSubjectAsync(entry, handover: true);

        var today = Today;
        entry.State = sold ? PromiseState.Sold : PromiseState.HandedOver;
        await WriteAsync(entry, stored);
        Follow(promise, entry);

        await PartlySavedException.AfterSaveAsync(async () =>
        {
            if (entry.Of == PromiseOf.Propagation)
            {
                var propagation = await propagations.GetAsync(entry.SubjectId)
                    ?? throw new InvalidOperationException(Strings.Promises.ErrNotFound);
                await PropagationOps.GiveAwayAsync(propagation, entry.Count ?? 1, entry.To, today, sold ? entry.Price : null);
            }
            else if (entry.Of == PromiseOf.Plant)
            {
                var plant = await plants.GetAsync(entry.SubjectId)
                    ?? throw new InvalidOperationException(Strings.Promises.ErrNotFound);
                var before = plant.Copy();
                plant.Status = sold ? PlantStatus.Sold : PlantStatus.GivenAway;
                plant.LeftTo = entry.To;
                plant.SoldPrice = sold ? entry.Price : null;
                plant.StatusSince = today;
                await PlantOps.UpdateAsync(before, plant, label);
                await PlantOps.CarryStatusToPottedWithAsync(plant, before.Status, label);
            }
        });
    }

    public Task DeleteAsync(Guid id) => promises.DeleteAsync(id);

    /// <summary>Writes the promise, dating a change of state today, and turns promises on for Today with the first one.</summary>
    private async Task WriteAsync(Promise promise, Promise? stored)
    {
        if (stored is not null && stored.State != promise.State)
            promise.StateSince = Today;
        var first = stored is null && (await promises.GetAllAsync()).Count == 0;

        await promises.SaveAsync(promise);

        // A fresh install stays without the promises line until someone makes one
        if (first && (await settings.GetAsync()).PromisesOnToday is null)
            await settings.SetPromisesOnTodayAsync(true);
    }

    /// <summary>
    /// Turns down a promise that is already settled, and a copy that is older than what is stored, so an old
    /// page can't reopen a finished sale or hand the same cutting over twice.
    /// </summary>
    private static void CheckCurrent(Promise stored, DateTimeOffset copyUpdatedAt)
    {
        if (IsSettled(stored.State))
            throw new InvalidOperationException(Strings.Promises.ErrSettled);
        if (stored.UpdatedAt != copyUpdatedAt)
            throw new InvalidOperationException(Strings.Promises.ErrStale);
    }

    private static void Follow(Promise copy, Promise saved)
    {
        copy.State = saved.State;
        copy.StateSince = saved.StateSince;
        copy.UpdatedAt = saved.UpdatedAt;
    }

    /// <summary>
    /// Checks that what the promise is of is still there and not used up, and that a reservation or a handover
    /// fits in what is left after everyone else's reservations. An ask holds nothing back, so only the first
    /// is checked for it; what is owed back was already handed over, so it only has to exist.
    /// </summary>
    private async Task CheckSubjectAsync(Promise promise, bool handover)
    {
        if (promise.Of is null || promise.State is null || promise.State == PromiseState.Dropped)
            return;

        var capacity = await CapacityAsync(promise, mustBeLeft: handover || promise.State != PromiseState.OwedBack);
        if (!handover && promise.State != PromiseState.Reserved)
            return;
        // A rough amount can't be counted, so nothing is held back by a number
        if (capacity is not { } total)
            return;

        var taken = (await EveryRecord.Of(promises.GetAllAsync))
            .Where(p => p.Id != promise.Id && p.IsReserved && p.Of == promise.Of && p.SubjectId == promise.SubjectId)
            .Sum(p => (long)(p.Count ?? 1));
        var left = (int)Math.Max(0, total - taken);
        if ((promise.Count ?? 1) > left)
            throw TooMany(left);
    }

    /// <summary>
    /// How much of what the promise is of there is in all, or null when it can't be counted. Throws when the
    /// record is gone, or, with <paramref name="mustBeLeft"/>, when it is used up or has left the collection.
    /// </summary>
    private async Task<int?> CapacityAsync(Promise promise, bool mustBeLeft)
    {
        switch (promise.Of)
        {
            case PromiseOf.Propagation:
            {
                var propagation = await propagations.GetAsync(promise.SubjectId) ?? throw Gone();
                if (mustBeLeft && (!propagation.IsActive || propagation.RemainingCount < 1))
                    throw new InvalidOperationException(Strings.Promises.ErrUsedUp);
                return Math.Max(0, propagation.RemainingCount);
            }
            case PromiseOf.Plant:
            {
                var plant = await plants.GetAsync(promise.SubjectId) ?? throw Gone();
                if (mustBeLeft && plant.IsGone)
                    throw new InvalidOperationException(Strings.Promises.ErrUsedUp);
                // A plant is promised whole, so there is never more than the one
                return 1;
            }
            case PromiseOf.SeedLot:
            {
                var lot = await seedLots.GetAsync(promise.SubjectId) ?? throw Gone();
                if (mustBeLeft && lot.IsUsedUp)
                    throw new InvalidOperationException(Strings.Promises.ErrUsedUp);
                // Seeds weighed or only about a number can't be counted, so they aren't
                return lot.AmountIsAbout ? null : SeedAmounts.SeedCount(lot.Amount, lot.AmountUnit);
            }
            case PromiseOf.Pollen:
            {
                var kept = await pollen.GetAsync(promise.SubjectId) ?? throw Gone();
                if (mustBeLeft && kept.IsUsedUp)
                    throw new InvalidOperationException(Strings.Promises.ErrUsedUp);
                // How much pollen there is, is written in words, so a number of portions isn't checked
                return null;
            }
            default:
                return null;
        }
    }

    private static InvalidOperationException Gone() => new(Strings.Promises.ErrNotFound);

    private static InvalidOperationException TooMany(int left) =>
        left <= 0
            ? new InvalidOperationException(Strings.Promises.ErrAllReserved)
            : new InvalidOperationException(Plural.Of(left, Strings.Promises.ErrOnlyLeft_One, Strings.Promises.ErrOnlyLeft_Other));

    // The same operations the propagation and plant pages use, so the counts and the history are written one way
    private PropagationService PropagationOps => new(propagations, plants, timeline, propagationCare, plantCare, photos, time);

    private PlantService PlantOps => new(plants, timeline, time);
}
