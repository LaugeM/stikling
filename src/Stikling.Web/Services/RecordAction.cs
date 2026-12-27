namespace Stikling.Web.Services;

/// <summary>One UI action, including callbacks to its parent. A write counts only after IndexedDB commits it.</summary>
internal sealed class RecordAction
{
    private static readonly AsyncLocal<RecordAction?> current = new();

    private static int running;

    /// <summary>Whether anything a page was asked to do is still going on.</summary>
    internal static bool AnyRunning => Volatile.Read(ref running) > 0;

    internal bool HasWrites { get; private set; }

    internal static bool HasSaved => current.Value?.HasWrites == true;

    internal static void Wrote()
    {
        if (current.Value is { } action)
            action.HasWrites = true;
    }

    internal async Task RunAsync(Func<Task> callback)
    {
        var previous = current.Value;
        current.Value = this;
        Interlocked.Increment(ref running);
        try
        {
            await callback();
        }
        finally
        {
            current.Value = previous;
            Interlocked.Decrement(ref running);
        }
    }
}
