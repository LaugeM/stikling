using Microsoft.Extensions.Logging;
using Stikling.Core;

namespace Stikling.Web.Services;

/// <summary>What the layout says about records this version can't read, for as long as the app is open.</summary>
public sealed class UnreadableRecords(ILogger<UnreadableRecords>? logger = null)
{
    /// <summary>What to say while something wasn't done, or null.</summary>
    public string? Message { get; private set; }

    /// <summary>True once the notice about records left out of lists has been closed.</summary>
    public bool NoticeClosed { get; private set; }

    public event Action? Changed;

    public void Refuse(UnreadableRecordException e)
    {
        logger?.LogWarning("Nothing was changed, since a record in {Store} can't be read", e.Store);
        Message = e.Message;
        Changed?.Invoke();
    }

    public void CloseMessage()
    {
        Message = null;
        Changed?.Invoke();
    }

    public void CloseNotice()
    {
        NoticeClosed = true;
        Changed?.Invoke();
    }
}
