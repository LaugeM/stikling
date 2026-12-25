namespace Stikling.Web.Services;

/// <summary>One UI action, including callbacks to its parent. A write counts only after IndexedDB commits it.</summary>
internal sealed class RecordAction
{
    private static readonly AsyncLocal<RecordAction?> current = new();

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
        try
        {
            await callback();
        }
        finally
        {
            current.Value = previous;
        }
    }
}
