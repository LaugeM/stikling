namespace Stikling.Web.Services;

/// <summary>
/// Runs something once when nothing has asked for it for a short while, for work that many changes in a row
/// all ask for, like the menu's count while a hundred plants are saved.
/// </summary>
public sealed class Debounce(TimeSpan quiet, TimeProvider time, Func<Task> run) : IDisposable
{
    private CancellationTokenSource? waiting;
    private bool disposed;

    /// <summary>Asks for a run. The task ends when it has run, or when a later call takes over.</summary>
    public async Task RunAsync()
    {
        if (disposed)
            return;

        waiting?.Cancel();
        using var mine = new CancellationTokenSource();
        waiting = mine;
        try
        {
            await Task.Delay(quiet, time, mine.Token);
        }
        catch (OperationCanceledException)
        {
            return;
        }
        finally
        {
            if (ReferenceEquals(waiting, mine))
                waiting = null;
        }
        await run();
    }

    public void Dispose()
    {
        disposed = true;
        waiting?.Cancel();
    }
}
