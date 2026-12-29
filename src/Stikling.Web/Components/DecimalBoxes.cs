namespace Stikling.Web.Components;

/// <summary>
/// The <see cref="DecimalInput"/> boxes of one form. The form hands this down as a cascading value and asks
/// <see cref="CheckAsync"/> before it saves, so a number that can't be read is never saved as something else.
/// </summary>
public sealed class DecimalBoxes
{
    private readonly List<DecimalInput> boxes = [];

    internal void Add(DecimalInput box) => boxes.Add(box);

    internal void Remove(DecimalInput box) => boxes.Remove(box);

    /// <summary>False when a box holds text that can't be saved. That box is brought into view, so its message is seen.</summary>
    public async Task<bool> CheckAsync()
    {
        if (boxes.FirstOrDefault(b => b.Refused) is not { } refused)
            return true;
        await refused.ShowAsync();
        return false;
    }
}
