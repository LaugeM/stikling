namespace Stikling.Core;

/// <summary>
/// A read of a whole list leaves out the records this version of the app can't read, so a page still
/// opens. Whatever deletes, merges, numbers or copies after looking at all of them must not go on
/// without one, so it reads inside this, where such a read throws instead.
/// </summary>
public static class EveryRecord
{
    private static readonly AsyncLocal<bool> required = new();

    public static bool IsRequired => required.Value;

    /// <summary>Until it is disposed, reads made from here throw when a record can't be read. Only from an async method.</summary>
    public static Scope Required() => Set(true);

    /// <summary>Until it is disposed, reads are as usual again, for telling others what changed.</summary>
    public static Scope NotRequired() => Set(false);

    /// <summary>One read that throws when a record can't be read.</summary>
    public static async Task<T> Of<T>(Func<Task<T>> read)
    {
        using var scope = Required();
        return await read();
    }

    /// <summary>One read that gives null when it can't give every record, for a caller that would rather do nothing.</summary>
    public static async Task<T?> OrNothing<T>(Func<Task<T>> read) where T : class
    {
        try
        {
            return await Of(read);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            return null;
        }
    }

    private static Scope Set(bool value)
    {
        var before = required.Value;
        required.Value = value;
        return new Scope(before);
    }

    public readonly struct Scope(bool before) : IDisposable
    {
        public void Dispose() => required.Value = before;
    }
}
