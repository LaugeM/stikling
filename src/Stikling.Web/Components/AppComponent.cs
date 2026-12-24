using Microsoft.AspNetCore.Components;
using Stikling.Core;
using Stikling.Web.Services;

namespace Stikling.Web.Components;

/// <summary>
/// The base of every component (see _Imports.razor). A tap that meets a record this version can't read
/// says so and leaves the page as it is, with what was typed. An error boundary can't do that, since it
/// makes the page again.
/// </summary>
public abstract class AppComponent : ComponentBase, IHandleEvent
{
    // Set while a handler runs, so only the outermost one catches. A component that raises an event on its
    // parent must not go on as if the parent's save had worked.
    private static readonly AsyncLocal<bool> handling = new();

    [Inject] private IServiceProvider Services { get; set; } = default!;

    // What ComponentBase does with an event, except for the one exception
    async Task IHandleEvent.HandleEventAsync(EventCallbackWorkItem callback, object? arg)
    {
        var outermost = !handling.Value;
        handling.Value = true;
        var task = callback.InvokeAsync(arg);
        var renderAfter = task.Status is not (TaskStatus.RanToCompletion or TaskStatus.Canceled);
        StateHasChanged();
        if (!renderAfter)
            return;

        try
        {
            await task;
        }
        catch (UnreadableRecordException e) when (outermost && Services.GetService(typeof(UnreadableRecords)) is UnreadableRecords unreadable)
        {
            unreadable.Refuse(e);
        }
        catch when (task.IsCanceled)
        {
            return;
        }

        StateHasChanged();
    }
}
