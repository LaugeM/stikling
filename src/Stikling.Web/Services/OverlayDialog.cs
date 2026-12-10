using Microsoft.AspNetCore.Components;
using Microsoft.JSInterop;

namespace Stikling.Web.Services;

/// <summary>
/// Opens and closes a full-screen overlay's native &lt;dialog&gt; with showModal, through wwwroot/js/overlay.js,
/// so the page behind it is inert, focus stays inside and goes back to where it was afterwards. The overlay
/// keeps its own Escape key. A close request the browser makes on its own, like the back gesture, comes back
/// through <c>onCancel</c>, and a close the browser wouldn't let be stopped through <c>onClosed</c>.
/// </summary>
public sealed class OverlayDialog(IJSRuntime js, Func<Task> onCancel, Func<Task> onClosed) : IAsyncDisposable
{
    private IJSObjectReference? module;
    private DotNetObjectReference<OverlayDialog>? self;
    private ElementReference? element;
    private bool shown;
    private int generation;

    /// <summary>True once <c>showModal</c> has actually run and the dialog has not yet closed.</summary>
    public bool IsOpen { get; private set; }

    /// <summary>Opens or closes the dialog to match <paramref name="open"/>. Called after each render.</summary>
    public async Task SyncAsync(ElementReference dialog, bool open)
    {
        element = dialog;
        if (open == shown)
            return;

        shown = open;
        if (!open)
            IsOpen = false;
        try
        {
            module ??= await js.InvokeAsync<IJSObjectReference>("import", "./js/overlay.js");
            if (open)
            {
                self ??= DotNetObjectReference.Create(this);
                var currentGen = ++generation;
                await module.InvokeVoidAsync("open", dialog, self, currentGen);
                if (shown && generation == currentGen)
                    IsOpen = true;
            }
            else
            {
                await module.InvokeVoidAsync("close", dialog);
            }
        }
        catch (JSDisconnectedException)
        {
            // The page is going away
        }
    }

    /// <summary>The browser asked to close, without Escape: the overlay steps back as it would for Escape.</summary>
    [JSInvokable]
    public Task Cancel(int openedAt) => shown && openedAt == generation ? onCancel() : Task.CompletedTask;

    /// <summary>The browser closed the dialog itself, so the overlay is closed too.</summary>
    [JSInvokable]
    public async Task Closed(int openedAt)
    {
        if (!shown || openedAt != generation)
            return;
        shown = false;
        IsOpen = false;
        await onClosed();
    }

    public async ValueTask DisposeAsync()
    {
        try
        {
            if (module is not null)
            {
                if (element is { } dialog)
                    await module.InvokeVoidAsync("release", dialog);
                await module.DisposeAsync();
            }
        }
        catch (JSDisconnectedException)
        {
            // The page is going away
        }
        self?.Dispose();
    }
}
