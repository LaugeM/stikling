using Stikling.Core.People;

namespace Stikling.Core.Sync;

/// <summary>One kind of record made out of what older records hold. It says how many records it changed.</summary>
/// <param name="What">What it does, for the log when it fails.</param>
public sealed record AdoptionStep(string What, Func<Task<int>> RunAsync);

/// <summary>
/// Decides when this device makes records out of what older ones hold, like sellers from "Where from"
/// texts. Waiting for the whole collection avoids inferring names and counts from a partial pull.
/// Another device can still be partway through its upload, so inferred records predate any edit. Nothing
/// is stored: the first such run of every session does it.
/// </summary>
/// <param name="steps">Each one is safe to run again.</param>
public sealed class Adoption(IReadOnlyList<AdoptionStep> steps, Action<AdoptionStep, Exception> failed)
{
    /// <summary>Both dates on a seller or container inferred from text, until its first edit changes UpdatedAt.</summary>
    public static readonly DateTimeOffset InferredAt = DateTimeOffset.UnixEpoch;

    // True when the last run got to the end of the collection and nothing is left to do from it
    private bool whole;
    private bool wholeBefore;

    /// <summary>
    /// At start-up and after a restore, for a device that syncs with no account. A session that has ended
    /// leaves the sync state behind, and just after a sign-in there is no state yet, so both are asked.
    /// True when something was made.
    /// </summary>
    public async Task<bool> WithoutAccountAsync(SyncState? state, bool wasSignedIn) =>
        state is null && !wasSignedIn && (await RunStepsAsync()).Made;

    /// <summary>A sync run begins. Until it gets to the end, the next one that does has this to do.</summary>
    public void RunStarting()
    {
        wholeBefore = whole;
        whole = false;
    }

    /// <summary>
    /// After a run's records, before anything else is saved or another tab may sync. It does nothing when
    /// the run stopped with more left, when it brought nothing after one that got to the end, or when the
    /// person can't edit. True when something was made.
    /// </summary>
    public async Task<bool> AfterRecordsAsync(SyncResult result, MemberAccess me)
    {
        if (result.More)
            return false;

        if (wholeBefore && result.Received == 0)
        {
            whole = true;
            return false;
        }

        if (!me.CanEdit)
            return false;

        var (made, all) = await RunStepsAsync();
        whole = all;
        return made;
    }

    /// <summary>
    /// What came before no longer counts, after a restore or a sign-out. The next run that gets to the end
    /// does it, even when the server has nothing new.
    /// </summary>
    public void Reset() => whole = false;

    private async Task<(bool Made, bool All)> RunStepsAsync()
    {
        var made = false;
        var all = true;
        foreach (var step in steps)
        {
            try
            {
                made |= await step.RunAsync() > 0;
            }
            catch (Exception e) when (e is not OperationCanceledException)
            {
                failed(step, e);
                all = false;
            }
        }
        return (made, all);
    }
}
