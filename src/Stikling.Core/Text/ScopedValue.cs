namespace Stikling.Core.Text;

/// <summary>
/// A process-wide default with an optional <see cref="AsyncLocal{T}"/> override for the current async flow.
/// Setting <see cref="Value"/> changes the default for everyone, like a plain static field did. <see cref="Scope"/>
/// changes it only in the current async flow and the flows started from it, until the returned disposable is
/// disposed, so parallel requests or tests each see their own value without clobbering the default. In Blazor
/// WASM the setter is the one that counts: an override set inside an async event handler does not flow back
/// out to the caller, so the app keeps setting the default from the person's settings.
/// </summary>
internal sealed class ScopedValue<T>(T defaultValue) where T : struct
{
    private readonly AsyncLocal<T?> scopedOverride = new();
    private T _default = defaultValue;

    public T Value
    {
        get => scopedOverride.Value ?? _default;
        set => _default = value;
    }

    /// <summary>Uses the given value in the current async flow until the returned disposable is disposed.</summary>
    public IDisposable Scope(T value)
    {
        var previous = scopedOverride.Value;
        scopedOverride.Value = value;
        return new Restorer(() => scopedOverride.Value = previous);
    }

    private sealed class Restorer(Action restore) : IDisposable
    {
        public void Dispose() => restore();
    }
}
