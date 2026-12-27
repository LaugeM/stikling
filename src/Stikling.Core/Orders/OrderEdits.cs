using Stikling.Core.Edits;
using Stikling.Core.Models;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Orders;

/// <summary>
/// An order and its items as they were when the form was opened. Each is a record of its own that can be changed or
/// deleted elsewhere, so each is compared by itself, and nothing is written until none of them has anything to ask.
/// See <see cref="OrderService.SaveAsync(Order, IReadOnlyList{OrderItem}, IReadOnlyCollection{Guid}, OrderEdits, Sellers.TypedSeller, DateOnly)"/>.
/// </summary>
/// <param name="order">The order as the form shows it.</param>
/// <param name="items">The items as the form shows them, where one that is a plant has the plant's price.</param>
public sealed class OrderEdits(Order order, IEnumerable<OrderItem> items)
{
    private readonly Dictionary<Guid, OpenedItem> opened = items.ToDictionary(i => i.Id, i => new OpenedItem(new(i), i.Price));

    public RecordEdit<Order> Order { get; } = new(order, o => o.Notes = Clean(o.Notes));

    /// <summary>The one that has something to ask, or null.</summary>
    public RecordEdit? Asking { get; private set; }

    /// <summary>The item it is about. Null when it is the order.</summary>
    public OrderItem? AskingItem { get; private set; }

    /// <summary>The person wants what was deleted back. An order that comes back has its items with it.</summary>
    public void BringBack()
    {
        if (AskingItem is not null)
            return;
        foreach (var item in opened.Values)
            item.Edit.BringBack();
    }

    /// <summary>The item was deleted elsewhere and stays that way.</summary>
    public void LeaveItemDeleted()
    {
        (Asking, AskingItem) = (null, null);
    }

    internal OpenedItem? Opened(OrderItem item) => opened.GetValueOrDefault(item.Id);

    internal EditOutcome Ask(EditOutcome outcome, RecordEdit edit, OrderItem? item)
    {
        (Asking, AskingItem) = outcome.Saved || !edit.IsAsking ? (null, null) : (edit, item);
        return outcome;
    }

    /// <summary>What was saved is what the form counts from if it is saved again.</summary>
    internal void Saved(OrderItem item)
    {
        if (opened.TryGetValue(item.Id, out var was))
            was.Price = item.Price;
        else
            opened[item.Id] = new(new(item), item.Price);
    }

    internal sealed class OpenedItem(RecordEdit<OrderItem> edit, decimal? price)
    {
        public RecordEdit<OrderItem> Edit { get; } = edit;

        /// <summary>The price the form started with.</summary>
        public decimal? Price { get; set; } = price;
    }
}
