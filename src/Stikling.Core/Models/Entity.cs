using System.Text.Json;
using System.Text.Json.Serialization;

namespace Stikling.Core.Models;

/// <summary>
/// Base for everything that is stored. Ids are generated on the device and deletes are soft
/// (<see cref="DeletedAt"/>), which keeps a later sync between devices straightforward.
/// </summary>
public abstract class Entity
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public DateTimeOffset CreatedAt { get; set; }
    public DateTimeOffset UpdatedAt { get; set; }
    public DateTimeOffset? DeletedAt { get; set; }

    /// <summary>
    /// Fields this version of the app doesn't know, kept so that saving a record doesn't erase
    /// what a newer version added on another device.
    /// </summary>
    [JsonExtensionData]
    public Dictionary<string, JsonElement>? ExtensionData { get; set; }

    [JsonIgnore]
    public bool IsDeleted => DeletedAt is not null;

    /// <summary>
    /// When set, a save only goes through while the stored record still has this <see cref="UpdatedAt"/>, and
    /// otherwise throws <see cref="Edits.RecordChangedException"/>. Never stored. Set by <see cref="Edits.RecordEdit{T}"/>.
    /// </summary>
    [JsonIgnore]
    public DateTimeOffset? WritesOver { get; set; }

    /// <summary>
    /// Sets <see cref="UpdatedAt"/> to now, but never earlier than one tick past what it already is, so an edit
    /// doesn't lose to the version it was made from when the clock here is behind the one that wrote that. One
    /// further ahead than the server takes (<see cref="Sync.SyncRules.MaxAhead"/>) was written by a wrong clock, and
    /// now replaces it, or the server would keep turning the record down after the clock is put right.
    /// </summary>
    public void TouchUpdatedAt(DateTimeOffset now) =>
        UpdatedAt = now > UpdatedAt || UpdatedAt - now > Sync.SyncRules.MaxAhead ? now : UpdatedAt.AddTicks(1);
}
