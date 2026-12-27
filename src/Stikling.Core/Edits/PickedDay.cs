namespace Stikling.Core.Edits;

/// <summary>
/// The rule for a day picked in a sheet or a field, like the first root. A day that was set or removed somewhere else
/// meanwhile isn't replaced without a word: the save stops, the page says so, and saving again counts from what is
/// stored now.
/// </summary>
/// <param name="opened">The day that was stored when the sheet or the field opened.</param>
public sealed class PickedDay(DateOnly? opened)
{
    /// <summary>The day the pick replaces. After a save that stopped, the one it found.</summary>
    public DateOnly? Stored { get; private set; } = opened;

    /// <summary>The last save stopped, since the day was changed somewhere else.</summary>
    public bool WasChangedElsewhere { get; private set; }

    /// <summary>Whether the picked day may replace the one stored now. The same day picked in both places is no change.</summary>
    public bool MayReplace(DateOnly? stored, DateOnly? picked)
    {
        WasChangedElsewhere = stored != Stored && stored != picked;
        if (WasChangedElsewhere)
            Stored = stored;
        return !WasChangedElsewhere;
    }
}
